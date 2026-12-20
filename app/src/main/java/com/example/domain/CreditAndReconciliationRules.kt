package com.example.domain

import com.example.data.local.AccountEntity
import com.example.data.local.AccountKinds
import com.example.data.local.AccountReconciliationEntity
import com.example.data.local.CreditSubtypes
import com.example.data.local.FinanceTransactionEntity
import com.example.data.local.PaymentModes
import com.example.data.local.ReconciliationKinds
import com.example.data.local.ReconciliationStatuses
import com.example.data.local.TransactionKinds
import com.example.data.local.TransactionTypes
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round

data class ConsolidatedCreditTotals(
  val liquidityCents: Long,
  val totalCreditLimitCents: Long,
  val totalAvailableCreditCents: Long,
  val totalDebtCents: Long,
  val netWorthCents: Long,
)

data class InstallmentScheduleItem(
  val installmentNumber: Int,
  val fiscalPeriodKey: String,
  val amountCents: Long,
  val principalPortionCents: Long,
  val interestPortionCents: Long,
)

data class CreditValidationResult(
  val isValid: Boolean,
  val errorCode: String? = null,
  val errorMessage: String? = null,
  val warnings: List<String> = emptyList(),
)

enum class AjusteDetailKind {
  CASH_RECONCILIATION,
  DEBIT_RECONCILIATION,
  LOST_EXPENSE,
}

object CreditAndReconciliationRules {

  fun availableCreditCents(account: AccountEntity): Long {
    if (!account.effectiveIsCredit) return 0L
    return max(0L, account.balanceCents)
  }

  fun debtCents(account: AccountEntity): Long {
    if (!account.effectiveIsCredit) return 0L
    val limit = account.creditLimitCents
    return if (limit != null) {
      max(0L, limit - account.balanceCents)
    } else {
      if (account.balanceCents < 0L) abs(account.balanceCents) else 0L
    }
  }

  fun utilizationPercent(account: AccountEntity): Double? {
    if (!account.effectiveIsCredit) return null
    val limit = account.creditLimitCents ?: return null
    if (limit <= 0L) return null
    val debt = debtCents(account)
    return round((debt.toDouble() / limit.toDouble()) * 10000.0) / 100.0
  }

  fun computeConsolidatedCreditTotals(accounts: List<AccountEntity>): ConsolidatedCreditTotals {
    val active = accounts.filter { it.deletedAtMillis == null && it.isActive }
    val liquidityCents = active.filter { !it.effectiveIsCredit }.sumOf { it.balanceCents }
    val creditAccounts = active.filter { it.effectiveIsCredit }
    val totalCreditLimitCents = creditAccounts.sumOf { it.creditLimitCents ?: 0L }
    val totalAvailableCreditCents =
      creditAccounts
        .filter { !it.creditSubtype.equals(CreditSubtypes.LOAN, ignoreCase = true) }
        .sumOf { availableCreditCents(it) }
    val totalDebtCents = creditAccounts.sumOf { debtCents(it) }
    return ConsolidatedCreditTotals(
      liquidityCents = liquidityCents,
      totalCreditLimitCents = totalCreditLimitCents,
      totalAvailableCreditCents = totalAvailableCreditCents,
      totalDebtCents = totalDebtCents,
      netWorthCents = liquidityCents - totalDebtCents,
    )
  }

  fun addFiscalPeriods(basePeriodKey: String, offsetMonths: Int): String {
    var cursor = FiscalPeriod.fromKey(basePeriodKey) ?: return basePeriodKey
    if (offsetMonths > 0) {
      repeat(offsetMonths) { cursor = cursor.next() }
    } else if (offsetMonths < 0) {
      repeat(-offsetMonths) { cursor = cursor.previous() }
    }
    return cursor.key
  }

  fun computeInstallmentSchedule(
    baseFiscalPeriodKey: String,
    principalCents: Long,
    installmentsTotal: Int,
    gracePeriods: Int = 0,
    totalPayableCents: Long? = null,
  ): List<InstallmentScheduleItem> {
    if (installmentsTotal <= 0 || principalCents <= 0L) return emptyList()
    val totalPayable = (totalPayableCents ?: principalCents).coerceAtLeast(principalCents)
    val basePrincipal = principalCents / installmentsTotal
    val remPrincipal = principalCents % installmentsTotal
    val basePayable = totalPayable / installmentsTotal
    val remPayable = totalPayable % installmentsTotal

    return (1..installmentsTotal).map { i ->
      val p = basePrincipal + if (i == 1) remPrincipal else 0L
      val a = basePayable + if (i == 1) remPayable else 0L
      InstallmentScheduleItem(
        installmentNumber = i,
        fiscalPeriodKey = addFiscalPeriods(baseFiscalPeriodKey, gracePeriods + (i - 1)),
        amountCents = a,
        principalPortionCents = p,
        interestPortionCents = (a - p).coerceAtLeast(0L),
      )
    }
  }

  fun validateTransaction(
    typeId: String,
    account: AccountEntity,
    targetAccount: AccountEntity? = null,
    transactionKind: String = TransactionKinds.STANDARD,
    amountCents: Long,
    paymentMode: String? = null,
    installmentsTotal: Int? = null,
    gracePeriods: Int? = null,
    totalPayableCents: Long? = null,
    installmentNumber: Int? = null,
  ): CreditValidationResult {
    if (amountCents <= 0L) {
      return CreditValidationResult(false, "INVALID_AMOUNT", "El monto debe ser mayor a cero.")
    }

    if (transactionKind == TransactionKinds.CREDIT_PAYMENT) {
      if (!TransactionTypes.isExpense(typeId)) {
        return CreditValidationResult(
          false,
          "INVALID_CREDIT_PAYMENT_TYPE",
          "Un pago a crédito debe registrarse como Gasto.",
        )
      }
      if (account.effectiveIsCredit) {
        return CreditValidationResult(
          false,
          "INVALID_CREDIT_PAYMENT_SOURCE",
          "La cuenta origen del pago no puede ser de crédito.",
        )
      }
      if (targetAccount == null || !targetAccount.effectiveIsCredit) {
        return CreditValidationResult(
          false,
          "INVALID_CREDIT_PAYMENT_TARGET",
          "La cuenta destino del pago debe ser una cuenta de crédito.",
        )
      }
      if (paymentMode != null) {
        return CreditValidationResult(
          false,
          "INVALID_CREDIT_PAYMENT_MODE",
          "Un pago a crédito no admite modalidad de parcialidades.",
        )
      }
      return CreditValidationResult(true)
    }

    val isIncome = TransactionTypes.isIncome(typeId)
    if (account.effectiveIsCredit) {
      if (isIncome) {
        return CreditValidationResult(
          false,
          "INCOME_NOT_ALLOWED_ON_CREDIT_ACCOUNT",
          "No se permiten ingresos directos en cuentas de crédito.",
        )
      }
      if (
        account.creditSubtype.equals(CreditSubtypes.LOAN, ignoreCase = true) &&
          installmentNumber == null
      ) {
        return CreditValidationResult(
          false,
          "LOAN_EXPENSE_NOT_ALLOWED",
          "Las cuentas tipo Préstamo no permiten gastos de consumo directos.",
        )
      }
      if (paymentMode.isNullOrBlank()) {
        return CreditValidationResult(
          false,
          "CREDIT_PAYMENT_MODE_REQUIRED",
          "Selecciona una modalidad de pago (Normal, MSI o Diferido).",
        )
      }
      when (paymentMode.uppercase()) {
        PaymentModes.NORMAL -> {
          if (installmentsTotal != null || gracePeriods != null || totalPayableCents != null) {
            return CreditValidationResult(
              false,
              "INVALID_INSTALLMENTS_FOR_NORMAL",
              "La modalidad Normal no admite parcialidades ni meses de gracia.",
            )
          }
        }
        PaymentModes.MSI -> {
          if (installmentsTotal == null || installmentsTotal !in 2..120) {
            return CreditValidationResult(
              false,
              "INSTALLMENTS_REQUIRED",
              "MSI requiere entre 2 y 120 mensualidades.",
            )
          }
          if ((gracePeriods ?: 0) > 0) {
            return CreditValidationResult(
              false,
              "MSI_GRACE_PERIODS_NOT_ALLOWED",
              "MSI no permite meses de gracia.",
            )
          }
          if (totalPayableCents != null && totalPayableCents != amountCents) {
            return CreditValidationResult(
              false,
              "INVALID_MSI_TOTAL_PAYABLE",
              "En MSI el total a pagar debe ser igual al monto original.",
            )
          }
        }
        PaymentModes.DEFERRED -> {
          if (installmentsTotal == null || installmentsTotal !in 2..120) {
            return CreditValidationResult(
              false,
              "INSTALLMENTS_REQUIRED",
              "Diferido requiere entre 2 y 120 mensualidades.",
            )
          }
          if (gracePeriods != null && gracePeriods !in 0..60) {
            return CreditValidationResult(
              false,
              "INVALID_GRACE_PERIODS",
              "Los meses de gracia deben estar entre 0 y 60.",
            )
          }
          if (totalPayableCents != null && totalPayableCents < amountCents) {
            return CreditValidationResult(
              false,
              "INVALID_DEFERRED_TOTAL_PAYABLE",
              "El total a pagar no puede ser menor al monto original.",
            )
          }
        }
        else -> {
          return CreditValidationResult(
            false,
            "CREDIT_PAYMENT_MODE_REQUIRED",
            "Modalidad de pago no válida.",
          )
        }
      }

      val warnings =
        if (installmentNumber == null && amountCents > account.balanceCents) {
          listOf("CREDIT_LIMIT_EXCEEDED")
        } else {
          emptyList()
        }
      return CreditValidationResult(isValid = true, warnings = warnings)
    } else {
      if (paymentMode != null || installmentsTotal != null || gracePeriods != null || totalPayableCents != null) {
        return CreditValidationResult(
          false,
          "PAYMENT_MODE_ONLY_FOR_CREDIT",
          "Las parcialidades solo están disponibles en cuentas de crédito.",
        )
      }
      return CreditValidationResult(true)
    }
  }

  fun canEditTransaction(tx: FinanceTransactionEntity): CreditValidationResult {
    if (tx.installmentNumber != null) {
      return CreditValidationResult(
        false,
        "INSTALLMENT_CHILD_IMMUTABLE",
        "Las cuotas generadas automáticamente no se pueden editar directamente.",
      )
    }
    if (tx.transactionKind == TransactionKinds.BALANCE_ADJUSTMENT) {
      return CreditValidationResult(
        false,
        "BALANCE_ADJUSTMENT_MANAGED_BY_RECONCILIATION",
        "Los ajustes de arqueo solo se gestionan desde Descuadres y Arqueos.",
      )
    }
    return CreditValidationResult(true)
  }

  fun canDeleteTransaction(tx: FinanceTransactionEntity): CreditValidationResult {
    if (tx.installmentNumber != null) {
      return CreditValidationResult(
        false,
        "INSTALLMENT_CHILD_IMMUTABLE",
        "Las cuotas generadas automáticamente no se pueden eliminar directamente.",
      )
    }
    if (!tx.installmentPlanId.isNullOrBlank()) {
      return CreditValidationResult(
        false,
        "INSTALLMENT_PLAN_IN_PROGRESS",
        "Cancela el plan de parcialidades para revertir esta compra.",
      )
    }
    if (tx.transactionKind == TransactionKinds.BALANCE_ADJUSTMENT) {
      return CreditValidationResult(
        false,
        "BALANCE_ADJUSTMENT_MANAGED_BY_RECONCILIATION",
        "Revierte este movimiento eliminando su arqueo correspondiente.",
      )
    }
    return CreditValidationResult(true)
  }

  fun isAjusteClassification(classificationName: String?): Boolean =
    WithdrawalTransferRule.normalizeToken(classificationName) == "ajuste"

  fun resolveAjusteDetailKind(
    classificationName: String?,
    detailName: String?,
  ): AjusteDetailKind? {
    if (!isAjusteClassification(classificationName)) return null
    return when (WithdrawalTransferRule.normalizeToken(detailName)) {
      "efectivo" -> AjusteDetailKind.CASH_RECONCILIATION
      "debito" -> AjusteDetailKind.DEBIT_RECONCILIATION
      "perdido" -> AjusteDetailKind.LOST_EXPENSE
      else -> null
    }
  }

  fun isAccountAllowedForAjuste(
    kind: AjusteDetailKind,
    account: AccountEntity,
  ): Boolean {
    if (account.effectiveIsCredit) return false
    return when (kind) {
      AjusteDetailKind.CASH_RECONCILIATION ->
        account.accountKind.equals(AccountKinds.CASH, ignoreCase = true)
      AjusteDetailKind.DEBIT_RECONCILIATION ->
        account.accountKind.equals(AccountKinds.DEBIT, ignoreCase = true) ||
          account.accountKind.equals(AccountKinds.FINTECH, ignoreCase = true)
      AjusteDetailKind.LOST_EXPENSE -> true
    }
  }

  fun findCompatibleOpenReconciliations(
    accountId: String,
    isIncome: Boolean,
    txOperationEpochDay: Long,
    txAmountCents: Long,
    reconciliations: List<AccountReconciliationEntity>,
  ): List<AccountReconciliationEntity> {
    if (txAmountCents <= 0L) return emptyList()
    return reconciliations
      .filter { rec ->
        rec.deletedAtMillis == null &&
          rec.accountId == accountId &&
          (rec.status == ReconciliationStatuses.UNEXPLAINED ||
            rec.status == ReconciliationStatuses.PARTIALLY_EXPLAINED) &&
          rec.operationEpochDay >= txOperationEpochDay &&
          rec.remainingUnexplainedCents >= txAmountCents &&
          ((!isIncome && rec.discrepancyCents < 0L) || (isIncome && rec.discrepancyCents > 0L))
      }
      .sortedByDescending { it.operationEpochDay }
  }
}
