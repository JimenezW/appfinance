package com.example.data.notifications

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.local.AppDatabase
import com.example.data.local.BudgetEntity
import com.example.data.local.BudgetItemEntity
import com.example.data.local.ClassificationEntity
import com.example.data.local.DetailItemEntity
import com.example.data.local.FinanceDao
import com.example.data.local.FinanceTransactionEntity
import com.example.data.local.ScheduledRuleEntity
import com.example.domain.BudgetAlertStatus
import com.example.domain.BudgetEngine
import com.example.domain.FiscalPeriod
import com.example.domain.FiscalPeriodCalculator
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first

data class PendingScheduledMatch(
  val rule: ScheduledRuleEntity,
  val targetEpochDay: Long,
  val targetFiscalPeriod: FiscalPeriod,
)

/**
 * Evaluates scheduled rules and budget thresholds both from foreground actions and from
 * background WorkManager jobs, using SharedPreferences to avoid duplicate notifications.
 */
object FinanceAlertEvaluator {
  private const val PREFS_NAME = "mis_finanzas_alert_prefs"
  private const val KEY_SCHEDULED_DAY = "scheduled_last_notified_day"
  private const val KEY_SCHEDULED_SIGNATURE = "scheduled_last_notified_sig"
  private const val PREFIX_BUDGET_ALERT = "budget_alert_"

  fun findPendingScheduledRules(
    allScheduledRules: List<ScheduledRuleEntity>,
    todayEpoch: Long = FiscalPeriodCalculator.todayEpochDay(),
  ): List<PendingScheduledMatch> {
    val todayYmd = FiscalPeriodCalculator.epochDayToYmd(todayEpoch)
    val (prevYear, prevMonth) =
      if (todayYmd.month == 1) (todayYmd.year - 1) to 12 else todayYmd.year to (todayYmd.month - 1)

    return allScheduledRules
      .filter { it.isActive }
      .mapNotNull { rule ->
        val isSnoozed =
          rule.snoozedUntilEpochDay != null && rule.snoozedUntilEpochDay > todayEpoch
        if (isSnoozed) return@mapNotNull null

        val curDaysInMonth = FiscalPeriodCalculator.daysInMonth(todayYmd.year, todayYmd.month)
        val curTargetDay =
          if (rule.isEndOfMonth) curDaysInMonth else rule.dayOfMonth.coerceIn(1, curDaysInMonth)
        val curTargetEpoch =
          FiscalPeriodCalculator.ymdToEpochDay(todayYmd.year, todayYmd.month, curTargetDay)
        val curTargetPeriod = FiscalPeriodCalculator.computeFiscalPeriod(curTargetEpoch)
        val curConfirmed = rule.lastConfirmedPeriodKey == curTargetPeriod.key
        val curInWindow =
          curTargetDay <= todayYmd.day + 2 || (rule.isEndOfMonth && todayYmd.day >= curDaysInMonth - 2)

        val (selectedEpoch, selectedPeriod) =
          if (!curConfirmed && curInWindow) {
            curTargetEpoch to curTargetPeriod
          } else {
            val prevDaysInMonth = FiscalPeriodCalculator.daysInMonth(prevYear, prevMonth)
            val prevTargetDay =
              if (rule.isEndOfMonth) prevDaysInMonth
              else rule.dayOfMonth.coerceIn(1, prevDaysInMonth)
            val prevTargetEpoch =
              FiscalPeriodCalculator.ymdToEpochDay(prevYear, prevMonth, prevTargetDay)
            val prevTargetPeriod = FiscalPeriodCalculator.computeFiscalPeriod(prevTargetEpoch)
            val prevConfirmed = rule.lastConfirmedPeriodKey == prevTargetPeriod.key
            val recentlyMissed = (todayEpoch - prevTargetEpoch) in 0L..15L
            if (!prevConfirmed && recentlyMissed && prevTargetPeriod.key != curTargetPeriod.key) {
              prevTargetEpoch to prevTargetPeriod
            } else {
              return@mapNotNull null
            }
          }

        PendingScheduledMatch(
          rule = rule,
          targetEpochDay = selectedEpoch,
          targetFiscalPeriod = selectedPeriod,
        )
      }
  }

  suspend fun evaluateAndNotifyAll(context: Context, dao: FinanceDao) {
    val rules = dao.observeAllScheduledRules().first()
    val classifications = dao.observeAllClassifications().first()
    val details = dao.observeAllDetails().first()
    val transactions = dao.getAllTransactionsOnce()
    val budgets = dao.getAllBudgetsOnce()
    val budgetItems = dao.getAllBudgetItemsOnce()

    evaluateAndNotifyScheduledRules(context = context, allScheduledRules = rules)

    val currentPeriod = FiscalPeriodCalculator.computeFiscalPeriod(FiscalPeriodCalculator.todayEpochDay())
    evaluateAndNotifyBudgetForPeriod(
      context = context,
      period = currentPeriod,
      budgets = budgets,
      budgetItems = budgetItems,
      transactions = transactions,
      classifications = classifications,
      details = details,
      scheduledRules = rules,
      focusClassificationId = null,
    )
  }

  fun evaluateAndNotifyScheduledRules(
    context: Context,
    allScheduledRules: List<ScheduledRuleEntity>,
    todayEpoch: Long = FiscalPeriodCalculator.todayEpochDay(),
  ) {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val pending = findPendingScheduledRules(allScheduledRules, todayEpoch)
    if (pending.isEmpty()) {
      prefs.edit().remove(KEY_SCHEDULED_SIGNATURE).remove(KEY_SCHEDULED_DAY).apply()
      AppNotificationHelper.cancelPendingScheduledRulesNotification(context)
      return
    }

    val signature =
      pending
        .map { "${it.rule.id}:${it.targetFiscalPeriod.key}" }
        .sorted()
        .joinToString("|")
    val lastDay = prefs.getLong(KEY_SCHEDULED_DAY, -1L)
    val lastSig = prefs.getString(KEY_SCHEDULED_SIGNATURE, null)

    if (lastDay == todayEpoch && lastSig == signature) {
      return
    }

    AppNotificationHelper.notifyPendingScheduledRules(
      context = context,
      pendingCount = pending.size,
      titlesPreview = pending.map { it.rule.title },
    )
    prefs
      .edit()
      .putLong(KEY_SCHEDULED_DAY, todayEpoch)
      .putString(KEY_SCHEDULED_SIGNATURE, signature)
      .apply()
  }

  fun evaluateAndNotifyBudgetForPeriod(
    context: Context,
    period: FiscalPeriod,
    budgets: List<BudgetEntity>,
    budgetItems: List<BudgetItemEntity>,
    transactions: List<FinanceTransactionEntity>,
    classifications: List<ClassificationEntity>,
    details: List<DetailItemEntity>,
    scheduledRules: List<ScheduledRuleEntity>,
    focusClassificationId: String? = null,
  ) {
    val summary =
      BudgetEngine.evaluatePeriod(
        period = period,
        budgets = budgets,
        budgetItems = budgetItems,
        transactions = transactions,
        classifications = classifications,
        details = details,
        scheduledRules = scheduledRules,
      )
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val categoriesToCheck =
      if (focusClassificationId != null) {
        summary.categories.filter { it.classificationId == focusClassificationId }
      } else {
        summary.categories
      }

    categoriesToCheck.forEach { categoryEval ->
      if (categoryEval.alertStatus == BudgetAlertStatus.OK) return@forEach
      val alertKey = "${period.key}:${categoryEval.classificationId}"
      val prefKey = "$PREFIX_BUDGET_ALERT$alertKey"
      val prevStatus =
        prefs.getString(prefKey, null)?.let { runCatching { BudgetAlertStatus.valueOf(it) }.getOrNull() }
      val shouldNotify =
        prevStatus == null ||
          (prevStatus == BudgetAlertStatus.WARNING && categoryEval.alertStatus == BudgetAlertStatus.EXCEEDED)
      if (shouldNotify) {
        val pct = categoryEval.consumedPercent.toInt()
        val spentText = FiscalPeriodCalculator.formatMxn(categoryEval.spentCents)
        val limitText = FiscalPeriodCalculator.formatMxn(categoryEval.effectiveBudgetCents)
        val title =
          if (categoryEval.alertStatus == BudgetAlertStatus.EXCEEDED) {
            "Presupuesto excedido: ${categoryEval.classificationName}"
          } else {
            "Presupuesto al límite: ${categoryEval.classificationName}"
          }
        val body = "Llevas $spentText de $limitText ($pct%) en ${period.label}."
        AppNotificationHelper.notifyBudgetAlert(
          context = context,
          alertKey = alertKey,
          title = title,
          body = body,
        )
        prefs.edit().putString(prefKey, categoryEval.alertStatus.name).apply()
      }
    }

    if (summary.totalEffectiveBudgetCents > 0L && summary.overallAlertStatus != BudgetAlertStatus.OK) {
      val globalKey = "${period.key}:GLOBAL"
      val prefKey = "$PREFIX_BUDGET_ALERT$globalKey"
      val prevGlobal =
        prefs.getString(prefKey, null)?.let { runCatching { BudgetAlertStatus.valueOf(it) }.getOrNull() }
      val shouldNotifyGlobal =
        prevGlobal == null ||
          (prevGlobal == BudgetAlertStatus.WARNING && summary.overallAlertStatus == BudgetAlertStatus.EXCEEDED)
      if (shouldNotifyGlobal) {
        val pct = summary.totalConsumedPercent.toInt()
        val spentText = FiscalPeriodCalculator.formatMxn(summary.totalSpentCents)
        val limitText = FiscalPeriodCalculator.formatMxn(summary.totalEffectiveBudgetCents)
        val title =
          if (summary.overallAlertStatus == BudgetAlertStatus.EXCEEDED) {
            "Presupuesto global excedido"
          } else {
            "Presupuesto global cerca del límite"
          }
        val body = "Gasto acumulado: $spentText de $limitText ($pct%) en ${period.label}."
        AppNotificationHelper.notifyBudgetAlert(
          context = context,
          alertKey = globalKey,
          title = title,
          body = body,
        )
        prefs.edit().putString(prefKey, summary.overallAlertStatus.name).apply()
      }
    }
  }
}

/**
 * Background CoroutineWorker that periodically checks pending scheduled rules and budget
 * thresholds offline so notifications are delivered even when the app is closed.
 */
class FinanceAlertsWorker(
  appContext: Context,
  workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

  override suspend fun doWork(): Result {
    if (!AppNotificationHelper.hasNotificationPermission(applicationContext)) {
      return Result.success()
    }
    return runCatching {
        val dao = AppDatabase.getInstance(applicationContext).financeDao()
        FinanceAlertEvaluator.evaluateAndNotifyAll(applicationContext, dao)
        Result.success()
      }
      .getOrElse { Result.retry() }
  }
}

object FinanceAlertsScheduler {
  private const val UNIQUE_PERIODIC_ALERTS_WORK = "mis_finanzas_periodic_alerts"

  fun schedulePeriodic(context: Context) {
    runCatching {
      val request =
        PeriodicWorkRequestBuilder<FinanceAlertsWorker>(6, TimeUnit.HOURS)
          .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
          .build()
      WorkManager.getInstance(context.applicationContext)
        .enqueueUniquePeriodicWork(
          UNIQUE_PERIODIC_ALERTS_WORK,
          ExistingPeriodicWorkPolicy.KEEP,
          request,
        )
    }
  }
}
