package com.example.data.sync

import com.example.data.local.AccountEntity
import com.example.data.local.AccountReconciliationEntity
import com.example.data.local.ClassificationEntity
import com.example.data.local.DetailItemEntity
import com.example.data.local.FinanceTransactionEntity
import com.example.data.local.MerchantEntity
import com.example.data.local.ScheduledRuleEntity
import com.example.data.local.SyncEntityTypes
import com.example.data.local.SyncOperations
import com.example.data.local.SyncQueueItemEntity
import com.example.data.local.SyncStatus
import com.example.data.local.TransactionKinds
import com.example.data.local.TransactionTypeEntity
import com.example.data.local.TransactionTypes
import com.example.domain.FiscalPeriodCalculator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

data class SyncBatchPayload(
  val jsonString: String,
  val includedQueueIds: List<Long>,
  val includedTransactionIds: List<String>,
  val totalItems: Int,
  val includedReconciliationIds: List<String> = emptyList(),
)

object ApiJsonBuilder {
  const val SCHEMA_VERSION = "1.0"

  fun formatIsoUtc(millis: Long): String {
    val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
    sdf.timeZone = TimeZone.getTimeZone("UTC")
    return sdf.format(Date(millis))
  }

  fun classificationToJson(item: ClassificationEntity): JSONObject =
    JSONObject().apply {
      put("id", item.id)
      put("typeId", item.typeId)
      put("name", item.name)
      put("sortOrder", item.sortOrder)
      put("isActive", item.isActive)
      put("isPinned", item.isPinned)
      put("monthlyBudgetCents", item.monthlyBudgetCents ?: JSONObject.NULL)
      put(
        "monthlyBudgetMxn",
        item.monthlyBudgetCents?.let { it / 100.0 } ?: JSONObject.NULL,
      )
      put("default", item.isDefault)
    }

  fun detailToJson(
    item: DetailItemEntity,
    classificationName: String? = null,
  ): JSONObject =
    JSONObject().apply {
      put("id", item.id)
      put("classificationId", item.classificationId)
      if (classificationName != null) put("classificationName", classificationName)
      put("name", item.name)
      put("sortOrder", item.sortOrder)
      put("isActive", item.isActive)
      put("isPinned", item.isPinned)
      put("default", item.isDefault)
    }

  fun accountToJson(account: AccountEntity): JSONObject =
    JSONObject().apply {
      put("id", account.id)
      put("name", account.name)
      put("shortLabel", account.shortLabel)
      put("accountKind", account.accountKind)
      put("currency", account.currency)
      put("balanceCents", account.balanceCents)
      put("balanceMxn", account.balanceCents / 100.0)
      put("sortOrder", account.sortOrder)
      put("isActive", account.isActive)
      put("isPinned", account.isPinned)
      put("default", account.isDefault)
      put("isCredit", account.effectiveIsCredit)
      put("creditSubtype", account.creditSubtype ?: JSONObject.NULL)
      put("creditLimitCents", account.creditLimitCents ?: JSONObject.NULL)
      put("cutoffDay", account.cutoffDay ?: JSONObject.NULL)
      put("paymentDueDay", account.paymentDueDay ?: JSONObject.NULL)
    }

  fun merchantToJson(merchant: MerchantEntity): JSONObject =
    JSONObject().apply {
      put("id", merchant.id)
      put("name", merchant.name)
      put("sortOrder", merchant.sortOrder)
      put("isActive", merchant.isActive)
      put("isPinned", merchant.isPinned)
      put("default", merchant.isDefault)
    }

  fun scheduledRuleToJson(rule: ScheduledRuleEntity): JSONObject =
    JSONObject().apply {
      put("id", rule.id)
      put("title", rule.title)
      put("typeId", rule.typeId)
      put("classificationId", rule.classificationId)
      put("detailId", rule.detailId)
      put("accountId", rule.accountId)
      put("merchantName", rule.merchantName ?: JSONObject.NULL)
      put("amountCents", rule.amountCents)
      put("amountMxn", rule.amountCents / 100.0)
      put("dayOfMonth", rule.dayOfMonth)
      put("isEndOfMonth", rule.isEndOfMonth)
      put("isActive", rule.isActive)
      put("lastConfirmedPeriodKey", rule.lastConfirmedPeriodKey ?: JSONObject.NULL)
      put("snoozedUntilEpochDay", rule.snoozedUntilEpochDay ?: JSONObject.NULL)
      put("default", rule.isDefault)
      put("ruleKind", rule.ruleKind)
      put("installmentPlanId", rule.installmentPlanId ?: JSONObject.NULL)
      put("totalInstallments", rule.totalInstallments ?: JSONObject.NULL)
      put("executedInstallments", rule.executedInstallments)
      put("startFiscalPeriodKey", rule.startFiscalPeriodKey ?: JSONObject.NULL)
      put("autoExecute", rule.autoExecute)
    }

  fun reconciliationToJson(rec: AccountReconciliationEntity): JSONObject =
    JSONObject().apply {
      put("id", rec.id)
      put("idempotencyKey", rec.id)
      put("accountId", rec.accountId)
      put("reconciliationKind", rec.reconciliationKind)
      put("operationEpochDay", rec.operationEpochDay)
      put("operationDate", FiscalPeriodCalculator.formatShortDate(rec.operationEpochDay))
      put("fiscalPeriodKey", rec.fiscalPeriodKey)
      put("previousBalanceCents", rec.previousBalanceCents)
      put("expectedPreviousBalanceCents", rec.previousBalanceCents)
      put("declaredBalanceCents", rec.declaredBalanceCents)
      put("discrepancyCents", rec.discrepancyCents)
      put("absDiscrepancyCents", rec.absDiscrepancyCents)
      put("explainedCents", rec.explainedCents)
      put("remainingUnexplainedCents", rec.remainingUnexplainedCents)
      put("status", rec.status)
      put("adjustmentTransactionId", rec.adjustmentTransactionId ?: JSONObject.NULL)
    }

  fun budgetToJson(budget: com.example.data.local.BudgetEntity): JSONObject =
    JSONObject().apply {
      put("id", budget.id)
      put("fiscalPeriodKey", budget.fiscalPeriodKey)
      put("expectedIncomeCents", budget.expectedIncomeCents ?: JSONObject.NULL)
      put("savingsGoalCents", budget.savingsGoalCents ?: JSONObject.NULL)
      put("globalExpenseLimitCents", budget.globalExpenseLimitCents ?: JSONObject.NULL)
      put("notes", budget.notes ?: JSONObject.NULL)
      put("default", budget.isDefault)
      put("createdAtMillis", budget.createdAtMillis)
      put("updatedAtMillis", budget.updatedAtMillis)
    }

  fun budgetItemToJson(item: com.example.data.local.BudgetItemEntity): JSONObject =
    JSONObject().apply {
      put("id", item.id)
      put("budgetId", item.budgetId)
      put("fiscalPeriodKey", item.fiscalPeriodKey)
      put("classificationId", item.classificationId)
      put("detailId", item.detailId ?: JSONObject.NULL)
      put("amountCents", item.amountCents)
      put("amountMxn", item.amountCents / 100.0)
      put("warningThresholdPercent", item.warningThresholdPercent)
      put("rolloverEnabled", item.rolloverEnabled)
      put("rolloverCapCents", item.rolloverCapCents ?: JSONObject.NULL)
      put("default", item.isDefault)
      put("createdAtMillis", item.createdAtMillis)
      put("updatedAtMillis", item.updatedAtMillis)
    }

  fun transactionToJson(
    tx: FinanceTransactionEntity,
    classificationName: String? = null,
    detailName: String? = null,
    accountName: String? = null,
    accountShortLabel: String? = null,
  ): JSONObject =
    JSONObject().apply {
      put("id", tx.id)
      put("createdAtMillis", tx.createdAtMillis)
      put("updatedAtMillis", tx.updatedAtMillis)
      put("operationEpochDay", tx.operationEpochDay)
      put("operationDate", FiscalPeriodCalculator.formatShortDate(tx.operationEpochDay))
      put("fiscalPeriodKey", tx.fiscalPeriodKey)
      put("fiscalPeriodLabel", tx.fiscalPeriodLabel)
      put("typeId", tx.typeId)
      put("classificationId", tx.classificationId)
      if (classificationName != null) put("classificationName", classificationName)
      put("detailId", tx.detailId)
      if (detailName != null) put("detailName", detailName)
      put("accountId", tx.accountId)
      if (accountName != null) put("accountName", accountName)
      if (accountShortLabel != null) put("accountShortLabel", accountShortLabel)
      put("merchantName", tx.merchantName ?: JSONObject.NULL)
      put("amountCents", tx.amountCents)
      put("amountMxn", tx.amountCents / 100.0)
      put("note", tx.note ?: JSONObject.NULL)
      put("syncStatus", tx.syncStatus)
      put("syncedAtMillis", tx.syncedAtMillis ?: JSONObject.NULL)
      put("default", tx.isDefault)
      put("transactionKind", tx.transactionKind)
      put("targetAccountId", tx.targetAccountId ?: JSONObject.NULL)
      put("paymentMode", tx.paymentMode ?: JSONObject.NULL)
      put("installmentsTotal", tx.installmentsTotal ?: JSONObject.NULL)
      put("gracePeriods", tx.gracePeriods ?: JSONObject.NULL)
      put("totalPayableCents", tx.totalPayableCents ?: JSONObject.NULL)
      put("installmentPlanId", tx.installmentPlanId ?: JSONObject.NULL)
      put("installmentNumber", tx.installmentNumber ?: JSONObject.NULL)
      put("isLineReserveOnly", tx.isLineReserveOnly)
      put("principalPortionCents", tx.principalPortionCents ?: JSONObject.NULL)
      put("interestPortionCents", tx.interestPortionCents ?: JSONObject.NULL)
      put("reconciliationId", tx.reconciliationId ?: JSONObject.NULL)
      put("reconcilesGapId", tx.reconcilesGapId ?: JSONObject.NULL)
    }

  /**
   * Manual JSON export for user-configured administration data (catalogs, accounts, merchants, rules).
   * Aligned with backFinanceApp v0.4.0 contract (UUIDs, TransactionType.code, default flag).
   */
  fun buildAdminConfigJson(
    types: List<TransactionTypeEntity>,
    classifications: List<ClassificationEntity>,
    details: List<DetailItemEntity>,
    accounts: List<AccountEntity>,
    merchants: List<MerchantEntity>,
    scheduledRules: List<ScheduledRuleEntity>,
    nowMillis: Long = System.currentTimeMillis(),
  ): String {
    val classificationsById = classifications.associateBy { it.id }
    val root = JSONObject()
    root.put("schemaVersion", SCHEMA_VERSION)
    root.put("exportType", "admin_configuration")
    root.put("exportedAtIso", formatIsoUtc(nowMillis))
    root.put("exportedAtMillis", nowMillis)
    root.put("app", "Mis Finanzas")
    root.put(
      "summary",
      JSONObject().apply {
        put("transactionTypesCount", types.size)
        put("classificationsCount", classifications.size)
        put("detailsCount", details.size)
        put("accountsCount", accounts.size)
        put("merchantsCount", merchants.size)
        put("scheduledRulesCount", scheduledRules.size)
      },
    )
    root.put(
      "data",
      JSONObject().apply {
        put(
          "transactionTypes",
          JSONArray().apply {
            types.forEach { t ->
              put(
                JSONObject().apply {
                  put("id", t.id)
                  put("code", t.code)
                  put("name", t.name)
                  put("sortOrder", t.sortOrder)
                  put("default", t.isDefault)
                }
              )
            }
          },
        )
        put(
          "classifications",
          JSONArray().apply { classifications.forEach { put(classificationToJson(it)) } },
        )
        put(
          "details",
          JSONArray().apply {
            details.forEach { d ->
              put(detailToJson(d, classificationsById[d.classificationId]?.name))
            }
          },
        )
        put("accounts", JSONArray().apply { accounts.forEach { put(accountToJson(it)) } })
        put("merchants", JSONArray().apply { merchants.forEach { put(merchantToJson(it)) } })
        put(
          "scheduledRules",
          JSONArray().apply { scheduledRules.forEach { put(scheduledRuleToJson(it)) } },
        )
      },
    )
    return root.toString(2)
  }

  /**
   * Manual JSON export for user-captured financial movements (transactions).
   */
  fun buildCapturedDataJson(
    transactions: List<FinanceTransactionEntity>,
    classificationsById: Map<String, ClassificationEntity>,
    detailsById: Map<String, DetailItemEntity>,
    accountsById: Map<String, AccountEntity>,
    nowMillis: Long = System.currentTimeMillis(),
  ): String {
    val totalExpenseCents =
      transactions.filter { TransactionTypes.isExpense(it.typeId) }.sumOf { it.amountCents }
    val totalIncomeCents =
      transactions.filter { TransactionTypes.isIncome(it.typeId) }.sumOf { it.amountCents }
    val pendingCount = transactions.count { it.syncStatus != SyncStatus.SYNCED }
    val syncedCount = transactions.count { it.syncStatus == SyncStatus.SYNCED }

    val root = JSONObject()
    root.put("schemaVersion", SCHEMA_VERSION)
    root.put("exportType", "captured_transactions")
    root.put("exportedAtIso", formatIsoUtc(nowMillis))
    root.put("exportedAtMillis", nowMillis)
    root.put("app", "Mis Finanzas")
    root.put(
      "summary",
      JSONObject().apply {
        put("totalTransactions", transactions.size)
        put("pendingSyncCount", pendingCount)
        put("syncedCount", syncedCount)
        put("totalExpenseCents", totalExpenseCents)
        put("totalExpenseMxn", totalExpenseCents / 100.0)
        put("totalIncomeCents", totalIncomeCents)
        put("totalIncomeMxn", totalIncomeCents / 100.0)
      },
    )
    root.put(
      "transactions",
      JSONArray().apply {
        transactions.forEach { tx ->
          put(
            transactionToJson(
              tx = tx,
              classificationName = classificationsById[tx.classificationId]?.name,
              detailName = detailsById[tx.detailId]?.name,
              accountName = accountsById[tx.accountId]?.name,
              accountShortLabel = accountsById[tx.accountId]?.shortLabel,
            )
          )
        }
      },
    )
    return root.toString(2)
  }

  /**
   * Builds the Wi-Fi automatic sync JSON batch payload matching POST /api/v1/sync/batch (backFinanceApp v0.4.0).
   */
  fun buildWifiSyncBatchJson(
    deviceLabel: String,
    pendingQueueItems: List<SyncQueueItemEntity>,
    unsyncedTransactions: List<FinanceTransactionEntity>,
    classificationsById: Map<String, ClassificationEntity>,
    detailsById: Map<String, DetailItemEntity>,
    accountsById: Map<String, AccountEntity>,
    deviceId: String = "",
    nowMillis: Long = System.currentTimeMillis(),
    prettyPrint: Boolean = false,
  ): SyncBatchPayload {
    val txUpsertsArray = JSONArray()
    val txDeletesArray = JSONArray()

    val classificationsUpserts = JSONArray()
    val detailsUpserts = JSONArray()
    val merchantsUpserts = JSONArray()
    val accountsUpserts = JSONArray()
    val scheduledRulesUpserts = JSONArray()
    val budgetsUpserts = JSONArray()
    val budgetItemsUpserts = JSONArray()

    val deletedClassifications = JSONArray()
    val deletedDetails = JSONArray()
    val deletedMerchants = JSONArray()
    val deletedAccounts = JSONArray()
    val deletedScheduledRules = JSONArray()
    val deletedBudgets = JSONArray()
    val deletedBudgetItems = JSONArray()

    val includedQueueIds = pendingQueueItems.map { it.id }
    val includedTxIds = mutableSetOf<String>()
    val seenDeletedTxIds = mutableSetOf<String>()
    val seenAdminKey = mutableSetOf<String>()

    val reconciliationsArray = JSONArray()
    val includedReconciliationIds = mutableSetOf<String>()

    val deletedTxIds =
      pendingQueueItems
        .filter {
          it.entityType == SyncEntityTypes.TRANSACTION && it.operation == SyncOperations.DELETE
        }
        .map { it.entityId }
        .toSet()

    fun syncTransactionJson(tx: FinanceTransactionEntity): JSONObject =
      JSONObject().apply {
        put("id", tx.id)
        put("operationDate", FiscalPeriodCalculator.formatShortDate(tx.operationEpochDay))
        put("typeId", tx.typeId)
        put("classificationId", tx.classificationId)
        put("detailId", tx.detailId)
        put("accountId", tx.accountId)
        put("merchantName", tx.merchantName ?: JSONObject.NULL)
        put("amountCents", tx.amountCents)
        put("note", tx.note ?: JSONObject.NULL)
        put("transactionKind", tx.transactionKind)
        if (!tx.targetAccountId.isNullOrBlank()) put("targetAccountId", tx.targetAccountId)
        if (!tx.paymentMode.isNullOrBlank()) put("paymentMode", tx.paymentMode)
        if (tx.installmentsTotal != null) put("installmentsTotal", tx.installmentsTotal)
        if (tx.gracePeriods != null) put("gracePeriods", tx.gracePeriods)
        if (tx.totalPayableCents != null) put("totalPayableCents", tx.totalPayableCents)
        if (!tx.reconcilesGapId.isNullOrBlank()) put("reconcilesGapId", tx.reconcilesGapId)
      }

    // 1. Add all unsynced transactions directly from the database (latest state)
    unsyncedTransactions
      .filter { it.id !in deletedTxIds }
      .forEach { tx ->
        includedTxIds.add(tx.id)
        txUpsertsArray.put(syncTransactionJson(tx))
      }

    fun optNullableNonNegLong(obj: JSONObject, key: String): Any =
      if (obj.isNull(key) || !obj.has(key)) JSONObject.NULL else obj.optLong(key, 0L).coerceAtLeast(0L)

    fun optNullablePositiveInt(obj: JSONObject, key: String): Any =
      if (obj.isNull(key) || !obj.has(key)) JSONObject.NULL else obj.optInt(key, 1).coerceAtLeast(1)

    fun optNullableString(obj: JSONObject, key: String): Any =
      if (obj.isNull(key) || !obj.has(key)) JSONObject.NULL else obj.optString(key)

    fun sanitizeClassificationForSync(parsed: JSONObject, fallbackId: String): JSONObject =
      JSONObject().apply {
        put("id", parsed.optString("id", fallbackId))
        put("typeId", parsed.optString("typeId"))
        put("name", parsed.optString("name"))
        put("sortOrder", parsed.optInt("sortOrder", 0).coerceAtLeast(0))
        put("isActive", parsed.optBoolean("isActive", true))
        put("isPinned", parsed.optBoolean("isPinned", false))
        put("monthlyBudgetCents", optNullableNonNegLong(parsed, "monthlyBudgetCents"))
        put("default", parsed.optBoolean("default", false))
      }

    fun sanitizeDetailForSync(parsed: JSONObject, fallbackId: String): JSONObject =
      JSONObject().apply {
        put("id", parsed.optString("id", fallbackId))
        put("classificationId", parsed.optString("classificationId"))
        put("name", parsed.optString("name"))
        put("sortOrder", parsed.optInt("sortOrder", 0).coerceAtLeast(0))
        put("isActive", parsed.optBoolean("isActive", true))
        put("isPinned", parsed.optBoolean("isPinned", false))
        put("default", parsed.optBoolean("default", false))
      }

    fun sanitizeMerchantForSync(parsed: JSONObject, fallbackId: String): JSONObject =
      JSONObject().apply {
        put("id", parsed.optString("id", fallbackId))
        put("name", parsed.optString("name"))
        put("sortOrder", parsed.optInt("sortOrder", 0).coerceAtLeast(0))
        put("isActive", parsed.optBoolean("isActive", true))
        put("isPinned", parsed.optBoolean("isPinned", false))
        put("default", parsed.optBoolean("default", false))
      }

    fun sanitizeAccountForSync(parsed: JSONObject, fallbackId: String): JSONObject =
      JSONObject().apply {
        val accountKind = parsed.optString("accountKind", "DEBIT")
        val isCredit =
          parsed.optBoolean("isCredit", false) || accountKind.equals("CREDIT", ignoreCase = true)
        put("id", parsed.optString("id", fallbackId))
        put("name", parsed.optString("name"))
        put("shortLabel", parsed.optString("shortLabel", parsed.optString("name")))
        put("accountKind", accountKind)
        put("balanceCents", parsed.optLong("balanceCents", 0L))
        put("currency", parsed.optString("currency", "MXN").ifBlank { "MXN" })
        put("sortOrder", parsed.optInt("sortOrder", 0).coerceAtLeast(0))
        put("isActive", parsed.optBoolean("isActive", true))
        put("isPinned", parsed.optBoolean("isPinned", false))
        put("default", parsed.optBoolean("default", false))
        put("isCredit", isCredit)
        if (isCredit) {
          put("creditSubtype", optNullableString(parsed, "creditSubtype"))
          put("creditLimitCents", optNullableNonNegLong(parsed, "creditLimitCents"))
          put("cutoffDay", optNullablePositiveInt(parsed, "cutoffDay"))
          put("paymentDueDay", optNullablePositiveInt(parsed, "paymentDueDay"))
        }
      }

    fun sanitizeScheduledRuleForSync(parsed: JSONObject, fallbackId: String): JSONObject =
      JSONObject().apply {
        put("id", parsed.optString("id", fallbackId))
        put("title", parsed.optString("title"))
        put("typeId", parsed.optString("typeId"))
        put("classificationId", parsed.optString("classificationId"))
        put("detailId", parsed.optString("detailId"))
        put("accountId", parsed.optString("accountId"))
        put("merchantName", optNullableString(parsed, "merchantName"))
        put("amountCents", parsed.optLong("amountCents", 1L).coerceAtLeast(1L))
        put("dayOfMonth", parsed.optInt("dayOfMonth", 1).coerceIn(1, 31))
        put("isEndOfMonth", parsed.optBoolean("isEndOfMonth", false))
        put("isActive", parsed.optBoolean("isActive", true))
        put("lastConfirmedPeriodKey", optNullableString(parsed, "lastConfirmedPeriodKey"))
        put("snoozedUntilEpochDay", optNullableNonNegLong(parsed, "snoozedUntilEpochDay"))
        put("default", parsed.optBoolean("default", false))
        put("ruleKind", parsed.optString("ruleKind", "RECURRING"))
        put("installmentPlanId", optNullableString(parsed, "installmentPlanId"))
        put("totalInstallments", optNullablePositiveInt(parsed, "totalInstallments"))
        put("executedInstallments", parsed.optInt("executedInstallments", 0).coerceAtLeast(0))
        put("startFiscalPeriodKey", optNullableString(parsed, "startFiscalPeriodKey"))
        put("autoExecute", parsed.optBoolean("autoExecute", false))
      }

    fun sanitizeBudgetForSync(parsed: JSONObject, fallbackId: String): JSONObject =
      JSONObject().apply {
        put("id", parsed.optString("id", fallbackId))
        put("fiscalPeriodKey", parsed.optString("fiscalPeriodKey"))
        put("expectedIncomeCents", optNullableNonNegLong(parsed, "expectedIncomeCents"))
        put(
          "savingsGoalCents",
          if (parsed.isNull("savingsGoalCents") || !parsed.has("savingsGoalCents")) 0L
          else parsed.optLong("savingsGoalCents", 0L).coerceAtLeast(0L),
        )
        put("globalExpenseLimitCents", optNullableNonNegLong(parsed, "globalExpenseLimitCents"))
        put("notes", optNullableString(parsed, "notes"))
        put("default", parsed.optBoolean("default", false))
      }

    fun sanitizeBudgetItemForSync(parsed: JSONObject, fallbackId: String): JSONObject =
      JSONObject().apply {
        put("id", parsed.optString("id", fallbackId))
        put("budgetId", parsed.optString("budgetId"))
        put("fiscalPeriodKey", parsed.optString("fiscalPeriodKey"))
        put("classificationId", parsed.optString("classificationId"))
        put("detailId", optNullableString(parsed, "detailId"))
        put("amountCents", parsed.optLong("amountCents", 0L).coerceAtLeast(0L))
        put("warningThresholdPercent", parsed.optInt("warningThresholdPercent", 80).coerceIn(1, 99))
        put("rolloverEnabled", parsed.optBoolean("rolloverEnabled", false))
        put("rolloverCapCents", optNullableNonNegLong(parsed, "rolloverCapCents"))
        put("default", parsed.optBoolean("default", false))
      }

    fun sanitizeReconciliationForSync(parsed: JSONObject, fallbackId: String): JSONObject =
      JSONObject().apply {
        val recId = parsed.optString("id", fallbackId)
        put("id", recId)
        put("idempotencyKey", parsed.optString("idempotencyKey", recId))
        put("accountId", parsed.optString("accountId"))
        put("reconciliationKind", parsed.optString("reconciliationKind", "CASH"))
        put("declaredBalanceCents", parsed.optLong("declaredBalanceCents", 0L).coerceAtLeast(0L))
        put(
          "expectedPreviousBalanceCents",
          parsed.optLong(
            "expectedPreviousBalanceCents",
            parsed.optLong("previousBalanceCents", 0L),
          ),
        )
        put("operationDate", parsed.optString("operationDate"))
      }

    // 2. Process queued transaction deletes, reconciliations, and queued admin changes (latest per entity)
    pendingQueueItems.asReversed().forEach { item ->
      if (item.entityType == SyncEntityTypes.TRANSACTION) {
        if (item.operation == SyncOperations.DELETE) {
          if (seenDeletedTxIds.add(item.entityId)) {
            txDeletesArray.put(item.entityId)
          }
        } else if (item.entityId !in includedTxIds && item.entityId !in deletedTxIds) {
          includedTxIds.add(item.entityId)
          val parsed = runCatching { JSONObject(item.payloadJson) }.getOrNull()
          if (parsed != null) {
            txUpsertsArray.put(
              JSONObject().apply {
                put("id", parsed.optString("id", item.entityId))
                put("operationDate", parsed.optString("operationDate"))
                put("typeId", parsed.optString("typeId"))
                put("classificationId", parsed.optString("classificationId"))
                put("detailId", parsed.optString("detailId"))
                put("accountId", parsed.optString("accountId"))
                put("merchantName", if (parsed.isNull("merchantName")) JSONObject.NULL else parsed.opt("merchantName"))
                put("amountCents", parsed.optLong("amountCents"))
                put("note", if (parsed.isNull("note")) JSONObject.NULL else parsed.opt("note"))
                put("transactionKind", parsed.optString("transactionKind", TransactionKinds.STANDARD))
                if (!parsed.isNull("targetAccountId") && parsed.optString("targetAccountId").isNotBlank()) {
                  put("targetAccountId", parsed.optString("targetAccountId"))
                }
                if (!parsed.isNull("paymentMode") && parsed.optString("paymentMode").isNotBlank()) {
                  put("paymentMode", parsed.optString("paymentMode"))
                }
                if (!parsed.isNull("installmentsTotal") && parsed.has("installmentsTotal")) {
                  put("installmentsTotal", parsed.optInt("installmentsTotal"))
                }
                if (!parsed.isNull("gracePeriods") && parsed.has("gracePeriods")) {
                  put("gracePeriods", parsed.optInt("gracePeriods"))
                }
                if (!parsed.isNull("totalPayableCents") && parsed.has("totalPayableCents")) {
                  put("totalPayableCents", parsed.optLong("totalPayableCents"))
                }
                if (!parsed.isNull("reconcilesGapId") && parsed.optString("reconcilesGapId").isNotBlank()) {
                  put("reconcilesGapId", parsed.optString("reconcilesGapId"))
                }
              }
            )
          }
        }
      } else if (item.entityType == SyncEntityTypes.RECONCILIATION) {
        if (item.operation == SyncOperations.UPSERT && includedReconciliationIds.add(item.entityId)) {
          val parsed = runCatching { JSONObject(item.payloadJson) }.getOrNull()
          if (parsed != null) {
            reconciliationsArray.put(sanitizeReconciliationForSync(parsed, item.entityId))
          }
        }
      } else {
        val dedupeKey = "${item.entityType}:${item.entityId}"
        if (!seenAdminKey.add(dedupeKey)) return@forEach

        if (item.operation == SyncOperations.DELETE) {
          when (item.entityType) {
            SyncEntityTypes.CLASSIFICATION -> deletedClassifications.put(item.entityId)
            SyncEntityTypes.DETAIL -> deletedDetails.put(item.entityId)
            SyncEntityTypes.MERCHANT -> deletedMerchants.put(item.entityId)
            SyncEntityTypes.ACCOUNT -> deletedAccounts.put(item.entityId)
            SyncEntityTypes.SCHEDULED_RULE -> deletedScheduledRules.put(item.entityId)
            SyncEntityTypes.BUDGET -> deletedBudgets.put(item.entityId)
            SyncEntityTypes.BUDGET_ITEM -> deletedBudgetItems.put(item.entityId)
          }
        } else {
          val parsed = runCatching { JSONObject(item.payloadJson) }.getOrNull() ?: return@forEach
          when (item.entityType) {
            SyncEntityTypes.CLASSIFICATION ->
              classificationsUpserts.put(sanitizeClassificationForSync(parsed, item.entityId))
            SyncEntityTypes.DETAIL ->
              detailsUpserts.put(sanitizeDetailForSync(parsed, item.entityId))
            SyncEntityTypes.MERCHANT ->
              merchantsUpserts.put(sanitizeMerchantForSync(parsed, item.entityId))
            SyncEntityTypes.ACCOUNT ->
              accountsUpserts.put(sanitizeAccountForSync(parsed, item.entityId))
            SyncEntityTypes.SCHEDULED_RULE ->
              scheduledRulesUpserts.put(sanitizeScheduledRuleForSync(parsed, item.entityId))
            SyncEntityTypes.BUDGET ->
              budgetsUpserts.put(sanitizeBudgetForSync(parsed, item.entityId))
            SyncEntityTypes.BUDGET_ITEM ->
              budgetItemsUpserts.put(sanitizeBudgetItemForSync(parsed, item.entityId))
          }
        }
      }
    }

    val adminCount =
      classificationsUpserts.length() +
        detailsUpserts.length() +
        merchantsUpserts.length() +
        accountsUpserts.length() +
        scheduledRulesUpserts.length() +
        budgetsUpserts.length() +
        budgetItemsUpserts.length() +
        deletedClassifications.length() +
        deletedDetails.length() +
        deletedMerchants.length() +
        deletedAccounts.length() +
        deletedScheduledRules.length() +
        deletedBudgets.length() +
        deletedBudgetItems.length()

    val totalItems =
      txUpsertsArray.length() + txDeletesArray.length() + reconciliationsArray.length() + adminCount
    val root = JSONObject().apply {
      put("schemaVersion", SCHEMA_VERSION)
      put("exportType", "wifi_sync_batch")
      if (deviceId.isNotBlank()) put("deviceId", deviceId)
      put("sentAtMillis", nowMillis)
      put(
        "adminChanges",
        JSONObject().apply {
          put("classifications", classificationsUpserts)
          put("details", detailsUpserts)
          put("merchants", merchantsUpserts)
          put("accounts", accountsUpserts)
          put("scheduledRules", scheduledRulesUpserts)
          put("budgets", budgetsUpserts)
          put("budgetItems", budgetItemsUpserts)
          put(
            "deletedIds",
            JSONObject().apply {
              put("classifications", deletedClassifications)
              put("details", deletedDetails)
              put("merchants", deletedMerchants)
              put("accounts", deletedAccounts)
              put("scheduledRules", deletedScheduledRules)
              put("budgets", deletedBudgets)
              put("budgetItems", deletedBudgetItems)
            },
          )
        },
      )
      put("capturedTransactions", txUpsertsArray)
      put("deletedTransactions", txDeletesArray)
      if (reconciliationsArray.length() > 0) {
        put("reconciliations", reconciliationsArray)
      }
    }

    return SyncBatchPayload(
      jsonString = if (prettyPrint) root.toString(2) else root.toString(),
      includedQueueIds = includedQueueIds,
      includedTransactionIds = includedTxIds.toList(),
      totalItems = totalItems,
      includedReconciliationIds = includedReconciliationIds.toList(),
    )
  }
}
