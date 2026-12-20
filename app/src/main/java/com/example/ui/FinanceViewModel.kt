package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AccountEntity
import com.example.data.local.AppDatabase
import com.example.data.local.BudgetEntity
import com.example.data.local.BudgetItemEntity
import com.example.data.local.ClassificationEntity
import com.example.data.local.DetailItemEntity
import com.example.data.local.DeviceStatus
import com.example.data.local.FinanceTransactionEntity
import com.example.data.local.MerchantEntity
import com.example.data.local.ScheduledRuleEntity
import com.example.data.local.SyncEntityTypes
import com.example.data.local.SyncQueueItemEntity
import com.example.data.local.SyncSettingsEntity
import com.example.data.local.SyncStatus
import com.example.data.local.TransactionTypeEntity
import com.example.data.local.TransactionTypes
import com.example.data.repository.FinanceRepository
import com.example.data.sync.BankStatementParserInfo
import com.example.data.sync.BankStatementRecord
import com.example.data.sync.ConnectivityMonitor
import com.example.data.sync.DeviceHardwareInfo
import com.example.data.sync.SharedPrefsSyncTelemetryStore
import com.example.data.sync.SyncDailyTelemetry
import com.example.data.sync.SyncManager
import com.example.data.sync.SyncPhase
import com.example.data.sync.SyncRuntimeStatus
import com.example.data.sync.WifiConnectivityObserver
import com.example.data.sync.WifiConnectivityState
import com.example.domain.FiscalPeriod
import com.example.domain.FiscalPeriodCalculator
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class MainTab {
  CAPTURAR,
  SALDOS,
  PRESUPUESTO,
  ADMIN,
}

enum class AdminSubSection {
  HUB,
  CLASSIFICATIONS,
  ACCOUNTS,
  MERCHANTS,
  SCHEDULED,
  RECONCILIATIONS,
  DOCUMENTS,
  BACKUP,
}

data class BankStatementsUiState(
  val isLoadingParsers: Boolean = false,
  val isLoadingHistory: Boolean = false,
  val isUploading: Boolean = false,
  val parsers: List<BankStatementParserInfo> = emptyList(),
  val records: List<BankStatementRecord> = emptyList(),
  val lastSuccessMessage: String? = null,
  val lastSuccessDetails: String? = null,
  val lastErrorMessage: String? = null,
)

data class DeviceRegistrationUiState(
  val isRegistering: Boolean = false,
  val isCheckingStatus: Boolean = false,
  val isRecovering: Boolean = false,
  val oneTimeRecoveryCode: String? = null,
  val oneTimeRecoveryAlias: String? = null,
  val lastStatusMessage: String? = null,
  val lastErrorMessage: String? = null,
  val lastRecoverySummary: String? = null,
)

data class CaptureFormState(
  val typeId: String = TransactionTypes.GASTO_UUID,
  val amountInput: String = "",
  val operationEpochDay: Long = FiscalPeriodCalculator.todayEpochDay(),
  val selectedClassificationId: String? = null,
  val selectedDetailId: String? = null,
  val selectedAccountId: String? = null,
  val merchantName: String = "",
  val note: String = "",
  val showNoteField: Boolean = false,
  val paymentMode: String = com.example.data.local.PaymentModes.NORMAL,
  val installmentsTotalInput: String = "3",
  val gracePeriodsInput: String = "0",
  val totalPayableInput: String = "",
  val isCreditPaymentMode: Boolean = false,
  val targetCreditAccountId: String? = null,
  val selectedReconcilesGapId: String? = null,
) {
  val amountCents: Long
    get() = FiscalPeriodCalculator.parseAmountToCents(amountInput)

  val installmentsTotal: Int?
    get() = installmentsTotalInput.trim().toIntOrNull()

  val gracePeriods: Int
    get() = gracePeriodsInput.trim().toIntOrNull()?.coerceAtLeast(0) ?: 0

  val totalPayableCents: Long?
    get() {
      val trimmed = totalPayableInput.trim()
      if (trimmed.isEmpty()) return null
      return FiscalPeriodCalculator.parseAmountToCents(trimmed).takeIf { it > 0L }
    }

  val fiscalPeriod: FiscalPeriod
    get() = FiscalPeriodCalculator.computeFiscalPeriod(operationEpochDay)

  val isCutoffApplied: Boolean
    get() = FiscalPeriodCalculator.isCutoffApplied(operationEpochDay)
}

data class TransactionDisplay(
  val entity: FinanceTransactionEntity,
  val classificationName: String,
  val detailName: String,
  val accountName: String,
  val accountShortLabel: String,
  val isWithdrawalTransfer: Boolean = false,
  val isEffectiveOutflow: Boolean = TransactionTypes.isExpense(entity.typeId),
  val isInformativeOnly: Boolean = false,
)

data class PendingRuleDisplay(
  val rule: ScheduledRuleEntity,
  val classificationName: String,
  val detailName: String,
  val accountShortLabel: String,
  val targetEpochDay: Long,
  val targetFiscalPeriod: FiscalPeriod,
  val scheduleDescription: String,
)

data class CategoryStat(
  val classificationId: String,
  val classificationName: String,
  val totalCents: Long,
  val percentage: Float,
  val monthlyBudgetCents: Long?,
) {
  val budgetRatio: Float?
    get() =
      if (monthlyBudgetCents != null && monthlyBudgetCents > 0L) {
        totalCents.toFloat() / monthlyBudgetCents.toFloat()
      } else null
}

data class FinanceUiState(
  val isLoaded: Boolean = false,
  val currentTab: MainTab = MainTab.CAPTURAR,
  val adminSubSection: AdminSubSection = AdminSubSection.HUB,
  val capture: CaptureFormState = CaptureFormState(),
  val allTypes: List<TransactionTypeEntity> = emptyList(),
  val allClassifications: List<ClassificationEntity> = emptyList(),
  val allDetails: List<DetailItemEntity> = emptyList(),
  val allAccounts: List<AccountEntity> = emptyList(),
  val allMerchants: List<MerchantEntity> = emptyList(),
  val allScheduledRules: List<ScheduledRuleEntity> = emptyList(),
  val allTransactions: List<FinanceTransactionEntity> = emptyList(),
  val allBudgets: List<com.example.data.local.BudgetEntity> = emptyList(),
  val allBudgetItems: List<com.example.data.local.BudgetItemEntity> = emptyList(),
  val allCreditPlans: List<com.example.data.local.CreditInstallmentPlanEntity> = emptyList(),
  val allReconciliations: List<com.example.data.local.AccountReconciliationEntity> = emptyList(),
  val selectedPeriod: FiscalPeriod =
    FiscalPeriodCalculator.computeFiscalPeriod(FiscalPeriodCalculator.todayEpochDay()),
  val selectedAccountFilterId: String? = null,
  val searchQuery: String = "",
  val sortTransactionsAscending: Boolean = false,
  val statsShowIncome: Boolean = false,
  val wifiState: WifiConnectivityState = WifiConnectivityState(),
  val syncSettings: SyncSettingsEntity = SyncSettingsEntity(),
  val pendingSyncQueue: List<SyncQueueItemEntity> = emptyList(),
  val syncQueueHistory: List<SyncQueueItemEntity> = emptyList(),
  val syncRuntimeStatus: SyncRuntimeStatus = SyncRuntimeStatus(),
  val syncDailyTelemetry: SyncDailyTelemetry = SyncDailyTelemetry(),
) {
  val pendingSyncCount: Int
    get() {
      val queuedTxIds =
        pendingSyncQueue
          .filter { it.entityType == SyncEntityTypes.TRANSACTION }
          .map { it.entityId }
          .toSet()
      val unqueuedUnsyncedTx =
        allTransactions.count {
          it.syncStatus != SyncStatus.SYNCED && it.id !in queuedTxIds
        }
      return pendingSyncQueue.size + unqueuedUnsyncedTx
    }

  private val classificationUsageStats: Map<String, Pair<Int, Long>> by
    lazy(LazyThreadSafetyMode.NONE) {
      val map = HashMap<String, Pair<Int, Long>>()
      allTransactions.forEach { tx ->
        val prev = map[tx.classificationId]
        val count = (prev?.first ?: 0) + 1
        val last = maxOf(prev?.second ?: 0L, tx.createdAtMillis)
        map[tx.classificationId] = count to last
      }
      map
    }

  private val detailUsageStats: Map<String, Pair<Int, Long>> by
    lazy(LazyThreadSafetyMode.NONE) {
      val map = HashMap<String, Pair<Int, Long>>()
      allTransactions.forEach { tx ->
        val prev = map[tx.detailId]
        val count = (prev?.first ?: 0) + 1
        val last = maxOf(prev?.second ?: 0L, tx.createdAtMillis)
        map[tx.detailId] = count to last
      }
      map
    }

  private val accountUsageStats: Map<String, Pair<Int, Long>> by
    lazy(LazyThreadSafetyMode.NONE) {
      val map = HashMap<String, Pair<Int, Long>>()
      allTransactions.forEach { tx ->
        val prev = map[tx.accountId]
        val count = (prev?.first ?: 0) + 1
        val last = maxOf(prev?.second ?: 0L, tx.createdAtMillis)
        map[tx.accountId] = count to last
      }
      map
    }

  private val merchantUsageStats: Map<String, Pair<Int, Long>> by
    lazy(LazyThreadSafetyMode.NONE) {
      val map = HashMap<String, Pair<Int, Long>>()
      allTransactions.forEach { tx ->
        val key = tx.merchantName?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return@forEach
        val prev = map[key]
        val count = (prev?.first ?: 0) + 1
        val last = maxOf(prev?.second ?: 0L, tx.createdAtMillis)
        map[key] = count to last
      }
      map
    }

  fun classificationUsageCount(id: String): Int = classificationUsageStats[id]?.first ?: 0

  fun detailUsageCount(id: String): Int = detailUsageStats[id]?.first ?: 0

  fun accountUsageCount(id: String): Int = accountUsageStats[id]?.first ?: 0

  fun merchantUsageCount(name: String): Int =
    merchantUsageStats[name.trim().lowercase()]?.first ?: 0

  val activeClassificationsForCapture: List<ClassificationEntity> by
    lazy(LazyThreadSafetyMode.NONE) {
      val stats = classificationUsageStats
      val targetCode = TransactionTypes.codeFor(capture.typeId)
      allClassifications
        .filter { it.isActive && TransactionTypes.codeFor(it.typeId) == targetCode }
        .sortedWith(
          compareByDescending<ClassificationEntity> { it.isPinned }
            .thenByDescending { stats[it.id]?.first ?: 0 }
            .thenByDescending { stats[it.id]?.second ?: 0L }
            .thenBy { it.sortOrder }
            .thenBy { it.name }
        )
    }

  val effectiveClassificationId: String?
    get() {
      val list = activeClassificationsForCapture
      return list.firstOrNull { it.id == capture.selectedClassificationId }?.id
        ?: list.firstOrNull()?.id
    }

  val activeDetailsForCapture: List<DetailItemEntity> by
    lazy(LazyThreadSafetyMode.NONE) {
      val classId = effectiveClassificationId ?: return@lazy emptyList()
      val stats = detailUsageStats
      allDetails
        .filter { it.isActive && it.classificationId == classId }
        .sortedWith(
          compareByDescending<DetailItemEntity> { it.isPinned }
            .thenByDescending { stats[it.id]?.first ?: 0 }
            .thenByDescending { stats[it.id]?.second ?: 0L }
            .thenBy { it.sortOrder }
            .thenBy { it.name }
        )
    }

  val effectiveDetailId: String?
    get() {
      val list = activeDetailsForCapture
      return list.firstOrNull { it.id == capture.selectedDetailId }?.id ?: list.firstOrNull()?.id
    }

  val activeAccounts: List<AccountEntity> by
    lazy(LazyThreadSafetyMode.NONE) {
      val stats = accountUsageStats
      allAccounts
        .filter { it.isActive }
        .sortedWith(
          compareByDescending<AccountEntity> { it.isPinned }
            .thenByDescending { stats[it.id]?.first ?: 0 }
            .thenByDescending { stats[it.id]?.second ?: 0L }
            .thenBy { it.sortOrder }
            .thenBy { it.name }
        )
    }

  val activeAjusteKind: com.example.domain.AjusteDetailKind?
    get() {
      if (capture.isCreditPaymentMode) return null
      val clsName = effectiveClassificationId?.let { classificationsById[it]?.name }
      val detName = effectiveDetailId?.let { detailsById[it]?.name }
      return com.example.domain.CreditAndReconciliationRules.resolveAjusteDetailKind(
        classificationName = clsName,
        detailName = detName,
      )
    }

  val isReconciliationCapture: Boolean
    get() =
      activeAjusteKind == com.example.domain.AjusteDetailKind.CASH_RECONCILIATION ||
        activeAjusteKind == com.example.domain.AjusteDetailKind.DEBIT_RECONCILIATION

  val eligibleCaptureAccounts: List<AccountEntity>
    get() {
      val kind = activeAjusteKind ?: return activeAccounts
      return activeAccounts.filter {
        com.example.domain.CreditAndReconciliationRules.isAccountAllowedForAjuste(kind, it)
      }
    }

  val effectiveAccountId: String?
    get() {
      val list = if (capture.isCreditPaymentMode) nonCreditAccounts else eligibleCaptureAccounts
      return list.firstOrNull { it.id == capture.selectedAccountId }?.id ?: list.firstOrNull()?.id
    }

  val compatibleOpenReconciliations: List<com.example.data.local.AccountReconciliationEntity>
    get() {
      if (capture.isCreditPaymentMode || activeAjusteKind != null) return emptyList()
      val accId = effectiveAccountId ?: return emptyList()
      val amt = capture.amountCents
      if (amt <= 0L) return emptyList()
      return com.example.domain.CreditAndReconciliationRules.findCompatibleOpenReconciliations(
        accountId = accId,
        isIncome = TransactionTypes.isIncome(capture.typeId),
        txOperationEpochDay = capture.operationEpochDay,
        txAmountCents = amt,
        reconciliations = allReconciliations,
      )
    }

  val activeMerchants: List<MerchantEntity> by
    lazy(LazyThreadSafetyMode.NONE) {
      val stats = merchantUsageStats
      allMerchants
        .filter { it.isActive }
        .sortedWith(
          compareByDescending<MerchantEntity> { it.isPinned }
            .thenByDescending { stats[it.name.trim().lowercase()]?.first ?: 0 }
            .thenByDescending { stats[it.name.trim().lowercase()]?.second ?: 0L }
            .thenBy { it.sortOrder }
            .thenBy { it.name }
        )
    }

  val canSaveCapture: Boolean
    get() =
      if (capture.isCreditPaymentMode) {
        capture.amountCents > 0L &&
          effectiveAccountId != null &&
          capture.targetCreditAccountId != null
      } else if (isReconciliationCapture) {
        capture.amountCents >= 0L &&
          effectiveClassificationId != null &&
          effectiveDetailId != null &&
          effectiveAccountId != null
      } else {
        capture.amountCents > 0L &&
          effectiveClassificationId != null &&
          effectiveDetailId != null &&
          effectiveAccountId != null
      }

  val creditAccounts: List<AccountEntity> by
    lazy(LazyThreadSafetyMode.NONE) { activeAccounts.filter { it.effectiveIsCredit } }

  val nonCreditAccounts: List<AccountEntity> by
    lazy(LazyThreadSafetyMode.NONE) { activeAccounts.filter { !it.effectiveIsCredit } }

  val creditTotals: com.example.domain.ConsolidatedCreditTotals by
    lazy(LazyThreadSafetyMode.NONE) {
      com.example.domain.CreditAndReconciliationRules.computeConsolidatedCreditTotals(allAccounts)
    }

  val totalBalanceCents: Long by
    lazy(LazyThreadSafetyMode.NONE) { nonCreditAccounts.sumOf { it.balanceCents } }

  val classificationsById: Map<String, ClassificationEntity> by
    lazy(LazyThreadSafetyMode.NONE) { allClassifications.associateBy { it.id } }

  val detailsById: Map<String, DetailItemEntity> by
    lazy(LazyThreadSafetyMode.NONE) { allDetails.associateBy { it.id } }

  val accountsById: Map<String, AccountEntity> by
    lazy(LazyThreadSafetyMode.NONE) { allAccounts.associateBy { it.id } }

  private fun FinanceTransactionEntity.effectivePeriodKey(): String {
    val trimmed = fiscalPeriodKey.trim()
    return if (trimmed.isNotEmpty()) trimmed
    else FiscalPeriodCalculator.computeFiscalPeriod(operationEpochDay).key
  }

  fun isWithdrawalTransaction(tx: FinanceTransactionEntity): Boolean {
    return com.example.domain.WithdrawalTransferRule.isWithdrawalTransaction(
      tx = tx,
      classificationsById = classificationsById,
      detailsById = detailsById,
    )
  }

  private fun isOperatingExpense(tx: FinanceTransactionEntity): Boolean {
    return TransactionTypes.isExpense(tx.typeId) &&
      !tx.isLineReserveOnly &&
      tx.transactionKind != com.example.data.local.TransactionKinds.CREDIT_PAYMENT &&
      tx.transactionKind != com.example.data.local.TransactionKinds.BALANCE_ADJUSTMENT &&
      tx.transactionKind != com.example.data.local.TransactionKinds.INTERNAL_WITHDRAWAL
  }

  private fun isOperatingIncome(tx: FinanceTransactionEntity): Boolean {
    return TransactionTypes.isIncome(tx.typeId) &&
      !isWithdrawalTransaction(tx) &&
      tx.transactionKind != com.example.data.local.TransactionKinds.BALANCE_ADJUSTMENT &&
      tx.transactionKind != com.example.data.local.TransactionKinds.INTERNAL_WITHDRAWAL
  }

  private fun effectiveAccountIdFor(tx: FinanceTransactionEntity): String {
    return com.example.domain.WithdrawalTransferRule.effectiveAccountId(
      tx = tx,
      classificationsById = classificationsById,
      detailsById = detailsById,
      accounts = allAccounts,
    )
  }

  private fun transactionTouchesSelectedAccount(tx: FinanceTransactionEntity): Boolean {
    val filterAccId = selectedAccountFilterId ?: return true
    if (tx.transactionKind == com.example.data.local.TransactionKinds.CREDIT_PAYMENT) {
      return tx.accountId == filterAccId || tx.targetAccountId == filterAccId
    }
    if (isWithdrawalTransaction(tx)) {
      val resolved =
        com.example.domain.WithdrawalTransferRule.resolveWithdrawalAccounts(
          selectedAccountId = tx.accountId,
          accounts = allAccounts,
        )
      return resolved?.debitAccountId == filterAccId || resolved?.cashAccountId == filterAccId
    }
    return effectiveAccountIdFor(tx) == filterAccId
  }

  val periodTransactions: List<TransactionDisplay> by
    lazy(LazyThreadSafetyMode.NONE) {
      val classMap = classificationsById
      val detMap = detailsById
      val accMap = accountsById
      val query = searchQuery.trim().lowercase()
      val dateComparator =
        if (sortTransactionsAscending) {
          compareBy<FinanceTransactionEntity> { it.operationEpochDay }.thenBy { it.createdAtMillis }
        } else {
          compareByDescending<FinanceTransactionEntity> { it.operationEpochDay }
            .thenByDescending { it.createdAtMillis }
        }
      allTransactions
        .filter { it.effectivePeriodKey() == selectedPeriod.key }
        .filter { transactionTouchesSelectedAccount(it) }
        .sortedWith(dateComparator)
        .map { tx ->
          val isWithdrawal = isWithdrawalTransaction(tx)
          val isCreditPayment =
            tx.transactionKind == com.example.data.local.TransactionKinds.CREDIT_PAYMENT
          val effectiveAccId = effectiveAccountIdFor(tx)
          val resolved =
            if (isWithdrawal) {
              com.example.domain.WithdrawalTransferRule.resolveWithdrawalAccounts(
                selectedAccountId = tx.accountId,
                accounts = allAccounts,
              )
            } else null
          val shortLabel =
            when {
              isCreditPayment && !tx.targetAccountId.isNullOrBlank() -> {
                val srcLbl = accMap[tx.accountId]?.shortLabel ?: "Origen"
                val dstLbl = accMap[tx.targetAccountId]?.shortLabel ?: "Crédito"
                "$srcLbl → $dstLbl"
              }
              resolved != null -> {
                val debitLbl = accMap[resolved.debitAccountId]?.shortLabel ?: "Débito"
                val cashLbl = accMap[resolved.cashAccountId]?.shortLabel ?: "Efectivo"
                "$debitLbl → $cashLbl"
              }
              else -> accMap[effectiveAccId]?.shortLabel ?: "Cuenta"
            }
          val isOutflow =
            when {
              isCreditPayment -> selectedAccountFilterId == null || selectedAccountFilterId == tx.accountId
              isWithdrawal -> selectedAccountFilterId != null && selectedAccountFilterId == resolved?.debitAccountId
              else -> TransactionTypes.isExpense(tx.typeId)
            }
          val isInformative =
            isCreditPayment ||
              tx.isLineReserveOnly ||
              tx.transactionKind == com.example.data.local.TransactionKinds.BALANCE_ADJUSTMENT
          TransactionDisplay(
            entity = tx,
            classificationName =
              if (isCreditPayment) "Pago a Crédito"
              else classMap[tx.classificationId]?.name ?: "Sin clasificación",
            detailName =
              if (isCreditPayment) accMap[tx.targetAccountId]?.name ?: "Tarjeta / Préstamo"
              else detMap[tx.detailId]?.name ?: "Sin detalle",
            accountName = accMap[effectiveAccId]?.name ?: "Cuenta",
            accountShortLabel = shortLabel,
            isWithdrawalTransfer = isWithdrawal,
            isEffectiveOutflow = isOutflow,
            isInformativeOnly = isInformative,
          )
        }
        .filter { d ->
          if (query.isEmpty()) true
          else {
            d.classificationName.lowercase().contains(query) ||
              d.detailName.lowercase().contains(query) ||
              d.accountName.lowercase().contains(query) ||
              d.accountShortLabel.lowercase().contains(query) ||
              (d.entity.merchantName?.lowercase()?.contains(query) == true) ||
              (d.entity.note?.lowercase()?.contains(query) == true)
          }
        }
    }

  /**
   * Real income of the selected fiscal period, excluding internal withdrawals and balance adjustments.
   */
  val periodIncomeCents: Long by
    lazy(LazyThreadSafetyMode.NONE) {
      allTransactions
        .filter {
          it.effectivePeriodKey() == selectedPeriod.key &&
            (selectedAccountFilterId == null ||
              effectiveAccountIdFor(it) == selectedAccountFilterId) &&
            isOperatingIncome(it)
        }
        .sumOf { it.amountCents }
    }

  val periodExpenseCents: Long by
    lazy(LazyThreadSafetyMode.NONE) {
      allTransactions
        .filter {
          it.effectivePeriodKey() == selectedPeriod.key &&
            (selectedAccountFilterId == null ||
              effectiveAccountIdFor(it) == selectedAccountFilterId) &&
            isOperatingExpense(it)
        }
        .sumOf { it.amountCents }
    }

  val currentFiscalPeriod: FiscalPeriod by
    lazy(LazyThreadSafetyMode.NONE) {
      FiscalPeriodCalculator.computeFiscalPeriod(FiscalPeriodCalculator.todayEpochDay())
    }

  val latestCapturedPeriodKey: String? by
    lazy(LazyThreadSafetyMode.NONE) {
      allTransactions.maxOfOrNull { it.effectivePeriodKey() }
    }

  val canNavigateNextPeriod: Boolean
    get() {
      val latest = latestCapturedPeriodKey ?: return false
      return selectedPeriod.next().key <= latest
    }

  val isSelectedPeriodReadOnly: Boolean
    get() = selectedPeriod.key < currentFiscalPeriod.key

  fun isTransactionEditable(tx: FinanceTransactionEntity): Boolean {
    return tx.effectivePeriodKey() >= currentFiscalPeriod.key &&
      com.example.domain.CreditAndReconciliationRules.canEditTransaction(tx).isValid
  }

  fun isTransactionDeletable(tx: FinanceTransactionEntity): Boolean {
    return tx.effectivePeriodKey() >= currentFiscalPeriod.key &&
      com.example.domain.CreditAndReconciliationRules.canDeleteTransaction(tx).isValid
  }

  private fun computeBalanceDeltas(tx: FinanceTransactionEntity): Map<String, Long> {
    if (!tx.reconcilesGapId.isNullOrBlank()) return emptyMap()
    if (tx.transactionKind == com.example.data.local.TransactionKinds.CREDIT_PAYMENT &&
      !tx.targetAccountId.isNullOrBlank()
    ) {
      return if (tx.accountId == tx.targetAccountId) emptyMap()
      else mapOf(tx.accountId to -tx.amountCents, tx.targetAccountId to tx.amountCents)
    }
    if (tx.installmentNumber != null) {
      val interest = (tx.interestPortionCents ?: 0L).coerceAtLeast(0L)
      return if (interest > 0L) mapOf(tx.accountId to -interest) else emptyMap()
    }
    return com.example.domain.WithdrawalTransferRule.computeAccountBalanceDeltas(
      tx = tx,
      classificationsById = classificationsById,
      detailsById = detailsById,
      accounts = allAccounts,
    )
  }

  fun accountBalancesForPeriod(periodKey: String): Map<String, Long> {
    val map = HashMap<String, Long>()
    allTransactions
      .filter { it.effectivePeriodKey() == periodKey }
      .forEach { tx ->
        computeBalanceDeltas(tx).forEach { (accId, delta) ->
          map[accId] = (map[accId] ?: 0L) + delta
        }
      }
    return map
  }

  val periodAccountBalancesCents: Map<String, Long> by
    lazy(LazyThreadSafetyMode.NONE) { accountBalancesForPeriod(selectedPeriod.key) }

  fun periodAccountBalanceCents(accountId: String): Long =
    periodAccountBalancesCents[accountId] ?: 0L

  val capturePeriodAccountBalancesCents: Map<String, Long> by
    lazy(LazyThreadSafetyMode.NONE) {
      val captureKey = capture.fiscalPeriod.key
      if (captureKey == selectedPeriod.key) {
        periodAccountBalancesCents
      } else {
        accountBalancesForPeriod(captureKey)
      }
    }

  fun captureAccountBalanceCents(accountId: String): Long =
    capturePeriodAccountBalancesCents[accountId] ?: 0L

  val periodNetBalanceCents: Long by
    lazy(LazyThreadSafetyMode.NONE) {
      val filterAccId = selectedAccountFilterId
      if (filterAccId != null) {
        periodAccountBalanceCents(filterAccId)
      } else {
        periodIncomeCents - periodExpenseCents
      }
    }

  val accumulatedBalanceUpToSelectedPeriodCents: Long by
    lazy(LazyThreadSafetyMode.NONE) {
      val liquidIds = nonCreditAccounts.map { it.id }.toSet()
      val filterAccId = selectedAccountFilterId
      var total = 0L
      allTransactions
        .filter { it.effectivePeriodKey() <= selectedPeriod.key }
        .forEach { tx ->
          computeBalanceDeltas(tx).forEach { (accId, delta) ->
            if (filterAccId != null) {
              if (accId == filterAccId) total += delta
            } else if (accId in liquidIds) {
              total += delta
            }
          }
        }
      total
    }

  val expenseBreakdown: List<CategoryStat> by
    lazy(LazyThreadSafetyMode.NONE) { buildBreakdown(TransactionTypes.GASTO_UUID, periodExpenseCents) }

  val incomeBreakdown: List<CategoryStat> by
    lazy(LazyThreadSafetyMode.NONE) { buildBreakdown(TransactionTypes.INGRESO_UUID, periodIncomeCents) }

  val mayorRubro: CategoryStat?
    get() = expenseBreakdown.firstOrNull()

  private fun buildBreakdown(typeId: String, totalForType: Long): List<CategoryStat> {
    val classMap = classificationsById
    val isInc = TransactionTypes.isIncome(typeId)
    val grouped =
      allTransactions
        .filter {
          it.effectivePeriodKey() == selectedPeriod.key &&
            (selectedAccountFilterId == null ||
              effectiveAccountIdFor(it) == selectedAccountFilterId) &&
            (if (isInc) isOperatingIncome(it) else isOperatingExpense(it))
        }
        .groupBy { it.classificationId }
    return grouped
      .map { (classId, txs) ->
        val sum = txs.sumOf { it.amountCents }
        val pct = if (totalForType > 0L) (sum.toFloat() / totalForType.toFloat()) * 100f else 0f
        val cls = classMap[classId]
        CategoryStat(
          classificationId = classId,
          classificationName = cls?.name ?: "Otro",
          totalCents = sum,
          percentage = pct,
          monthlyBudgetCents = cls?.monthlyBudgetCents,
        )
      }
      .sortedByDescending { it.totalCents }
  }

  val pendingScheduledRules: List<PendingRuleDisplay> by
    lazy(LazyThreadSafetyMode.NONE) {
      val classMap = classificationsById
      val detMap = detailsById
      val accMap = accountsById

      com.example.data.notifications.FinanceAlertEvaluator
        .findPendingScheduledRules(allScheduledRules)
        .map { match ->
          val rule = match.rule
          val dayDesc =
            if (rule.isEndOfMonth) "Fin de mes"
            else if (rule.dayOfMonth == 15) "Día 15 quincenal"
            else "Día ${rule.dayOfMonth} mensual"
          PendingRuleDisplay(
            rule = rule,
            classificationName = classMap[rule.classificationId]?.name ?: "",
            detailName = detMap[rule.detailId]?.name ?: "",
            accountShortLabel = accMap[rule.accountId]?.shortLabel ?: "Cuenta",
            targetEpochDay = match.targetEpochDay,
            targetFiscalPeriod = match.targetFiscalPeriod,
            scheduleDescription = dayDesc,
          )
        }
    }

  val selectedPeriodBudgetSummary: com.example.domain.BudgetPeriodSummary by
    lazy(LazyThreadSafetyMode.NONE) {
      com.example.domain.BudgetEngine.evaluatePeriod(
        period = selectedPeriod,
        budgets = allBudgets,
        budgetItems = allBudgetItems,
        transactions = allTransactions,
        classifications = allClassifications,
        details = allDetails,
        scheduledRules = allScheduledRules,
      )
    }

  val captureBudgetImpact: com.example.domain.BudgetImpactPreview? by
    lazy(LazyThreadSafetyMode.NONE) {
      if (!TransactionTypes.isExpense(capture.typeId) || capture.amountCents <= 0L) {
        return@lazy null
      }
      val capturePeriod = capture.fiscalPeriod
      val summary =
        if (capturePeriod.key == selectedPeriod.key) {
          selectedPeriodBudgetSummary
        } else {
          com.example.domain.BudgetEngine.evaluatePeriod(
            period = capturePeriod,
            budgets = allBudgets,
            budgetItems = allBudgetItems,
            transactions = allTransactions,
            classifications = allClassifications,
            details = allDetails,
            scheduledRules = allScheduledRules,
          )
        }
      com.example.domain.BudgetEngine.computeImpactPreview(
        typeId = capture.typeId,
        classificationId = effectiveClassificationId,
        detailId = effectiveDetailId,
        amountCents = capture.amountCents,
        summary = summary,
      )
    }

  val selectedPeriodBudgetSuggestions: com.example.domain.BudgetSuggestionsResult by
    lazy(LazyThreadSafetyMode.NONE) {
      com.example.domain.BudgetEngine.computeSuggestions(
        referencePeriod = selectedPeriod,
        transactions = allTransactions,
        classifications = allClassifications,
        details = allDetails,
        lookbackPeriods = 3,
      )
    }
}

class FinanceViewModel(application: Application) : AndroidViewModel(application) {
  private val dao = AppDatabase.getInstance(application).financeDao()
  private val repository = FinanceRepository(dao)
  private val connectivityMonitor: ConnectivityMonitor = WifiConnectivityObserver(application)
  private val syncTelemetry = SharedPrefsSyncTelemetryStore.getInstance(application)
  private val syncManager = SyncManager.shared(application)

  private val currentTab = MutableStateFlow(MainTab.CAPTURAR)
  private val adminSubSection = MutableStateFlow(AdminSubSection.HUB)
  private val captureForm = MutableStateFlow(CaptureFormState())
  private val selectedPeriod =
    MutableStateFlow(
      FiscalPeriodCalculator.computeFiscalPeriod(FiscalPeriodCalculator.todayEpochDay())
    )
  private val selectedAccountFilterId = MutableStateFlow<String?>(null)
  private val searchQuery = MutableStateFlow("")
  private val sortTransactionsAscending = MutableStateFlow(false)
  private val statsShowIncome = MutableStateFlow(false)

  private val _snackbarMessages = MutableSharedFlow<String>(extraBufferCapacity = 8)
  val snackbarMessages: SharedFlow<String> = _snackbarMessages.asSharedFlow()

  private val _isDownloadingStatement = MutableStateFlow(false)
  val isDownloadingStatement: StateFlow<Boolean> = _isDownloadingStatement.asStateFlow()

  private var wasWifiConnected = false
  private var wifiSessionEpoch = 0
  private var lastAutoPushAttemptKey: String? = null
  private var lastAutoPullSessionEpoch = -1
  private var debouncedPushJob: Job? = null
  private val foregroundResumeTick = MutableStateFlow(0)
  @Volatile private var latestTriggerState: AutoSyncTriggerState? = null

  private val catalogFlows =
    combine(
      repository.types,
      repository.classifications,
      repository.details,
      repository.accounts,
      combine(
        repository.merchants,
        repository.scheduledRules,
        repository.budgets,
        repository.budgetItems,
        combine(repository.creditPlans, repository.reconciliations) { cp, rec -> cp to rec },
      ) { m, r, b, bi, cpRec ->
        CatalogExtrasSnapshot(
          merchants = m,
          rules = r,
          budgets = b,
          budgetItems = bi,
          creditPlans = cpRec.first,
          reconciliations = cpRec.second,
        )
      },
    ) { types, classifications, details, accounts, extras ->
      CatalogSnapshot(
        types = types,
        classifications = classifications,
        details = details,
        accounts = accounts,
        merchants = extras.merchants,
        rules = extras.rules,
        budgets = extras.budgets,
        budgetItems = extras.budgetItems,
        creditPlans = extras.creditPlans,
        reconciliations = extras.reconciliations,
      )
    }

  private val uiControlFlows =
    combine(
      currentTab,
      adminSubSection,
      captureForm,
      selectedPeriod,
      combine(selectedAccountFilterId, searchQuery, sortTransactionsAscending, statsShowIncome) {
        accId,
        q,
        sortAsc,
        showInc ->
        FilterControlsSnapshot(accId, q, sortAsc, showInc)
      },
    ) { tab, adminSub, capture, period, filters ->
      UiControlSnapshot(
        tab = tab,
        adminSub = adminSub,
        capture = capture,
        period = period,
        accountFilterId = filters.accountFilterId,
        searchQuery = filters.searchQuery,
        sortTransactionsAscending = filters.sortTransactionsAscending,
        statsShowIncome = filters.statsShowIncome,
      )
    }

  private val syncFlows =
    combine(
      connectivityMonitor.connectivityState,
      repository.syncSettings,
      repository.pendingSyncQueue,
      repository.allSyncQueue,
      combine(syncManager.runtimeStatus, syncTelemetry.telemetryState) { runtime, telemetry ->
        runtime to telemetry
      },
    ) { wifi, settings, pendingQueue, queueHistory, runtimeAndTelemetry ->
      SyncSnapshot(
        wifiState = wifi,
        settings = settings ?: SyncSettingsEntity(),
        pendingQueue = pendingQueue,
        queueHistory = queueHistory,
        runtimeStatus = runtimeAndTelemetry.first,
        dailyTelemetry = runtimeAndTelemetry.second,
      )
    }

  val uiState: StateFlow<FinanceUiState> =
    combine(catalogFlows, repository.transactions, uiControlFlows, syncFlows) {
        catalogs,
        txs,
        controls,
        sync ->
        FinanceUiState(
          isLoaded = true,
          currentTab = controls.tab,
          adminSubSection = controls.adminSub,
          capture = controls.capture,
          allTypes = catalogs.types,
          allClassifications = catalogs.classifications,
          allDetails = catalogs.details,
          allAccounts = catalogs.accounts,
          allMerchants = catalogs.merchants,
          allScheduledRules = catalogs.rules,
          allBudgets = catalogs.budgets,
          allBudgetItems = catalogs.budgetItems,
          allCreditPlans = catalogs.creditPlans,
          allReconciliations = catalogs.reconciliations,
          allTransactions = txs,
          selectedPeriod = controls.period,
          selectedAccountFilterId = controls.accountFilterId,
          searchQuery = controls.searchQuery,
          sortTransactionsAscending = controls.sortTransactionsAscending,
          statsShowIncome = controls.statsShowIncome,
          wifiState = sync.wifiState,
          syncSettings = sync.settings,
          pendingSyncQueue = sync.pendingQueue,
          syncQueueHistory = sync.queueHistory,
          syncRuntimeStatus = sync.runtimeStatus,
          syncDailyTelemetry = sync.dailyTelemetry,
        )
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = FinanceUiState(),
      )

  init {
    com.example.data.notifications.AppNotificationHelper.ensureChannelsCreated(application)
    com.example.data.notifications.FinanceAlertsScheduler.schedulePeriodic(application)
    viewModelScope.launch { repository.ensureSeeded() }
    observeWifiForAutoSync()
    observePendingScheduledRulesForNotifications()
  }

  private fun observePendingScheduledRulesForNotifications() {
    viewModelScope.launch {
      uiState
        .distinctUntilChanged { old, new ->
          old.pendingScheduledRules.map { "${it.rule.id}:${it.targetFiscalPeriod.key}" } ==
            new.pendingScheduledRules.map { "${it.rule.id}:${it.targetFiscalPeriod.key}" }
        }
        .collect { state ->
          if (!state.isLoaded) return@collect
          com.example.data.notifications.FinanceAlertEvaluator.evaluateAndNotifyScheduledRules(
            context = getApplication<Application>(),
            allScheduledRules = state.allScheduledRules,
          )
        }
    }
  }

  private fun observeWifiForAutoSync() {
    viewModelScope.launch {
      combine(
          connectivityMonitor.connectivityState,
          repository.syncSettings,
          repository.pendingSyncQueue,
          repository.transactions,
          foregroundResumeTick,
        ) { wifi, settings, pendingQueue, txs, resumeTick ->
          val effectiveSettings = settings ?: SyncSettingsEntity()
          val queuedTxIds =
            pendingQueue
              .filter { it.entityType == SyncEntityTypes.TRANSACTION }
              .map { it.entityId }
              .toSet()
          val unqueuedUnsyncedTx =
            txs.count { it.syncStatus != SyncStatus.SYNCED && it.id !in queuedTxIds }
          val pendingCount = pendingQueue.size + unqueuedUnsyncedTx
          val maxQueueId = pendingQueue.maxOfOrNull { it.id } ?: 0L
          AutoSyncTriggerState(
            isWifiConnected = wifi.isWifiConnected,
            autoSyncOnWifi = effectiveSettings.autoSyncOnWifi,
            apiEndpointUrl = effectiveSettings.apiEndpointUrl,
            isDeviceRevoked = effectiveSettings.isDeviceRevoked,
            isDeviceEnrolled = effectiveSettings.isDeviceEnrolled,
            pendingCount = pendingCount,
            maxQueueId = maxQueueId,
            resumeTick = resumeTick,
          )
        }
        .distinctUntilChanged()
        .collect { trigger ->
          latestTriggerState = trigger
          val justConnectedWifi = trigger.isWifiConnected && !wasWifiConnected
          if (justConnectedWifi) {
            wifiSessionEpoch++
          }
          wasWifiConnected = trigger.isWifiConnected

          val revoked = trigger.isDeviceRevoked
          syncManager.refreshIdleStatus(
            isWifiConnected = trigger.isWifiConnected,
            pendingCount = trigger.pendingCount,
            apiUrlConfigured = trigger.apiEndpointUrl.isNotBlank(),
            isDeviceRevoked = revoked,
          )

          val appCtx = getApplication<Application>()
          if (revoked || !trigger.autoSyncOnWifi || trigger.apiEndpointUrl.isBlank()) {
            debouncedPushJob?.cancel()
            debouncedPushJob = null
            com.example.data.sync.WifiSyncScheduler.cancelAll(appCtx)
            return@collect
          }

          com.example.data.sync.WifiSyncScheduler.schedulePeriodicOnWifi(appCtx)

          if (!trigger.isWifiConnected) {
            debouncedPushJob?.cancel()
            debouncedPushJob = null
            if (trigger.pendingCount > 0) {
              // Schedule background push-only worker for when Wi-Fi becomes available
              com.example.data.sync.WifiSyncScheduler.scheduleImmediateOnWifi(appCtx)
            }
            return@collect
          }

          // 1. Debounced foreground Push (5 min inactivity) to batch captures/edits into 1 POST /batch
          if (trigger.pendingCount > 0) {
            val attemptKey =
              "${wifiSessionEpoch}_${trigger.resumeTick}_${trigger.maxQueueId}_${trigger.pendingCount}_${trigger.apiEndpointUrl}"
            if (attemptKey != lastAutoPushAttemptKey) {
              lastAutoPushAttemptKey = attemptKey
              debouncedPushJob?.cancel()
              debouncedPushJob =
                viewModelScope.launch {
                  delay(SyncManager.PUSH_DEBOUNCE_MS)
                  val result =
                    syncManager.syncPendingIfReady(
                      isWifiConnected = true,
                      pullAfterPush = false,
                      respectBackoff = true,
                      respectPullCooldown = true,
                    )
                  if (result.phase == SyncPhase.SYNCED && result.lastSentCount > 0) {
                    val summary = "Sincronización Wi-Fi automática: ${result.lastSentCount} enviados"
                    _snackbarMessages.tryEmit(summary)
                    com.example.data.notifications.AppNotificationHelper.notifyWifiSyncCompleted(
                      context = appCtx,
                      sentCount = result.lastSentCount,
                      pulledCount = 0,
                    )
                  }
                }
            }
          } else {
            debouncedPushJob?.cancel()
            debouncedPushJob = null
          }

          // 2. Cooldown-guarded Pull (60 min) on Wi-Fi connect / cold launch (never loops since=0)
          if (
            justConnectedWifi &&
              trigger.isDeviceEnrolled &&
              wifiSessionEpoch != lastAutoPullSessionEpoch
          ) {
            lastAutoPullSessionEpoch = wifiSessionEpoch
            viewModelScope.launch {
              val result =
                syncManager.pullRemoteChanges(
                  isWifiConnected = true,
                  respectBackoff = true,
                  respectPullCooldown = true,
                )
              if (result.phase == SyncPhase.SYNCED && result.lastPulledCount > 0) {
                val summary =
                  "Sincronización Wi-Fi automática: ${result.lastPulledCount} descargados"
                _snackbarMessages.tryEmit(summary)
                com.example.data.notifications.AppNotificationHelper.notifyWifiSyncCompleted(
                  context = appCtx,
                  sentCount = 0,
                  pulledCount = result.lastPulledCount,
                )
              }
            }
          }
        }
    }
  }

  fun onAppForegrounded() {
    if (latestTriggerState?.pendingCount?.let { it > 0 } == true) {
      foregroundResumeTick.update { it + 1 }
    }
  }

  fun onAppBackgrounded() {
    debouncedPushJob?.cancel()
    debouncedPushJob = null
    lastAutoPushAttemptKey = null
    val trigger = latestTriggerState ?: return
    if (
      !trigger.isDeviceRevoked &&
        trigger.autoSyncOnWifi &&
        trigger.apiEndpointUrl.isNotBlank() &&
        trigger.pendingCount > 0
    ) {
      com.example.data.sync.WifiSyncScheduler.scheduleImmediateOnWifi(getApplication())
    }
  }

  override fun onCleared() {
    onAppBackgrounded()
    connectivityMonitor.stop()
    super.onCleared()
  }

  // --- Navigation ---
  fun selectTab(tab: MainTab) {
    currentTab.value = tab
    if (tab != MainTab.ADMIN) {
      adminSubSection.value = AdminSubSection.HUB
    }
  }

  fun openAdminSection(section: AdminSubSection) {
    currentTab.value = MainTab.ADMIN
    adminSubSection.value = section
  }

  // --- Capture Actions ---
  fun selectType(typeId: String) {
    val resolvedTypeId = TransactionTypes.uuidForCode(TransactionTypes.codeFor(typeId))
    val targetCode = TransactionTypes.codeFor(resolvedTypeId)
    captureForm.update { form ->
      val firstClass =
        uiState.value.allClassifications
          .firstOrNull { it.isActive && TransactionTypes.codeFor(it.typeId) == targetCode }
          ?.id
      val firstDetail =
        firstClass?.let { cid ->
          uiState.value.allDetails.firstOrNull { it.isActive && it.classificationId == cid }?.id
        }
      form.copy(
        typeId = resolvedTypeId,
        selectedClassificationId = firstClass,
        selectedDetailId = firstDetail,
      )
    }
  }

  fun selectClassification(classificationId: String) {
    val firstDetail =
      uiState.value.allDetails
        .firstOrNull { it.isActive && it.classificationId == classificationId }
        ?.id
    captureForm.update {
      it.copy(selectedClassificationId = classificationId, selectedDetailId = firstDetail)
    }
  }

  fun selectDetail(detailId: String) {
    val state = uiState.value
    val classId = state.effectiveClassificationId
    val isValesIncome =
      classId != null &&
        com.example.domain.WithdrawalTransferRule.isValesIncomeHierarchy(
          typeId = state.capture.typeId,
          classificationName = state.classificationsById[classId]?.name,
          detailName = state.detailsById[detailId]?.name,
        )
    val valesAccountId =
      if (isValesIncome) {
        com.example.domain.WithdrawalTransferRule.resolveValesAccountId(state.allAccounts)
      } else null
    captureForm.update {
      it.copy(
        selectedDetailId = detailId,
        selectedAccountId = valesAccountId ?: it.selectedAccountId,
      )
    }
  }

  fun selectAccount(accountId: String) {
    captureForm.update { it.copy(selectedAccountId = accountId) }
  }

  fun setPaymentMode(mode: String) {
    captureForm.update { it.copy(paymentMode = mode) }
  }

  fun setInstallmentsTotalInput(value: String) {
    captureForm.update { it.copy(installmentsTotalInput = value.filter { ch -> ch.isDigit() }.take(3)) }
  }

  fun setGracePeriodsInput(value: String) {
    captureForm.update { it.copy(gracePeriodsInput = value.filter { ch -> ch.isDigit() }.take(2)) }
  }

  fun setTotalPayableInput(value: String) {
    captureForm.update { it.copy(totalPayableInput = value) }
  }

  fun toggleCreditPaymentMode(enabled: Boolean, preselectedTargetAccountId: String? = null) {
    val state = uiState.value
    captureForm.update { form ->
      val defaultCreditId =
        preselectedTargetAccountId
          ?: form.targetCreditAccountId?.takeIf { id -> state.creditAccounts.any { it.id == id } }
          ?: state.creditAccounts.firstOrNull()?.id
      val defaultSourceId =
        form.selectedAccountId?.takeIf { id -> state.nonCreditAccounts.any { it.id == id } }
          ?: state.nonCreditAccounts.firstOrNull()?.id
      form.copy(
        isCreditPaymentMode = enabled,
        typeId = if (enabled) TransactionTypes.GASTO_UUID else form.typeId,
        selectedAccountId = if (enabled) defaultSourceId else form.selectedAccountId,
        targetCreditAccountId = if (enabled) defaultCreditId else null,
      )
    }
  }

  fun selectTargetCreditAccount(accountId: String) {
    captureForm.update { it.copy(targetCreditAccountId = accountId) }
  }

  fun openPayCreditForAccount(creditAccountId: String) {
    toggleCreditPaymentMode(enabled = true, preselectedTargetAccountId = creditAccountId)
    currentTab.value = MainTab.CAPTURAR
  }

  fun setSelectedReconcilesGapId(gapId: String?) {
    captureForm.update { it.copy(selectedReconcilesGapId = gapId) }
  }

  fun setOperationDate(epochDay: Long) {
    captureForm.update { it.copy(operationEpochDay = epochDay) }
  }

  fun setMerchantName(name: String) {
    captureForm.update { it.copy(merchantName = name) }
  }

  fun toggleNoteField(show: Boolean) {
    captureForm.update { it.copy(showNoteField = show) }
  }

  fun setNote(note: String) {
    captureForm.update { it.copy(note = note) }
  }

  fun onKeypadDigit(digit: Char) {
    captureForm.update { form ->
      val cur = form.amountInput
      val dotIdx = cur.indexOf('.')
      if (dotIdx >= 0 && cur.length - dotIdx - 1 >= 2) return@update form
      if (cur.length >= 10) return@update form
      val next =
        when {
          cur == "0" && digit == '0' -> "0"
          cur == "0" && digit != '0' -> digit.toString()
          else -> cur + digit
        }
      form.copy(amountInput = next)
    }
  }

  fun onKeypadDecimal() {
    captureForm.update { form ->
      if (form.amountInput.contains('.')) form
      else if (form.amountInput.isEmpty()) form.copy(amountInput = "0.")
      else form.copy(amountInput = form.amountInput + ".")
    }
  }

  fun onKeypadBackspace() {
    captureForm.update { form ->
      if (form.amountInput.isEmpty()) form
      else form.copy(amountInput = form.amountInput.dropLast(1))
    }
  }

  fun clearAmount() {
    captureForm.update { it.copy(amountInput = "") }
  }

  fun applyIncomeShortcut(
    amountText: String,
    classificationName: String,
    detailName: String,
    accountKind: String?,
  ) {
    val state = uiState.value
    val cls =
      state.allClassifications.firstOrNull {
        it.isActive &&
          TransactionTypes.isIncome(it.typeId) &&
          it.name.equals(classificationName, ignoreCase = true)
      }
    val det =
      cls?.let { c ->
        state.allDetails.firstOrNull {
          it.isActive && it.classificationId == c.id && it.name.equals(detailName, ignoreCase = true)
        }
      }
    val acc =
      accountKind?.let { kind ->
        state.activeAccounts.firstOrNull { it.accountKind == kind }
      }
    captureForm.update { form ->
      form.copy(
        typeId = TransactionTypes.INGRESO_UUID,
        amountInput = amountText,
        selectedClassificationId = cls?.id ?: form.selectedClassificationId,
        selectedDetailId = det?.id ?: form.selectedDetailId,
        selectedAccountId = acc?.id ?: form.selectedAccountId,
      )
    }
  }

  private fun buildValidatedTransaction(
    state: FinanceUiState,
    operationEpochDay: Long,
    fiscalPeriod: FiscalPeriod,
    typeId: String,
    classificationId: String,
    detailId: String,
    accountId: String,
    amountCents: Long,
    merchantName: String?,
    note: String?,
  ): Pair<FinanceTransactionEntity, Boolean>? {
    val resolvedTypeId = TransactionTypes.uuidForCode(TransactionTypes.codeFor(typeId))
    val className = state.classificationsById[classificationId]?.name
    val detailName = state.detailsById[detailId]?.name

    val isWithdrawal =
      com.example.domain.WithdrawalTransferRule.isWithdrawalHierarchy(
        typeId = resolvedTypeId,
        classificationName = className,
        detailName = detailName,
      )
    if (isWithdrawal) {
      val resolvedAccounts =
        com.example.domain.WithdrawalTransferRule.resolveWithdrawalAccounts(
          selectedAccountId = accountId,
          accounts = state.allAccounts,
        )
      if (resolvedAccounts == null) {
        _snackbarMessages.tryEmit(
          "Cuenta inválida para Retiro: selecciona una cuenta de Débito o Efectivo"
        )
        return null
      }
    }

    val isValesIncome =
      com.example.domain.WithdrawalTransferRule.isValesIncomeHierarchy(
        typeId = resolvedTypeId,
        classificationName = className,
        detailName = detailName,
      )
    val effectiveAccountIdToSave =
      if (isValesIncome) {
        com.example.domain.WithdrawalTransferRule.resolveValesAccountId(state.allAccounts)
          ?: accountId
      } else {
        accountId
      }

    val now = System.currentTimeMillis()
    val tx =
      FinanceTransactionEntity(
        id = UUID.randomUUID().toString(),
        createdAtMillis = now,
        operationEpochDay = operationEpochDay,
        fiscalPeriodKey = fiscalPeriod.key,
        fiscalPeriodLabel = fiscalPeriod.label,
        typeId = resolvedTypeId,
        classificationId = classificationId,
        detailId = detailId,
        accountId = effectiveAccountIdToSave,
        merchantName = merchantName,
        amountCents = amountCents,
        note = note,
        updatedAtMillis = now,
        syncStatus = SyncStatus.PENDING,
        syncedAtMillis = null,
      )
    return tx to isWithdrawal
  }

  private fun checkAndNotifyBudgetAlerts(
    state: FinanceUiState,
    savedTx: FinanceTransactionEntity,
  ) {
    if (!TransactionTypes.isExpense(savedTx.typeId) || state.isWithdrawalTransaction(savedTx)) {
      return
    }
    val period = FiscalPeriodCalculator.computeFiscalPeriod(savedTx.operationEpochDay)
    com.example.data.notifications.FinanceAlertEvaluator.evaluateAndNotifyBudgetForPeriod(
      context = getApplication<Application>(),
      period = period,
      budgets = state.allBudgets,
      budgetItems = state.allBudgetItems,
      transactions = state.allTransactions + savedTx,
      classifications = state.allClassifications,
      details = state.allDetails,
      scheduledRules = state.allScheduledRules,
      focusClassificationId = savedTx.classificationId,
    )
  }

  fun saveCapturedTransaction() {
    val state = uiState.value
    if (!state.canSaveCapture) return
    val accountId = state.effectiveAccountId ?: return
    val account = state.accountsById[accountId] ?: return
    val amountCents = state.capture.amountCents
    val fiscalPeriod = state.capture.fiscalPeriod
    val merchant = state.capture.merchantName.trim().ifEmpty { null }
    val note = state.capture.note.trim().ifEmpty { null }

    if (state.capture.isCreditPaymentMode) {
      val targetId = state.capture.targetCreditAccountId ?: return
      val targetAccount = state.accountsById[targetId] ?: return
      val validation =
        com.example.domain.CreditAndReconciliationRules.validateTransaction(
          typeId = TransactionTypes.GASTO_UUID,
          account = account,
          targetAccount = targetAccount,
          transactionKind = com.example.data.local.TransactionKinds.CREDIT_PAYMENT,
          amountCents = amountCents,
        )
      if (!validation.isValid) {
        _snackbarMessages.tryEmit(validation.errorMessage ?: "Pago a crédito inválido")
        return
      }
      val fallbackCls =
        state.classificationsById.values.firstOrNull { TransactionTypes.isExpense(it.typeId) }
          ?: return
      val fallbackDet =
        state.allDetails.firstOrNull { it.classificationId == fallbackCls.id } ?: return
      val now = System.currentTimeMillis()
      val tx =
        FinanceTransactionEntity(
          id = UUID.randomUUID().toString(),
          createdAtMillis = now,
          operationEpochDay = state.capture.operationEpochDay,
          fiscalPeriodKey = fiscalPeriod.key,
          fiscalPeriodLabel = fiscalPeriod.label,
          typeId = TransactionTypes.GASTO_UUID,
          classificationId = fallbackCls.id,
          detailId = fallbackDet.id,
          accountId = account.id,
          targetAccountId = targetAccount.id,
          transactionKind = com.example.data.local.TransactionKinds.CREDIT_PAYMENT,
          merchantName = merchant ?: targetAccount.name,
          amountCents = amountCents,
          note = note,
          updatedAtMillis = now,
          syncStatus = SyncStatus.PENDING,
          syncedAtMillis = null,
        )
      viewModelScope.launch {
        repository.recordTransaction(tx, ensureMerchantName = null)
        val formatted = FiscalPeriodCalculator.formatMxn(amountCents)
        _snackbarMessages.tryEmit(
          "Abono registrado ($formatted • ${account.shortLabel} → ${targetAccount.shortLabel})"
        )
        captureForm.update {
          it.copy(
            amountInput = "",
            merchantName = "",
            note = "",
            showNoteField = false,
            isCreditPaymentMode = false,
          )
        }
        selectedPeriod.value = fiscalPeriod
      }
      return
    }

    val classId = state.effectiveClassificationId ?: return
    val detailId = state.effectiveDetailId ?: return
    val ajusteKind = state.activeAjusteKind

    if (ajusteKind == com.example.domain.AjusteDetailKind.CASH_RECONCILIATION ||
      ajusteKind == com.example.domain.AjusteDetailKind.DEBIT_RECONCILIATION
    ) {
      if (!com.example.domain.CreditAndReconciliationRules.isAccountAllowedForAjuste(ajusteKind, account)) {
        _snackbarMessages.tryEmit("Cuenta incompatible para este tipo de arqueo.")
        return
      }
      val recKind =
        if (ajusteKind == com.example.domain.AjusteDetailKind.CASH_RECONCILIATION)
          com.example.data.local.ReconciliationKinds.CASH
        else com.example.data.local.ReconciliationKinds.DEBIT
      viewModelScope.launch {
        val rec =
          repository.recordReconciliation(
            account = account,
            reconciliationKind = recKind,
            declaredBalanceCents = amountCents,
            operationEpochDay = state.capture.operationEpochDay,
          )
        val msg =
          when {
            rec.discrepancyCents == 0L ->
              "Arqueo cuadrado en ${account.shortLabel}: ${FiscalPeriodCalculator.formatMxn(amountCents)}"
            rec.discrepancyCents < 0L ->
              "Arqueo en ${account.shortLabel}: faltante de ${FiscalPeriodCalculator.formatMxn(rec.absDiscrepancyCents)}"
            else ->
              "Arqueo en ${account.shortLabel}: sobrante de ${FiscalPeriodCalculator.formatMxn(rec.absDiscrepancyCents)}"
          }
        _snackbarMessages.tryEmit(msg)
        captureForm.update {
          it.copy(
            amountInput = "",
            merchantName = "",
            note = "",
            showNoteField = false,
            selectedReconcilesGapId = null,
          )
        }
        selectedPeriod.value = fiscalPeriod
      }
      return
    }

    if (ajusteKind == com.example.domain.AjusteDetailKind.LOST_EXPENSE && account.effectiveIsCredit) {
      _snackbarMessages.tryEmit("Ajuste -> Perdido solo aplica en cuentas líquidas.")
      return
    }

    val paymentMode = if (account.effectiveIsCredit) state.capture.paymentMode else null
    val installmentsTotal =
      if (account.effectiveIsCredit && paymentMode != com.example.data.local.PaymentModes.NORMAL) {
        state.capture.installmentsTotal
      } else null
    val gracePeriods =
      if (account.effectiveIsCredit && paymentMode == com.example.data.local.PaymentModes.DEFERRED) {
        state.capture.gracePeriods
      } else null
    val totalPayableCents =
      if (account.effectiveIsCredit && paymentMode == com.example.data.local.PaymentModes.DEFERRED) {
        state.capture.totalPayableCents
      } else null

    val creditValidation =
      com.example.domain.CreditAndReconciliationRules.validateTransaction(
        typeId = state.capture.typeId,
        account = account,
        transactionKind = com.example.data.local.TransactionKinds.STANDARD,
        amountCents = amountCents,
        paymentMode = paymentMode,
        installmentsTotal = installmentsTotal,
        gracePeriods = gracePeriods,
        totalPayableCents = totalPayableCents,
      )
    if (!creditValidation.isValid) {
      _snackbarMessages.tryEmit(creditValidation.errorMessage ?: "Operación de crédito inválida")
      return
    }

    val (baseTx, isWithdrawal) =
      buildValidatedTransaction(
        state = state,
        operationEpochDay = state.capture.operationEpochDay,
        fiscalPeriod = fiscalPeriod,
        typeId = state.capture.typeId,
        classificationId = classId,
        detailId = detailId,
        accountId = accountId,
        amountCents = amountCents,
        merchantName = merchant,
        note = note,
      ) ?: return

    val tx =
      baseTx.copy(
        paymentMode = paymentMode,
        installmentsTotal = installmentsTotal,
        gracePeriods = gracePeriods,
        totalPayableCents = totalPayableCents,
      )

    val selectedGap =
      state.capture.selectedReconcilesGapId?.let { gapId ->
        state.compatibleOpenReconciliations.firstOrNull { it.id == gapId }
      }

    viewModelScope.launch {
      if (selectedGap != null) {
        repository.explainReconciliationWithTransaction(
          reconciliation = selectedGap,
          tx = tx,
          ensureMerchantName = merchant,
        )
        val formatted = FiscalPeriodCalculator.formatMxn(amountCents)
        _snackbarMessages.tryEmit(
          "Movimiento guardado ($formatted) y descontado del ajuste pendiente"
        )
      } else {
        repository.recordTransaction(tx, ensureMerchantName = merchant)
        val formatted = FiscalPeriodCalculator.formatMxn(amountCents)
        val warningSuffix =
          if (creditValidation.warnings.contains("CREDIT_LIMIT_EXCEEDED")) " • ⚠ Sobregiro de línea"
          else ""
        val message =
          if (isWithdrawal) {
            "Retiro registrado ($formatted • Débito → Efectivo • ${fiscalPeriod.label})"
          } else {
            val prefix = if (TransactionTypes.isExpense(tx.typeId)) "Gasto" else "Ingreso"
            "$prefix guardado ($formatted • ${fiscalPeriod.label})$warningSuffix"
          }
        _snackbarMessages.tryEmit(message)
      }
      if (!tx.isLineReserveOnly && paymentMode != com.example.data.local.PaymentModes.MSI && paymentMode != com.example.data.local.PaymentModes.DEFERRED) {
        checkAndNotifyBudgetAlerts(state, tx)
      }
      captureForm.update {
        it.copy(
          amountInput = "",
          merchantName = "",
          note = "",
          showNoteField = false,
          paymentMode = com.example.data.local.PaymentModes.NORMAL,
          totalPayableInput = "",
          selectedReconcilesGapId = null,
        )
      }
      selectedPeriod.value = fiscalPeriod
    }
  }

  // --- Scheduled Rules Actions ---
  fun confirmPendingRule(pending: PendingRuleDisplay, overrideAmountCents: Long? = null) {
    val state = uiState.value
    val amount = overrideAmountCents ?: pending.rule.amountCents
    if (amount <= 0L) return
    val merchant = (pending.rule.merchantName ?: pending.rule.title).trim().ifEmpty { null }
    val (tx, _) =
      buildValidatedTransaction(
        state = state,
        operationEpochDay = pending.targetEpochDay,
        fiscalPeriod = pending.targetFiscalPeriod,
        typeId = pending.rule.typeId,
        classificationId = pending.rule.classificationId,
        detailId = pending.rule.detailId,
        accountId = pending.rule.accountId,
        amountCents = amount,
        merchantName = merchant,
        note = "Confirmado de programado: ${pending.rule.title}",
      ) ?: return

    viewModelScope.launch {
      repository.confirmScheduledRule(
        rule = pending.rule,
        tx = tx,
        confirmedPeriodKey = pending.targetFiscalPeriod.key,
        ensureMerchantName = merchant,
      )
      checkAndNotifyBudgetAlerts(state, tx)
      _snackbarMessages.tryEmit(
        "Confirmado: ${pending.rule.title} (${FiscalPeriodCalculator.formatMxn(amount)})"
      )
      selectedPeriod.value = pending.targetFiscalPeriod
    }
  }

  fun confirmRuleImmediately(rule: ScheduledRuleEntity, overrideAmountCents: Long? = null) {
    val state = uiState.value
    val amount = overrideAmountCents ?: rule.amountCents
    if (amount <= 0L) return
    val today = FiscalPeriodCalculator.todayEpochDay()
    val pendingMatch = state.pendingScheduledRules.firstOrNull { it.rule.id == rule.id }
    val targetPeriod =
      if (pendingMatch != null) {
        pendingMatch.targetFiscalPeriod
      } else {
        val todayYmd = FiscalPeriodCalculator.epochDayToYmd(today)
        val daysInMonth = FiscalPeriodCalculator.daysInMonth(todayYmd.year, todayYmd.month)
        val targetDay = if (rule.isEndOfMonth) daysInMonth else rule.dayOfMonth.coerceIn(1, daysInMonth)
        val targetEpoch = FiscalPeriodCalculator.ymdToEpochDay(todayYmd.year, todayYmd.month, targetDay)
        FiscalPeriodCalculator.computeFiscalPeriod(targetEpoch)
      }
    val merchant = (rule.merchantName ?: rule.title).trim().ifEmpty { null }
    val (tx, _) =
      buildValidatedTransaction(
        state = state,
        operationEpochDay = today,
        fiscalPeriod = targetPeriod,
        typeId = rule.typeId,
        classificationId = rule.classificationId,
        detailId = rule.detailId,
        accountId = rule.accountId,
        amountCents = amount,
        merchantName = merchant,
        note = "Confirmado de programado: ${rule.title}",
      ) ?: return

    viewModelScope.launch {
      repository.confirmScheduledRule(
        rule = rule,
        tx = tx,
        confirmedPeriodKey = targetPeriod.key,
        ensureMerchantName = merchant,
      )
      checkAndNotifyBudgetAlerts(state, tx)
      _snackbarMessages.tryEmit(
        "Confirmado: ${rule.title} (${FiscalPeriodCalculator.formatMxn(amount)})"
      )
      selectedPeriod.value = targetPeriod
    }
  }

  fun snoozePendingRule24h(rule: ScheduledRuleEntity) {
    val tomorrow = FiscalPeriodCalculator.todayEpochDay() + 1L
    viewModelScope.launch {
      repository.snoozeScheduledRule(rule, tomorrow)
      _snackbarMessages.tryEmit("${rule.title} pospuesto 24h")
    }
  }

  fun saveScheduledRule(rule: ScheduledRuleEntity) {
    viewModelScope.launch {
      repository.saveScheduledRule(rule)
      _snackbarMessages.tryEmit("Regla guardada: ${rule.title}")
    }
  }

  fun toggleScheduledRuleActive(rule: ScheduledRuleEntity) {
    viewModelScope.launch { repository.saveScheduledRule(rule.copy(isActive = !rule.isActive)) }
  }

  fun deleteScheduledRule(rule: ScheduledRuleEntity) {
    viewModelScope.launch {
      repository.deleteScheduledRule(rule)
      _snackbarMessages.tryEmit("Regla eliminada")
    }
  }

  // --- Balances & Transactions Actions ---
  fun previousPeriod() {
    selectedPeriod.update { it.previous() }
  }

  fun nextPeriod() {
    selectedPeriod.update { it.next() }
  }

  fun nextPeriodWithData() {
    if (!uiState.value.canNavigateNextPeriod) return
    selectedPeriod.update { it.next() }
  }

  fun toggleAccountFilter(accountId: String) {
    selectedAccountFilterId.update { cur -> if (cur == accountId) null else accountId }
  }

  fun setSearchQuery(query: String) {
    searchQuery.value = query
  }

  fun toggleTransactionDateSort() {
    sortTransactionsAscending.update { !it }
  }

  fun setStatsShowIncome(showIncome: Boolean) {
    statsShowIncome.value = showIncome
  }

  fun downloadStatementPdfForSelectedPeriod(
    onFallbackCreateDocument: ((fileName: String, bytes: ByteArray) -> Unit)? = null,
    onSavedUri: ((android.net.Uri) -> Unit)? = null,
  ) {
    if (_isDownloadingStatement.value) return
    val state = uiState.value
    val period = state.selectedPeriod
    val isClosedPeriod = state.isSelectedPeriodReadOnly
    viewModelScope.launch {
      _isDownloadingStatement.value = true
      try {
        val cacheDir = File(getApplication<Application>().cacheDir, "statements")
        val cachedFile = File(cacheDir, "statement_${period.key}.pdf")
        if (isClosedPeriod && cachedFile.exists() && cachedFile.length() > 0L) {
          val cachedBytes = runCatching { cachedFile.readBytes() }.getOrNull()
          if (cachedBytes != null && cachedBytes.isNotEmpty()) {
            val cachedName = "MisFinanzas_EstadoCuenta_${period.key}.pdf"
            deliverStatementPdfBytes(
              fileName = cachedName,
              bytes = cachedBytes,
              pages = null,
              fromCache = true,
              onFallbackCreateDocument = onFallbackCreateDocument,
              onSavedUri = onSavedUri,
            )
            return@launch
          }
        }

        when (val result = syncManager.downloadFinancialStatementPdf(periodKey = period.key)) {
          is com.example.data.sync.BinaryDownloadResult.Success -> {
            if (isClosedPeriod) {
              runCatching {
                cacheDir.mkdirs()
                cachedFile.writeBytes(result.bytes)
              }
            }
            deliverStatementPdfBytes(
              fileName = result.fileName,
              bytes = result.bytes,
              pages = result.pages,
              fromCache = false,
              onFallbackCreateDocument = onFallbackCreateDocument,
              onSavedUri = onSavedUri,
            )
          }
          is com.example.data.sync.BinaryDownloadResult.Failure -> {
            _snackbarMessages.tryEmit(
              "Error al descargar estado de cuenta (${period.label}): ${result.message}"
            )
          }
        }
      } finally {
        _isDownloadingStatement.value = false
      }
    }
  }

  private fun deliverStatementPdfBytes(
    fileName: String,
    bytes: ByteArray,
    pages: Int?,
    fromCache: Boolean,
    onFallbackCreateDocument: ((fileName: String, bytes: ByteArray) -> Unit)?,
    onSavedUri: ((android.net.Uri) -> Unit)?,
  ) {
    val pagesSuffix = pages?.let { " ($it págs.)" } ?: ""
    val cacheSuffix = if (fromCache) " • desde caché local" else ""
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
      val savedUri = savePdfToDownloads(fileName, bytes)
      if (savedUri != null) {
        _snackbarMessages.tryEmit(
          "Estado de cuenta guardado en Descargas: $fileName$pagesSuffix$cacheSuffix"
        )
        onSavedUri?.invoke(savedUri)
      } else if (onFallbackCreateDocument != null) {
        onFallbackCreateDocument(fileName, bytes)
      } else {
        _snackbarMessages.tryEmit("No se pudo guardar el PDF en Descargas")
      }
    } else if (onFallbackCreateDocument != null) {
      onFallbackCreateDocument(fileName, bytes)
    } else {
      _snackbarMessages.tryEmit("No se pudo iniciar el guardado del PDF")
    }
  }

  @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.Q)
  private fun savePdfToDownloads(fileName: String, bytes: ByteArray): android.net.Uri? {
    val resolver = getApplication<Application>().contentResolver
    val values =
      android.content.ContentValues().apply {
        put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, fileName)
        put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
        put(
          android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
          android.os.Environment.DIRECTORY_DOWNLOADS,
        )
        put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
      }
    val uri =
      resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ?: return null
    return try {
      resolver.openOutputStream(uri)?.use { stream ->
        stream.write(bytes)
        stream.flush()
      } ?: return null
      val doneValues =
        android.content.ContentValues().apply {
          put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
        }
      resolver.update(uri, doneValues, null, null)
      uri
    } catch (_: Exception) {
      runCatching { resolver.delete(uri, null, null) }
      null
    }
  }

  fun updateExistingTransaction(
    oldTx: FinanceTransactionEntity,
    newTx: FinanceTransactionEntity,
  ) {
    val state = uiState.value
    if (!state.isTransactionEditable(oldTx)) {
      _snackbarMessages.tryEmit("No se permite modificar movimientos de periodos anteriores al actual")
      return
    }
    if (state.isWithdrawalTransaction(newTx)) {
      val resolved =
        com.example.domain.WithdrawalTransferRule.resolveWithdrawalAccounts(
          selectedAccountId = newTx.accountId,
          accounts = state.allAccounts,
        )
      if (resolved == null) {
        _snackbarMessages.tryEmit(
          "Cuenta inválida para Retiro: selecciona una cuenta de Débito o Efectivo"
        )
        return
      }
    }
    viewModelScope.launch {
      if (!newTx.merchantName.isNullOrBlank()) {
        repository.ensureMerchantExists(newTx.merchantName)
      }
      repository.updateTransaction(oldTx, newTx)
      _snackbarMessages.tryEmit("Movimiento actualizado")
    }
  }

  fun deleteExistingTransaction(tx: FinanceTransactionEntity) {
    if (!uiState.value.isTransactionEditable(tx)) {
      _snackbarMessages.tryEmit("No se permite eliminar movimientos de periodos anteriores al actual")
      return
    }
    viewModelScope.launch {
      repository.deleteTransaction(tx)
      _snackbarMessages.tryEmit("Movimiento eliminado y saldo ajustado")
    }
  }

  // --- Admin Catalog CRUD ---
  fun saveClassification(item: ClassificationEntity) {
    viewModelScope.launch {
      repository.saveClassification(item)
      _snackbarMessages.tryEmit("Clasificación guardada")
    }
  }

  fun deleteClassification(item: ClassificationEntity) {
    viewModelScope.launch {
      repository.deleteClassification(item)
      _snackbarMessages.tryEmit("Clasificación eliminada")
    }
  }

  fun saveDetail(item: DetailItemEntity) {
    viewModelScope.launch {
      repository.saveDetail(item)
      _snackbarMessages.tryEmit("Detalle guardado")
    }
  }

  fun deleteDetail(item: DetailItemEntity) {
    viewModelScope.launch {
      repository.deleteDetail(item)
      _snackbarMessages.tryEmit("Detalle eliminado")
    }
  }

  fun saveAccount(account: AccountEntity) {
    viewModelScope.launch {
      repository.saveAccount(account)
      _snackbarMessages.tryEmit("Cuenta guardada: ${account.shortLabel}")
    }
  }

  fun deleteAccount(account: AccountEntity) {
    viewModelScope.launch {
      repository.deleteAccount(account)
      _snackbarMessages.tryEmit("Cuenta eliminada")
    }
  }

  fun saveMerchant(merchant: MerchantEntity) {
    viewModelScope.launch {
      repository.saveMerchant(merchant)
      _snackbarMessages.tryEmit("Comercio guardado: ${merchant.name}")
    }
  }

  fun deleteMerchant(merchant: MerchantEntity) {
    viewModelScope.launch {
      repository.deleteMerchant(merchant)
      _snackbarMessages.tryEmit("Comercio eliminado")
    }
  }

  // --- Inline Quick-Create & Pin Favorites (v1.1 Ergonomics) ---
  fun quickCreateClassification(name: String) {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return
    val state = uiState.value
    val typeId = TransactionTypes.uuidForCode(TransactionTypes.codeFor(state.capture.typeId))
    val targetCode = TransactionTypes.codeFor(typeId)
    val existing =
      state.allClassifications.firstOrNull {
        TransactionTypes.codeFor(it.typeId) == targetCode && it.name.equals(trimmed, ignoreCase = true)
      }
    viewModelScope.launch {
      if (existing != null) {
        val reactivated = if (!existing.isActive) existing.copy(isActive = true) else existing
        if (reactivated != existing) repository.saveClassification(reactivated)
        selectClassification(reactivated.id)
        _snackbarMessages.tryEmit("Clasificación \"${reactivated.name}\" seleccionada")
        return@launch
      }
      val nextOrder = (state.allClassifications.maxOfOrNull { it.sortOrder } ?: 0) + 1
      val newClassId =
        repository.saveClassification(
          ClassificationEntity(
            id = "",
            typeId = typeId,
            name = trimmed,
            sortOrder = nextOrder,
            isActive = true,
            isPinned = true,
            isDefault = false,
          )
        )
      val newDetailId =
        repository.saveDetail(
          DetailItemEntity(
            id = "",
            classificationId = newClassId,
            name = "General",
            sortOrder = 1,
            isActive = true,
            isDefault = false,
          )
        )
      captureForm.update {
        it.copy(selectedClassificationId = newClassId, selectedDetailId = newDetailId)
      }
      _snackbarMessages.tryEmit("Clasificación \"$trimmed\" creada")
    }
  }

  fun quickCreateDetail(name: String) {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return
    val state = uiState.value
    val classId = state.effectiveClassificationId ?: return
    val existing =
      state.allDetails.firstOrNull {
        it.classificationId == classId && it.name.equals(trimmed, ignoreCase = true)
      }
    viewModelScope.launch {
      if (existing != null) {
        val reactivated = if (!existing.isActive) existing.copy(isActive = true) else existing
        if (reactivated != existing) repository.saveDetail(reactivated)
        selectDetail(reactivated.id)
        _snackbarMessages.tryEmit("Detalle \"${reactivated.name}\" seleccionado")
        return@launch
      }
      val nextOrder =
        (state.allDetails.filter { it.classificationId == classId }.maxOfOrNull { it.sortOrder } ?: 0) + 1
      val newDetailId =
        repository.saveDetail(
          DetailItemEntity(
            id = "",
            classificationId = classId,
            name = trimmed,
            sortOrder = nextOrder,
            isActive = true,
            isPinned = true,
            isDefault = false,
          )
        )
      captureForm.update { it.copy(selectedDetailId = newDetailId) }
      _snackbarMessages.tryEmit("Detalle \"$trimmed\" creado")
    }
  }

  fun togglePinClassification(classificationId: String) {
    val item = uiState.value.allClassifications.firstOrNull { it.id == classificationId } ?: return
    viewModelScope.launch {
      val updated = item.copy(isPinned = !item.isPinned)
      repository.saveClassification(updated)
      _snackbarMessages.tryEmit(
        if (updated.isPinned) "${updated.name} fijado en accesos rápidos"
        else "${updated.name} desfijado"
      )
    }
  }

  fun togglePinDetail(detailId: String) {
    val item = uiState.value.allDetails.firstOrNull { it.id == detailId } ?: return
    viewModelScope.launch {
      val updated = item.copy(isPinned = !item.isPinned)
      repository.saveDetail(updated)
      _snackbarMessages.tryEmit(
        if (updated.isPinned) "${updated.name} fijado en accesos rápidos"
        else "${updated.name} desfijado"
      )
    }
  }

  fun togglePinAccount(accountId: String) {
    val item = uiState.value.allAccounts.firstOrNull { it.id == accountId } ?: return
    viewModelScope.launch {
      val updated = item.copy(isPinned = !item.isPinned)
      repository.saveAccount(updated)
      _snackbarMessages.tryEmit(
        if (updated.isPinned) "${updated.shortLabel} fijada en accesos rápidos"
        else "${updated.shortLabel} desfijada"
      )
    }
  }

  fun togglePinMerchant(merchantId: String) {
    val item = uiState.value.allMerchants.firstOrNull { it.id == merchantId } ?: return
    viewModelScope.launch {
      val updated = item.copy(isPinned = !item.isPinned)
      repository.saveMerchant(updated)
      _snackbarMessages.tryEmit(
        if (updated.isPinned) "${updated.name} fijado en favoritos"
        else "${updated.name} desfijado"
      )
    }
  }

  // --- Sync & API Settings ---
  fun saveSyncConfig(
    endpointUrl: String,
    authToken: String,
    autoSyncOnWifi: Boolean,
    deviceLabel: String,
  ) {
    viewModelScope.launch {
      val current = uiState.value.syncSettings
      val cleanedToken = authToken.trim()
      val isReenrolling = cleanedToken.isNotEmpty() && (!current.isDeviceEnrolled || current.isDeviceRevoked)
      val updated =
        current.copy(
          apiEndpointUrl = SyncSettingsEntity.DEFAULT_API_BASE_URL,
          apiAuthToken = cleanedToken,
          enrollmentToken = cleanedToken,
          isDeviceEnrolled = if (isReenrolling) false else current.isDeviceEnrolled,
          isDeviceRevoked = if (isReenrolling) false else current.isDeviceRevoked,
          autoSyncOnWifi = autoSyncOnWifi,
          deviceLabel = deviceLabel.trim().ifEmpty { "Android" },
        )
      repository.saveSyncSettings(updated)
      _snackbarMessages.tryEmit(
        if (isReenrolling) "Código de vinculación guardado. Sincronizando dispositivo..."
        else "Configuración del dispositivo guardada"
      )
      if (isReenrolling) {
        triggerManualWifiSync()
      }
    }
  }

  fun toggleAutoWifiSync(enabled: Boolean) {
    viewModelScope.launch {
      val current = uiState.value.syncSettings
      repository.saveSyncSettings(current.copy(autoSyncOnWifi = enabled))
      _snackbarMessages.tryEmit(
        if (enabled) "Sincronización automática por Wi-Fi activada"
        else "Sincronización automática por Wi-Fi desactivada"
      )
      if (enabled && connectivityMonitor.connectivityState.value.isWifiConnected) {
        triggerManualWifiSync()
      }
    }
  }

  fun triggerManualWifiSync() {
    connectivityMonitor.refreshNow()
    debouncedPushJob?.cancel()
    debouncedPushJob = null
    viewModelScope.launch {
      val wifiConnected = connectivityMonitor.connectivityState.value.isWifiConnected
      val status =
        syncManager.syncPendingIfReady(
          isWifiConnected = wifiConnected,
          pullAfterPush = true,
        )
      _snackbarMessages.tryEmit(status.message)
    }
  }

  fun triggerFullHistorySync() {
    connectivityMonitor.refreshNow()
    viewModelScope.launch {
      val wifiConnected = connectivityMonitor.connectivityState.value.isWifiConnected
      val status =
        syncManager.pullRemoteChanges(
          isWifiConnected = wifiConnected,
          forceAttemptWhenNotWifi = true,
          sinceMillisOverride = 0L,
        )
      _snackbarMessages.tryEmit(status.message)
    }
  }

  fun loadSyncBatchPreviewJson(onLoaded: (String) -> Unit) {
    viewModelScope.launch {
      val payload = syncManager.previewPendingBatchPayload(prettyPrint = true)
      onLoaded(payload.jsonString)
    }
  }

  // --- Manual Exports (JSON Admin Config, JSON Captured Data, Full JSON, CSV) & Reset ---
  fun generateAdminConfigJson(): String {
    val state = uiState.value
    return repository.buildAdminConfigJson(
      types = state.allTypes,
      classifications = state.allClassifications,
      details = state.allDetails,
      accounts = state.allAccounts,
      merchants = state.allMerchants,
      scheduledRules = state.allScheduledRules,
    )
  }

  fun generateCapturedDataJson(): String {
    val state = uiState.value
    return repository.buildCapturedDataJson(
      transactions = state.allTransactions,
      classificationsById = state.classificationsById,
      detailsById = state.detailsById,
      accountsById = state.accountsById,
    )
  }

  fun generateCsvContent(): String {
    val state = uiState.value
    return repository.buildCsvBackup(
      transactions = state.allTransactions,
      classificationsById = state.classificationsById,
      detailsById = state.detailsById,
      accountsById = state.accountsById,
    )
  }

  fun generateJsonContent(): String {
    val state = uiState.value
    return repository.buildJsonBackup(
      transactions = state.allTransactions,
      accounts = state.allAccounts,
      classifications = state.allClassifications,
      details = state.allDetails,
      merchants = state.allMerchants,
      scheduledRules = state.allScheduledRules,
    )
  }

  fun resetAllData() {
    viewModelScope.launch {
      repository.resetDatabaseToSeed()
      captureForm.value = CaptureFormState()
      selectedAccountFilterId.value = null
      searchQuery.value = ""
      _snackbarMessages.tryEmit("Catálogos restablecidos y movimientos limpiados")
    }
  }

  // --- Budgets ---
  fun saveBudgetCategoryConfig(
    classificationId: String,
    baseAmountCents: Long,
    warningThresholdPercent: Int,
    rolloverEnabled: Boolean,
    rolloverCapCents: Long?,
    subLimitsByDetailId: Map<String, Long>,
  ) {
    if (baseAmountCents <= 0L) {
      _snackbarMessages.tryEmit("El límite base debe ser mayor a $0.00")
      return
    }
    val validation =
      com.example.domain.BudgetEngine.validateSubLimits(baseAmountCents, subLimitsByDetailId.values)
    if (!validation.isValid) {
      _snackbarMessages.tryEmit("La suma de sub-límites excede el límite base")
      return
    }
    val state = uiState.value
    val periodKey = state.selectedPeriod.key
    val summary = state.selectedPeriodBudgetSummary
    viewModelScope.launch {
      repository.saveBudgetCategoryConfig(
        fiscalPeriodKey = periodKey,
        baselineSummary = summary,
        classificationId = classificationId,
        baseAmountCents = baseAmountCents,
        warningThresholdPercent = warningThresholdPercent,
        rolloverEnabled = rolloverEnabled,
        rolloverCapCents = rolloverCapCents,
        subLimitsByDetailId = subLimitsByDetailId,
      )
      _snackbarMessages.tryEmit("Presupuesto actualizado para ${state.selectedPeriod.label}")
    }
  }

  fun deleteBudgetCategory(classificationId: String) {
    val state = uiState.value
    val periodKey = state.selectedPeriod.key
    val summary = state.selectedPeriodBudgetSummary
    viewModelScope.launch {
      repository.deleteBudgetCategory(
        fiscalPeriodKey = periodKey,
        baselineSummary = summary,
        classificationId = classificationId,
      )
      _snackbarMessages.tryEmit("Categoría eliminada del presupuesto")
    }
  }

  fun saveBudgetHeader(
    expectedIncomeCents: Long?,
    savingsGoalCents: Long?,
    globalExpenseLimitCents: Long?,
    notes: String?,
  ) {
    val state = uiState.value
    val periodKey = state.selectedPeriod.key
    val summary = state.selectedPeriodBudgetSummary
    viewModelScope.launch {
      repository.saveBudgetHeader(
        fiscalPeriodKey = periodKey,
        baselineSummary = summary,
        expectedIncomeCents = expectedIncomeCents?.takeIf { it > 0L },
        savingsGoalCents = savingsGoalCents?.takeIf { it > 0L },
        globalExpenseLimitCents = globalExpenseLimitCents?.takeIf { it > 0L },
        notes = notes,
      )
      _snackbarMessages.tryEmit("Metas del periodo ${state.selectedPeriod.label} guardadas")
    }
  }

  fun clonePreviousPeriodBudget() {
    val state = uiState.value
    val targetPeriod = state.selectedPeriod
    val sourcePeriod = targetPeriod.previous()
    val sourceSummary =
      com.example.domain.BudgetEngine.evaluatePeriod(
        period = sourcePeriod,
        budgets = state.allBudgets,
        budgetItems = state.allBudgetItems,
        transactions = state.allTransactions,
        classifications = state.allClassifications,
        details = state.allDetails,
        scheduledRules = state.allScheduledRules,
      )
    if (sourceSummary.categories.isEmpty()) {
      _snackbarMessages.tryEmit("No hay rubros en ${sourcePeriod.label} para clonar")
      return
    }
    viewModelScope.launch {
      val count = repository.cloneBudgetFromSummary(targetPeriod.key, sourceSummary)
      _snackbarMessages.tryEmit("Clonados $count rubros desde ${sourcePeriod.label}")
    }
  }

  fun applyBudgetSuggestions() {
    val state = uiState.value
    val suggestions = state.selectedPeriodBudgetSuggestions
    if (suggestions.categories.isEmpty()) {
      _snackbarMessages.tryEmit("Sin gastos históricos en los últimos 3 periodos cerrados")
      return
    }
    viewModelScope.launch {
      val count =
        repository.applyBudgetSuggestions(
          targetPeriodKey = state.selectedPeriod.key,
          baselineSummary = state.selectedPeriodBudgetSummary,
          suggestions = suggestions.categories,
        )
      _snackbarMessages.tryEmit("Aplicadas $count sugerencias basadas en los últimos 3 periodos")
    }
  }

  private val _bankStatementsState = MutableStateFlow(BankStatementsUiState())
  val bankStatementsState: StateFlow<BankStatementsUiState> = _bankStatementsState.asStateFlow()

  fun loadBankStatementsData(fiscalPeriodKey: String? = null) {
    viewModelScope.launch {
      val cachedParsers = _bankStatementsState.value.parsers
      _bankStatementsState.update {
        it.copy(
          isLoadingParsers = cachedParsers.isEmpty(),
          isLoadingHistory = true,
          lastErrorMessage = null,
        )
      }
      val parsersResult =
        if (cachedParsers.isNotEmpty()) Result.success(cachedParsers)
        else syncManager.fetchBankStatementParsers()
      val recordsResult = syncManager.fetchBankStatements(fiscalPeriodKey)
      _bankStatementsState.update { prev ->
        val err =
          parsersResult.exceptionOrNull()?.message
            ?: recordsResult.exceptionOrNull()?.message
        prev.copy(
          isLoadingParsers = false,
          isLoadingHistory = false,
          parsers = parsersResult.getOrElse { prev.parsers },
          records = recordsResult.getOrElse { prev.records },
          lastErrorMessage = err,
        )
      }
    }
  }

  fun uploadBankStatementPdf(
    fileName: String,
    fileBytes: ByteArray,
    fiscalPeriodKey: String,
    parserId: String?,
    password: String?,
    strictReconciliation: Boolean,
    onCompleted: () -> Unit = {},
  ) {
    viewModelScope.launch {
      _bankStatementsState.update {
        it.copy(
          isUploading = true,
          lastSuccessMessage = null,
          lastSuccessDetails = null,
          lastErrorMessage = null,
        )
      }
      val uploadResult =
        syncManager.uploadBankStatementPdf(
          fileName = fileName,
          fileBytes = fileBytes,
          fiscalPeriodKey = fiscalPeriodKey,
          parserId = parserId,
          password = password,
          strictReconciliation = strictReconciliation,
        )
      uploadResult.fold(
        onSuccess = { outcome ->
          _bankStatementsState.update {
            it.copy(
              isUploading = false,
              lastSuccessMessage = outcome.message,
              lastSuccessDetails = outcome.rawSummary.takeIf { s -> s.isNotBlank() },
              lastErrorMessage = null,
            )
          }
          _snackbarMessages.tryEmit(outcome.message)
          onCompleted()
          // Refresh history after successful upload
          val refreshed = syncManager.fetchBankStatements(fiscalPeriodKey)
          refreshed.onSuccess { list ->
            _bankStatementsState.update { it.copy(records = list) }
          }
        },
        onFailure = { error ->
          val msg = error.message ?: "Error al procesar el PDF"
          _bankStatementsState.update {
            it.copy(
              isUploading = false,
              lastErrorMessage = msg,
            )
          }
          _snackbarMessages.tryEmit(msg)
        },
      )
    }
  }

  fun clearBankStatementBanner() {
    _bankStatementsState.update {
      it.copy(lastSuccessMessage = null, lastSuccessDetails = null, lastErrorMessage = null)
    }
  }

  private val _deviceRegistrationState = MutableStateFlow(DeviceRegistrationUiState())
  val deviceRegistrationState: StateFlow<DeviceRegistrationUiState> =
    _deviceRegistrationState.asStateFlow()

  fun registerDevice(
    deviceLabel: String,
    recoveryAlias: String,
    enrollmentToken: String,
  ) {
    viewModelScope.launch {
      _deviceRegistrationState.update {
        it.copy(
          isRegistering = true,
          lastStatusMessage = null,
          lastErrorMessage = null,
        )
      }
      val result =
        syncManager.registerDevice(
          deviceLabel = deviceLabel,
          recoveryAlias = recoveryAlias,
          enrollmentToken = enrollmentToken,
          hardware = DeviceHardwareInfo.fromBuild(),
        )
      result.fold(
        onSuccess = { reg ->
          val cleanAlias = recoveryAlias.trim()
          val code = reg.recoveryCode?.trim()?.takeIf { it.isNotEmpty() }
          val statusMsg =
            if (code != null) {
              "Dispositivo registrado (${reg.status}). Guarda tu código de recuperación."
            } else {
              "Dispositivo ya vinculado (${reg.status}); metadatos actualizados."
            }
          _deviceRegistrationState.update {
            it.copy(
              isRegistering = false,
              oneTimeRecoveryCode = code,
              oneTimeRecoveryAlias = if (code != null) cleanAlias else null,
              lastStatusMessage = statusMsg,
              lastErrorMessage = null,
              lastRecoverySummary = null,
            )
          }
          _snackbarMessages.tryEmit(statusMsg)
        },
        onFailure = { error ->
          val msg = error.message ?: "No se pudo registrar el dispositivo."
          _deviceRegistrationState.update {
            it.copy(
              isRegistering = false,
              lastErrorMessage = msg,
            )
          }
          _snackbarMessages.tryEmit(msg)
        },
      )
    }
  }

  fun refreshDeviceStatus() {
    viewModelScope.launch {
      _deviceRegistrationState.update {
        it.copy(
          isCheckingStatus = true,
          lastErrorMessage = null,
        )
      }
      val result = syncManager.refreshDeviceStatus()
      result.fold(
        onSuccess = { profile ->
          val recoveryLabel =
            if (profile.hasRecoveryConfigured) "con recuperación configurada"
            else "sin recuperación configurada"
          val statusText =
            when (profile.status) {
              DeviceStatus.ACTIVE -> "Estado verificado: Activo ($recoveryLabel)"
              DeviceStatus.PENDING_APPROVAL -> "Estado verificado: Pendiente de aprobación ($recoveryLabel)"
              DeviceStatus.REVOKED -> "Estado verificado: REVOCADO"
              else -> "Estado verificado: ${profile.status}"
            }
          _deviceRegistrationState.update {
            it.copy(
              isCheckingStatus = false,
              lastStatusMessage = statusText,
              lastErrorMessage = null,
            )
          }
          _snackbarMessages.tryEmit(statusText)
        },
        onFailure = { error ->
          val msg = error.message ?: "No se pudo verificar el estado del dispositivo."
          _deviceRegistrationState.update {
            it.copy(
              isCheckingStatus = false,
              lastErrorMessage = msg,
            )
          }
          _snackbarMessages.tryEmit(msg)
        },
      )
    }
  }

  fun recoverDevice(
    recoveryAlias: String,
    recoveryCode: String,
    deviceLabel: String,
    revokePreviousDevices: Boolean,
  ) {
    viewModelScope.launch {
      _deviceRegistrationState.update {
        it.copy(
          isRecovering = true,
          lastStatusMessage = null,
          lastErrorMessage = null,
          lastRecoverySummary = null,
        )
      }
      val result =
        syncManager.recoverDevice(
          recoveryAlias = recoveryAlias,
          recoveryCode = recoveryCode,
          deviceLabel = deviceLabel,
          revokePreviousDevices = revokePreviousDevices,
          hardware = DeviceHardwareInfo.fromBuild(),
        )
      result.fold(
        onSuccess = { outcome ->
          val counts = outcome.recovery.migratedCounts
          val txCount = counts["transactions"] ?: 0
          val budgetCount = counts["budgets"] ?: 0
          val bankCount = counts["bankStatementUploads"] ?: 0
          val migratedPart =
            buildList {
                add("$txCount movs")
                if (budgetCount > 0) add("$budgetCount presupuestos")
                if (bankCount > 0) add("$bankCount estados PDF")
                if (outcome.recovery.revokedPreviousDeviceIds.isNotEmpty()) {
                  add("${outcome.recovery.revokedPreviousDeviceIds.size} disp. revocados")
                }
              }
              .joinToString(" • ")
          val summary = "Migrados en servidor: $migratedPart • ${outcome.pullStatus.message}"
          _deviceRegistrationState.update {
            it.copy(
              isRecovering = false,
              lastStatusMessage = "Cuenta recuperada en este dispositivo (${outcome.recovery.status})",
              lastErrorMessage = null,
              lastRecoverySummary = summary,
            )
          }
          _snackbarMessages.tryEmit("Dispositivo recuperado • ${outcome.pullStatus.message}")
        },
        onFailure = { error ->
          val msg = error.message ?: "No se pudo recuperar la cuenta en este dispositivo."
          _deviceRegistrationState.update {
            it.copy(
              isRecovering = false,
              lastErrorMessage = msg,
            )
          }
          _snackbarMessages.tryEmit(msg)
        },
      )
    }
  }

  fun dismissRecoveryCodeDialog() {
    _deviceRegistrationState.update {
      it.copy(oneTimeRecoveryCode = null, oneTimeRecoveryAlias = null)
    }
  }

  fun notifyMessage(msg: String) {
    _snackbarMessages.tryEmit(msg)
  }
}

private data class CatalogExtrasSnapshot(
  val merchants: List<MerchantEntity>,
  val rules: List<ScheduledRuleEntity>,
  val budgets: List<BudgetEntity>,
  val budgetItems: List<BudgetItemEntity>,
  val creditPlans: List<com.example.data.local.CreditInstallmentPlanEntity>,
  val reconciliations: List<com.example.data.local.AccountReconciliationEntity>,
)

private data class CatalogSnapshot(
  val types: List<TransactionTypeEntity>,
  val classifications: List<ClassificationEntity>,
  val details: List<DetailItemEntity>,
  val accounts: List<AccountEntity>,
  val merchants: List<MerchantEntity>,
  val rules: List<ScheduledRuleEntity>,
  val budgets: List<BudgetEntity>,
  val budgetItems: List<BudgetItemEntity>,
  val creditPlans: List<com.example.data.local.CreditInstallmentPlanEntity>,
  val reconciliations: List<com.example.data.local.AccountReconciliationEntity>,
)

private data class FilterControlsSnapshot(
  val accountFilterId: String?,
  val searchQuery: String,
  val sortTransactionsAscending: Boolean,
  val statsShowIncome: Boolean,
)

private data class UiControlSnapshot(
  val tab: MainTab,
  val adminSub: AdminSubSection,
  val capture: CaptureFormState,
  val period: FiscalPeriod,
  val accountFilterId: String?,
  val searchQuery: String,
  val sortTransactionsAscending: Boolean,
  val statsShowIncome: Boolean,
)

private data class SyncSnapshot(
  val wifiState: WifiConnectivityState,
  val settings: SyncSettingsEntity,
  val pendingQueue: List<SyncQueueItemEntity>,
  val queueHistory: List<SyncQueueItemEntity>,
  val runtimeStatus: SyncRuntimeStatus,
  val dailyTelemetry: SyncDailyTelemetry,
)

private data class AutoSyncTriggerState(
  val isWifiConnected: Boolean,
  val autoSyncOnWifi: Boolean,
  val apiEndpointUrl: String,
  val isDeviceRevoked: Boolean,
  val isDeviceEnrolled: Boolean,
  val pendingCount: Int,
  val maxQueueId: Long,
  val resumeTick: Int = 0,
)
