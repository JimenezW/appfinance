package com.example

import com.example.data.local.AccountEntity
import com.example.data.local.AccountKinds
import com.example.data.local.AccountReconciliationEntity
import com.example.data.local.ClassificationEntity
import com.example.data.local.CreditSubtypes
import com.example.data.local.DetailItemEntity
import com.example.data.local.FinanceTransactionEntity
import com.example.data.local.PaymentModes
import com.example.data.local.ReconciliationKinds
import com.example.data.local.ReconciliationStatuses
import com.example.data.local.ScheduledRuleEntity
import com.example.data.local.ScheduledRuleKinds
import com.example.data.local.TransactionKinds
import com.example.data.local.TransactionTypes
import com.example.domain.AjusteDetailKind
import com.example.domain.BudgetEngine
import com.example.domain.CreditAndReconciliationRules
import com.example.domain.FiscalPeriod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CreditAndReconciliationRulesTest {

  private val debitAccount =
    AccountEntity(
      id = "acc-debit",
      name = "BBVA Débito",
      shortLabel = "BBVA",
      balanceCents = 100_000L, // $1,000.00
      accountKind = AccountKinds.DEBIT,
      isCredit = false,
    )

  private val cashAccount =
    AccountEntity(
      id = "acc-cash",
      name = "Efectivo",
      shortLabel = "Efectivo",
      balanceCents = 50_000L, // $500.00
      accountKind = AccountKinds.CASH,
      isCredit = false,
    )

  private val creditCard =
    AccountEntity(
      id = "acc-tdc",
      name = "TDC Azul",
      shortLabel = "TDC",
      balanceCents = 700_000L, // $7,000.00 available
      accountKind = AccountKinds.CREDIT,
      isCredit = true,
      creditSubtype = CreditSubtypes.REVOLVING_CARD,
      creditLimitCents = 1_000_000L, // $10,000.00 limit -> $3,000.00 debt
    )

  private val loanAccount =
    AccountEntity(
      id = "acc-loan",
      name = "Préstamo Auto",
      shortLabel = "Préstamo",
      balanceCents = 200_000L, // $2,000.00 available
      accountKind = AccountKinds.CREDIT,
      isCredit = true,
      creditSubtype = CreditSubtypes.LOAN,
      creditLimitCents = 500_000L, // $5,000.00 limit -> $3,000.00 debt
    )

  @Test
  fun creditMetrics_andConsolidatedTotals_separateLiquidityAndExcludeLoanFromAvailable() {
    assertEquals(300_000L, CreditAndReconciliationRules.debtCents(creditCard))
    assertEquals(700_000L, CreditAndReconciliationRules.availableCreditCents(creditCard))
    assertEquals(30.0, CreditAndReconciliationRules.utilizationPercent(creditCard)!!, 0.01)

    val totals =
      CreditAndReconciliationRules.computeConsolidatedCreditTotals(
        listOf(debitAccount, cashAccount, creditCard, loanAccount)
      )
    assertEquals(150_000L, totals.liquidityCents)
    assertEquals(1_500_000L, totals.totalCreditLimitCents)
    assertEquals(700_000L, totals.totalAvailableCreditCents) // excludes LOAN
    assertEquals(600_000L, totals.totalDebtCents) // includes LOAN
    assertEquals(150_000L - 600_000L, totals.netWorthCents)
  }

  @Test
  fun computeInstallmentSchedule_absorbsRemainderInFirstInstallmentAndRespectsGracePeriods() {
    val schedule =
      CreditAndReconciliationRules.computeInstallmentSchedule(
        baseFiscalPeriodKey = "2026-12",
        principalCents = 10_000L, // $100.00 in 3 installments -> 3334 + 3333 + 3333
        installmentsTotal = 3,
        gracePeriods = 2,
        totalPayableCents = 11_000L, // 3668 + 3666 + 3666
      )
    assertEquals(3, schedule.size)
    assertEquals("2027-02", schedule[0].fiscalPeriodKey)
    assertEquals(3_334L, schedule[0].principalPortionCents)
    assertEquals(3_668L, schedule[0].amountCents)
    assertEquals(334L, schedule[0].interestPortionCents)

    assertEquals("2027-03", schedule[1].fiscalPeriodKey)
    assertEquals(3_333L, schedule[1].principalPortionCents)
    assertEquals(3_666L, schedule[1].amountCents)

    assertEquals("2027-04", schedule[2].fiscalPeriodKey)
    assertEquals(10_000L, schedule.sumOf { it.principalPortionCents })
    assertEquals(11_000L, schedule.sumOf { it.amountCents })
  }

  @Test
  fun validateTransaction_enforcesCreditAndLoanAndPaymentModePolicies() {
    // Income on credit blocked
    val incOnCredit =
      CreditAndReconciliationRules.validateTransaction(
        typeId = TransactionTypes.INGRESO_UUID,
        account = creditCard,
        amountCents = 5_000L,
      )
    assertFalse(incOnCredit.isValid)
    assertEquals("INCOME_NOT_ALLOWED_ON_CREDIT_ACCOUNT", incOnCredit.errorCode)

    // Expense on LOAN blocked
    val expOnLoan =
      CreditAndReconciliationRules.validateTransaction(
        typeId = TransactionTypes.GASTO_UUID,
        account = loanAccount,
        amountCents = 5_000L,
        paymentMode = PaymentModes.NORMAL,
      )
    assertFalse(expOnLoan.isValid)
    assertEquals("LOAN_EXPENSE_NOT_ALLOWED", expOnLoan.errorCode)

    // PaymentMode required on credit
    val missingMode =
      CreditAndReconciliationRules.validateTransaction(
        typeId = TransactionTypes.GASTO_UUID,
        account = creditCard,
        amountCents = 5_000L,
        paymentMode = null,
      )
    assertFalse(missingMode.isValid)
    assertEquals("CREDIT_PAYMENT_MODE_REQUIRED", missingMode.errorCode)

    // PaymentMode forbidden on debit
    val modeOnDebit =
      CreditAndReconciliationRules.validateTransaction(
        typeId = TransactionTypes.GASTO_UUID,
        account = debitAccount,
        amountCents = 5_000L,
        paymentMode = PaymentModes.MSI,
        installmentsTotal = 3,
      )
    assertFalse(modeOnDebit.isValid)
    assertEquals("PAYMENT_MODE_ONLY_FOR_CREDIT", modeOnDebit.errorCode)

    // Overdraft produces warning but stays valid
    val overLimit =
      CreditAndReconciliationRules.validateTransaction(
        typeId = TransactionTypes.GASTO_UUID,
        account = creditCard,
        amountCents = 800_000L, // > 700_000 available
        paymentMode = PaymentModes.NORMAL,
      )
    assertTrue(overLimit.isValid)
    assertTrue(overLimit.warnings.contains("CREDIT_LIMIT_EXCEEDED"))

    // Valid CREDIT_PAYMENT
    val creditPayment =
      CreditAndReconciliationRules.validateTransaction(
        typeId = TransactionTypes.GASTO_UUID,
        account = debitAccount,
        targetAccount = creditCard,
        transactionKind = TransactionKinds.CREDIT_PAYMENT,
        amountCents = 100_000L,
      )
    assertTrue(creditPayment.isValid)
  }

  @Test
  fun immutabilityAndReconciliationRules_workAsExpected() {
    val childTx =
      FinanceTransactionEntity(
        id = "tx-child",
        createdAtMillis = 1L,
        operationEpochDay = 20_000L,
        fiscalPeriodKey = "2026-12",
        fiscalPeriodLabel = "Dic 2026",
        typeId = TransactionTypes.GASTO_UUID,
        classificationId = "c1",
        detailId = "d1",
        accountId = creditCard.id,
        amountCents = 10_000L,
        installmentPlanId = "plan-1",
        installmentNumber = 1,
      )
    assertFalse(CreditAndReconciliationRules.canEditTransaction(childTx).isValid)
    assertFalse(CreditAndReconciliationRules.canDeleteTransaction(childTx).isValid)

    val adjustmentTx =
      childTx.copy(
        id = "tx-adj",
        installmentPlanId = null,
        installmentNumber = null,
        transactionKind = TransactionKinds.BALANCE_ADJUSTMENT,
        reconciliationId = "rec-1",
      )
    assertFalse(CreditAndReconciliationRules.canEditTransaction(adjustmentTx).isValid)
    assertFalse(CreditAndReconciliationRules.canDeleteTransaction(adjustmentTx).isValid)

    assertEquals(
      AjusteDetailKind.CASH_RECONCILIATION,
      CreditAndReconciliationRules.resolveAjusteDetailKind("Ajuste", "Efectivo"),
    )
    assertEquals(
      AjusteDetailKind.DEBIT_RECONCILIATION,
      CreditAndReconciliationRules.resolveAjusteDetailKind("Ajuste", "Débito"),
    )
    assertTrue(
      CreditAndReconciliationRules.isAccountAllowedForAjuste(
        AjusteDetailKind.CASH_RECONCILIATION,
        cashAccount,
      )
    )
    assertFalse(
      CreditAndReconciliationRules.isAccountAllowedForAjuste(
        AjusteDetailKind.CASH_RECONCILIATION,
        debitAccount,
      )
    )
    assertFalse(
      CreditAndReconciliationRules.isAccountAllowedForAjuste(
        AjusteDetailKind.LOST_EXPENSE,
        creditCard,
      )
    )

    val openRec =
      AccountReconciliationEntity(
        id = "rec-1",
        accountId = cashAccount.id,
        reconciliationKind = ReconciliationKinds.CASH,
        operationEpochDay = 20_000L,
        fiscalPeriodKey = "2026-12",
        previousBalanceCents = 100_000L,
        declaredBalanceCents = 15_000L,
        discrepancyCents = -85_000L,
        absDiscrepancyCents = 85_000L,
        explainedCents = 0L,
        remainingUnexplainedCents = 85_000L,
        status = ReconciliationStatuses.UNEXPLAINED,
      )
    val compatible =
      CreditAndReconciliationRules.findCompatibleOpenReconciliations(
        accountId = cashAccount.id,
        isIncome = false,
        txOperationEpochDay = 19_999L,
        txAmountCents = 20_000L,
        reconciliations = listOf(openRec),
      )
    assertEquals(1, compatible.size)
  }

  @Test
  fun budgetEngine_excludesCreditPaymentLineReserveBalanceAdjustmentAndAjusteSuggestions() {
    val period = FiscalPeriod.fromKey("2026-12")!!
    val clsFood =
      ClassificationEntity(
        id = "cls-food",
        typeId = TransactionTypes.GASTO_UUID,
        name = "Alimentación",
        sortOrder = 0,
      )
    val clsAjuste =
      ClassificationEntity(
        id = "cls-ajuste",
        typeId = TransactionTypes.GASTO_UUID,
        name = "Ajuste",
        sortOrder = 1,
      )
    val detFood = DetailItemEntity(id = "det-food", classificationId = clsFood.id, name = "Comida", sortOrder = 0)
    val detPerdido = DetailItemEntity(id = "det-perdido", classificationId = clsAjuste.id, name = "Perdido", sortOrder = 0)

    val txs =
      listOf(
        // Normal food expense: counts ($100)
        FinanceTransactionEntity(
          id = "tx-1",
          createdAtMillis = 1L,
          operationEpochDay = 20_000L,
          fiscalPeriodKey = "2026-12",
          fiscalPeriodLabel = period.label,
          typeId = TransactionTypes.GASTO_UUID,
          classificationId = clsFood.id,
          detailId = detFood.id,
          accountId = debitAccount.id,
          amountCents = 10_000L,
        ),
        // CREDIT_PAYMENT: excluded ($500)
        FinanceTransactionEntity(
          id = "tx-2",
          createdAtMillis = 2L,
          operationEpochDay = 20_000L,
          fiscalPeriodKey = "2026-12",
          fiscalPeriodLabel = period.label,
          typeId = TransactionTypes.GASTO_UUID,
          classificationId = clsFood.id,
          detailId = detFood.id,
          accountId = debitAccount.id,
          targetAccountId = creditCard.id,
          transactionKind = TransactionKinds.CREDIT_PAYMENT,
          amountCents = 50_000L,
        ),
        // MSI origin reserve: excluded ($300)
        FinanceTransactionEntity(
          id = "tx-3",
          createdAtMillis = 3L,
          operationEpochDay = 20_000L,
          fiscalPeriodKey = "2026-12",
          fiscalPeriodLabel = period.label,
          typeId = TransactionTypes.GASTO_UUID,
          classificationId = clsFood.id,
          detailId = detFood.id,
          accountId = creditCard.id,
          paymentMode = PaymentModes.MSI,
          installmentsTotal = 3,
          isLineReserveOnly = true,
          amountCents = 30_000L,
        ),
        // BALANCE_ADJUSTMENT: excluded ($850)
        FinanceTransactionEntity(
          id = "tx-4",
          createdAtMillis = 4L,
          operationEpochDay = 20_000L,
          fiscalPeriodKey = "2026-12",
          fiscalPeriodLabel = period.label,
          typeId = TransactionTypes.GASTO_UUID,
          classificationId = clsAjuste.id,
          detailId = detPerdido.id,
          accountId = cashAccount.id,
          transactionKind = TransactionKinds.BALANCE_ADJUSTMENT,
          amountCents = 85_000L,
        ),
        // Ajuste -> Perdido: counts in spent ($20), excluded from unbudgeted & suggestions
        FinanceTransactionEntity(
          id = "tx-5",
          createdAtMillis = 5L,
          operationEpochDay = 20_000L,
          fiscalPeriodKey = "2026-12",
          fiscalPeriodLabel = period.label,
          typeId = TransactionTypes.GASTO_UUID,
          classificationId = clsAjuste.id,
          detailId = detPerdido.id,
          accountId = cashAccount.id,
          amountCents = 2_000L,
        ),
      )

    val graceRule =
      ScheduledRuleEntity(
        id = "rule-grace",
        title = "MSI en gracia",
        typeId = TransactionTypes.GASTO_UUID,
        classificationId = clsFood.id,
        detailId = detFood.id,
        accountId = creditCard.id,
        amountCents = 10_000L,
        dayOfMonth = 15,
        ruleKind = ScheduledRuleKinds.INSTALLMENT,
        installmentPlanId = "plan-grace",
        totalInstallments = 3,
        executedInstallments = 0,
        startFiscalPeriodKey = "2027-02",
        autoExecute = true,
      )

    val summary =
      BudgetEngine.evaluatePeriod(
        period = period,
        budgets = emptyList(),
        budgetItems = emptyList(),
        transactions = txs,
        classifications = listOf(clsFood, clsAjuste),
        details = listOf(detFood, detPerdido),
        scheduledRules = listOf(graceRule),
      )

    assertEquals(12_000L, summary.totalSpentCents) // $100 food + $20 perdido
    assertEquals(0L, summary.pendingScheduledExpenseCents) // grace period rule omitted
    assertNull(summary.unbudgetedCategories.firstOrNull { it.classificationId == clsAjuste.id })

    val suggestions =
      BudgetEngine.computeSuggestions(
        referencePeriod = period.next(),
        transactions = txs,
        classifications = listOf(clsFood, clsAjuste),
        details = listOf(detFood, detPerdido),
        lookbackPeriods = 1,
      )
    assertEquals(1, suggestions.categories.size)
    assertEquals(clsFood.id, suggestions.categories.first().classificationId)
  }
}
