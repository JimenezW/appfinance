package com.example.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

object TransactionTypes {
  const val GASTO = "GASTO"
  const val INGRESO = "INGRESO"

  // Official backend UUIDv5 identifiers from backFinanceApp (/api/v1/catalogs/admin-config)
  const val GASTO_UUID = "6d404c5b-6d59-5589-a36a-d39fc85137aa"
  const val INGRESO_UUID = "e1135a90-1a21-5d64-84ce-700efa2c8d19"

  fun isIncome(typeIdOrCode: String): Boolean =
    typeIdOrCode == INGRESO_UUID || typeIdOrCode.equals(INGRESO, ignoreCase = true)

  fun isExpense(typeIdOrCode: String): Boolean =
    typeIdOrCode == GASTO_UUID || typeIdOrCode.equals(GASTO, ignoreCase = true)

  fun codeFor(typeIdOrCode: String): String =
    if (isIncome(typeIdOrCode)) INGRESO else GASTO

  fun uuidForCode(code: String): String =
    if (code.equals(INGRESO, ignoreCase = true)) INGRESO_UUID else GASTO_UUID
}

@Entity(
  tableName = "transaction_types",
  indices = [Index(value = ["code"], unique = true)],
)
data class TransactionTypeEntity(
  @PrimaryKey val id: String,
  val code: String, // "GASTO" | "INGRESO"
  val name: String, // "Gasto" | "Ingreso"
  val sortOrder: Int,
  val isDefault: Boolean = true,
)

@Entity(
  tableName = "classifications",
  foreignKeys =
    [
      ForeignKey(
        entity = TransactionTypeEntity::class,
        parentColumns = ["id"],
        childColumns = ["typeId"],
        onDelete = ForeignKey.RESTRICT,
      )
    ],
  indices = [Index("typeId"), Index("deletedAtMillis")],
)
data class ClassificationEntity(
  @PrimaryKey val id: String = UUID.randomUUID().toString(),
  val typeId: String,
  val name: String,
  val sortOrder: Int,
  val isActive: Boolean = true,
  val monthlyBudgetCents: Long? = null,
  val isPinned: Boolean = false,
  val isDefault: Boolean = false,
  val deletedAtMillis: Long? = null,
)

@Entity(
  tableName = "detail_items",
  foreignKeys =
    [
      ForeignKey(
        entity = ClassificationEntity::class,
        parentColumns = ["id"],
        childColumns = ["classificationId"],
        onDelete = ForeignKey.CASCADE,
      )
    ],
  indices = [Index("classificationId"), Index("deletedAtMillis")],
)
data class DetailItemEntity(
  @PrimaryKey val id: String = UUID.randomUUID().toString(),
  val classificationId: String,
  val name: String,
  val sortOrder: Int,
  val isActive: Boolean = true,
  val isPinned: Boolean = false,
  val isDefault: Boolean = false,
  val deletedAtMillis: Long? = null,
)

object AccountKinds {
  const val DEBIT = "DEBIT"
  const val CASH = "CASH"
  const val VALES = "VALES"
  const val CREDIT = "CREDIT"
  const val FINTECH = "FINTECH"
}

object CreditSubtypes {
  const val REVOLVING_CARD = "REVOLVING_CARD"
  const val LOAN = "LOAN"
  const val OTHER = "OTHER"
}

object TransactionKinds {
  const val STANDARD = "STANDARD"
  const val CREDIT_PAYMENT = "CREDIT_PAYMENT"
  const val INTERNAL_WITHDRAWAL = "INTERNAL_WITHDRAWAL"
  const val BALANCE_ADJUSTMENT = "BALANCE_ADJUSTMENT"
}

object PaymentModes {
  const val NORMAL = "NORMAL"
  const val MSI = "MSI"
  const val DEFERRED = "DEFERRED"
}

object ScheduledRuleKinds {
  const val RECURRING = "RECURRING"
  const val INSTALLMENT = "INSTALLMENT"
}

object CreditPlanStatuses {
  const val ACTIVE = "ACTIVE"
  const val COMPLETED = "COMPLETED"
  const val CANCELLED = "CANCELLED"
}

object ReconciliationKinds {
  const val CASH = "CASH"
  const val DEBIT = "DEBIT"
}

object ReconciliationStatuses {
  const val UNEXPLAINED = "UNEXPLAINED"
  const val PARTIALLY_EXPLAINED = "PARTIALLY_EXPLAINED"
  const val RESOLVED = "RESOLVED"
  const val EXACT_MATCH = "EXACT_MATCH"
}

@Entity(
  tableName = "accounts",
  indices = [Index("deletedAtMillis")],
)
data class AccountEntity(
  @PrimaryKey val id: String = UUID.randomUUID().toString(),
  val name: String,
  val shortLabel: String,
  val balanceCents: Long = 0L,
  val currency: String = "MXN",
  val accountKind: String = AccountKinds.DEBIT, // DEBIT, CASH, VALES, CREDIT, FINTECH
  val sortOrder: Int = 0,
  val isActive: Boolean = true,
  val isPinned: Boolean = false,
  val isDefault: Boolean = false,
  val deletedAtMillis: Long? = null,
  val isCredit: Boolean = false,
  val creditSubtype: String? = null, // REVOLVING_CARD, LOAN, OTHER
  val creditLimitCents: Long? = null,
  val cutoffDay: Int? = null,
  val paymentDueDay: Int? = null,
) {
  val effectiveIsCredit: Boolean
    get() = isCredit || accountKind.equals(AccountKinds.CREDIT, ignoreCase = true)
}

@Entity(
  tableName = "merchants",
  indices = [Index("deletedAtMillis")],
)
data class MerchantEntity(
  @PrimaryKey val id: String = UUID.randomUUID().toString(),
  val name: String,
  val sortOrder: Int = 0,
  val isActive: Boolean = true,
  val isPinned: Boolean = false,
  val isDefault: Boolean = false,
  val deletedAtMillis: Long? = null,
)

@Entity(
  tableName = "scheduled_rules",
  indices = [Index("deletedAtMillis"), Index("installmentPlanId")],
)
data class ScheduledRuleEntity(
  @PrimaryKey val id: String = UUID.randomUUID().toString(),
  val title: String,
  val typeId: String,
  val classificationId: String,
  val detailId: String,
  val accountId: String,
  val merchantName: String? = null,
  val amountCents: Long,
  val dayOfMonth: Int, // 1..28, or 31 when isEndOfMonth = true
  val isEndOfMonth: Boolean = false,
  val isActive: Boolean = true,
  val lastConfirmedPeriodKey: String? = null,
  val snoozedUntilEpochDay: Long? = null,
  val isDefault: Boolean = false,
  val deletedAtMillis: Long? = null,
  val ruleKind: String = ScheduledRuleKinds.RECURRING, // RECURRING | INSTALLMENT
  val installmentPlanId: String? = null,
  val totalInstallments: Int? = null,
  val executedInstallments: Int = 0,
  val startFiscalPeriodKey: String? = null,
  val autoExecute: Boolean = false,
)

object SyncStatus {
  const val PENDING = "PENDING"
  const val SYNCED = "SYNCED"
  const val FAILED = "FAILED"
}

/** Mirrors backend `status` enum for the /api/v1/devices endpoints plus a local-only UNREGISTERED state. */
object DeviceStatus {
  const val UNREGISTERED = "UNREGISTERED"
  const val ACTIVE = "ACTIVE"
  const val PENDING_APPROVAL = "PENDING_APPROVAL"
  const val REVOKED = "REVOKED"

  fun normalize(raw: String?): String =
    when (raw?.trim()?.uppercase()) {
      ACTIVE -> ACTIVE
      PENDING_APPROVAL -> PENDING_APPROVAL
      REVOKED -> REVOKED
      else -> UNREGISTERED
    }
}

object SyncEntityTypes {
  const val TRANSACTION = "TRANSACTION"
  const val CLASSIFICATION = "CLASSIFICATION"
  const val DETAIL = "DETAIL"
  const val ACCOUNT = "ACCOUNT"
  const val MERCHANT = "MERCHANT"
  const val SCHEDULED_RULE = "SCHEDULED_RULE"
  const val BUDGET = "BUDGET"
  const val BUDGET_ITEM = "BUDGET_ITEM"
  const val RECONCILIATION = "RECONCILIATION"
  const val CREDIT_PLAN = "CREDIT_PLAN"
}

object SyncOperations {
  const val UPSERT = "UPSERT"
  const val DELETE = "DELETE"
}

@Entity(
  tableName = "budgets",
  indices = [Index(value = ["fiscalPeriodKey"], unique = true), Index("deletedAtMillis")],
)
data class BudgetEntity(
  @PrimaryKey val id: String,
  val fiscalPeriodKey: String,
  val expectedIncomeCents: Long? = null,
  val savingsGoalCents: Long? = null,
  val globalExpenseLimitCents: Long? = null,
  val notes: String? = null,
  val isDefault: Boolean = false,
  val createdAtMillis: Long = System.currentTimeMillis(),
  val updatedAtMillis: Long = createdAtMillis,
  val deletedAtMillis: Long? = null,
)

@Entity(
  tableName = "budget_items",
  foreignKeys =
    [
      ForeignKey(
        entity = BudgetEntity::class,
        parentColumns = ["id"],
        childColumns = ["budgetId"],
        onDelete = ForeignKey.CASCADE,
      )
    ],
  indices =
    [
      Index("budgetId"),
      Index("fiscalPeriodKey"),
      Index("classificationId"),
      Index("deletedAtMillis"),
    ],
)
data class BudgetItemEntity(
  @PrimaryKey val id: String,
  val budgetId: String,
  val fiscalPeriodKey: String,
  val classificationId: String,
  val detailId: String? = null,
  val amountCents: Long,
  val warningThresholdPercent: Int = 80,
  val rolloverEnabled: Boolean = false,
  val rolloverCapCents: Long? = null,
  val isDefault: Boolean = false,
  val createdAtMillis: Long = System.currentTimeMillis(),
  val updatedAtMillis: Long = createdAtMillis,
  val deletedAtMillis: Long? = null,
)

@Entity(
  tableName = "finance_transactions",
  indices =
    [
      Index("fiscalPeriodKey"),
      Index("operationEpochDay"),
      Index("accountId"),
      Index("installmentPlanId"),
      Index("reconciliationId"),
      Index("deletedAtMillis"),
    ],
)
data class FinanceTransactionEntity(
  @PrimaryKey val id: String = UUID.randomUUID().toString(),
  val createdAtMillis: Long,
  val operationEpochDay: Long,
  val fiscalPeriodKey: String,
  val fiscalPeriodLabel: String,
  val typeId: String,
  val classificationId: String,
  val detailId: String,
  val accountId: String,
  val merchantName: String? = null,
  val amountCents: Long,
  val note: String? = null,
  val updatedAtMillis: Long = createdAtMillis,
  val syncStatus: String = SyncStatus.PENDING,
  val syncedAtMillis: Long? = null,
  val isDefault: Boolean = false,
  val deletedAtMillis: Long? = null,
  val transactionKind: String = TransactionKinds.STANDARD, // STANDARD | CREDIT_PAYMENT | INTERNAL_WITHDRAWAL | BALANCE_ADJUSTMENT
  val targetAccountId: String? = null,
  val paymentMode: String? = null, // NORMAL | MSI | DEFERRED
  val installmentsTotal: Int? = null,
  val gracePeriods: Int? = null,
  val totalPayableCents: Long? = null,
  val installmentPlanId: String? = null,
  val installmentNumber: Int? = null,
  val isLineReserveOnly: Boolean = false,
  val principalPortionCents: Long? = null,
  val interestPortionCents: Long? = null,
  val reconciliationId: String? = null,
  val reconcilesGapId: String? = null,
)

@Entity(
  tableName = "credit_installment_plans",
  indices =
    [
      Index("accountId"),
      Index("originTransactionId"),
      Index("status"),
      Index("deletedAtMillis"),
    ],
)
data class CreditInstallmentPlanEntity(
  @PrimaryKey val id: String = UUID.randomUUID().toString(),
  val accountId: String,
  val originTransactionId: String,
  val paymentMode: String, // MSI | DEFERRED
  val principalCents: Long,
  val totalPayableCents: Long,
  val installmentsTotal: Int,
  val gracePeriods: Int = 0,
  val executedInstallments: Int = 0,
  val nextExecutionPeriodKey: String? = null,
  val status: String = CreditPlanStatuses.ACTIVE, // ACTIVE | COMPLETED | CANCELLED
  val createdAtMillis: Long = System.currentTimeMillis(),
  val updatedAtMillis: Long = createdAtMillis,
  val deletedAtMillis: Long? = null,
)

@Entity(
  tableName = "account_reconciliations",
  indices =
    [
      Index("accountId"),
      Index("fiscalPeriodKey"),
      Index("status"),
      Index("operationEpochDay"),
      Index("deletedAtMillis"),
    ],
)
data class AccountReconciliationEntity(
  @PrimaryKey val id: String = UUID.randomUUID().toString(),
  val accountId: String,
  val reconciliationKind: String, // CASH | DEBIT
  val operationEpochDay: Long,
  val fiscalPeriodKey: String,
  val previousBalanceCents: Long,
  val declaredBalanceCents: Long,
  val discrepancyCents: Long,
  val absDiscrepancyCents: Long,
  val explainedCents: Long = 0L,
  val remainingUnexplainedCents: Long,
  val status: String = ReconciliationStatuses.UNEXPLAINED, // UNEXPLAINED | PARTIALLY_EXPLAINED | RESOLVED | EXACT_MATCH
  val adjustmentTransactionId: String? = null,
  val syncStatus: String = SyncStatus.PENDING,
  val syncedAtMillis: Long? = null,
  val createdAtMillis: Long = System.currentTimeMillis(),
  val updatedAtMillis: Long = createdAtMillis,
  val deletedAtMillis: Long? = null,
)

@Entity(
  tableName = "sync_queue",
  indices = [Index("syncStatus"), Index("createdAtMillis")],
)
data class SyncQueueItemEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val entityType: String,
  val entityId: String,
  val operation: String,
  val payloadJson: String,
  val syncStatus: String = SyncStatus.PENDING,
  val createdAtMillis: Long = System.currentTimeMillis(),
  val lastAttemptMillis: Long? = null,
  val syncedAtMillis: Long? = null,
  val retryCount: Int = 0,
  val lastError: String? = null,
)

@Entity(tableName = "sync_settings")
data class SyncSettingsEntity(
  @PrimaryKey val id: Int = 1,
  val deviceId: String = "",
  val apiEndpointUrl: String = DEFAULT_API_BASE_URL,
  val apiAuthToken: String = "",
  val enrollmentToken: String = "",
  val isDeviceEnrolled: Boolean = false,
  val isDeviceRevoked: Boolean = false,
  val autoSyncOnWifi: Boolean = true,
  val deviceLabel: String = "Android",
  val lastSuccessfulSyncMillis: Long? = null,
  val lastAttemptMillis: Long? = null,
  val lastSyncServerMillis: Long = 0L,
  val lastSyncMessage: String? = null,
  val lastPullSuccessMillis: Long = 0L,
  val nextAllowedAttemptMillis: Long = 0L,
  val consecutiveFailures: Int = 0,
  // --- Explicit device registration (POST /api/v1/devices/register | recover, GET /devices/me) ---
  // NOTE: recoveryCode is never persisted; it is shown to the user only once.
  val ownerId: String? = null,
  val recoveryAlias: String? = null,
  val hasRecoveryConfigured: Boolean = false,
  val deviceStatus: String = DeviceStatus.UNREGISTERED,
  val enrolledAtMillis: Long? = null,
  val lastStatusCheckMillis: Long? = null,
) {
  companion object {
    val DEFAULT_API_BASE_URL: String
      get() = com.example.BuildConfig.API_BASE_URL.trim()
  }
}
