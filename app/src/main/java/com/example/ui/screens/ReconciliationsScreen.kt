package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.local.ReconciliationStatuses
import com.example.domain.FiscalPeriodCalculator
import com.example.ui.FinanceUiState
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.MonoFontFamily

@Composable
fun ReconciliationsScreen(
  state: FinanceUiState,
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val financeColors = LocalFinanceColors.current
  val openCount =
    state.allReconciliations.count {
      it.status == ReconciliationStatuses.UNEXPLAINED ||
        it.status == ReconciliationStatuses.PARTIALLY_EXPLAINED
    }
  val unexplainedTotalCents =
    state.allReconciliations
      .filter {
        it.status == ReconciliationStatuses.UNEXPLAINED ||
          it.status == ReconciliationStatuses.PARTIALLY_EXPLAINED
      }
      .sumOf { it.remainingUnexplainedCents }

  LazyColumn(
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    item {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        IconButton(onClick = onBack) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Volver",
          )
        }
        Text(
          text = "Descuadres y Arqueos",
          style = MaterialTheme.typography.titleLarge,
        )
      }
    }

    item {
      Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = if (openCount > 0) financeColors.pendingContainer else financeColors.incomeContainer,
        border =
          BorderStroke(
            1.dp,
            if (openCount > 0) financeColors.pendingAccent.copy(alpha = 0.45f)
            else financeColors.incomeAccent.copy(alpha = 0.45f),
          ),
      ) {
        Column(
          modifier = Modifier.padding(14.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Text(
            text =
              if (openCount > 0) "$openCount arqueo(s) por explicar"
              else "Sin descuadres pendientes",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
          )
          Text(
            text =
              if (openCount > 0)
                "Brecha sin explicar: ${FiscalPeriodCalculator.formatMxn(unexplainedTotalCents)}. Captura gastos/ingresos con fecha anterior al arqueo para vincularlos."
              else
                "Usa Capturar → Gasto → Ajuste → Efectivo o Débito para cuadrar tu saldo real.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }

    if (state.allReconciliations.isEmpty()) {
      item {
        Box(
          modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = "Aún no hay arqueos registrados.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    } else {
      items(state.allReconciliations, key = { it.id }) { rec ->
        val accName = state.accountsById[rec.accountId]?.name ?: "Cuenta"
        val (statusLabel, statusColor) =
          when (rec.status) {
            ReconciliationStatuses.UNEXPLAINED -> "Sin explicar" to financeColors.expenseAccent
            ReconciliationStatuses.PARTIALLY_EXPLAINED -> "Parcial" to financeColors.pendingAccent
            ReconciliationStatuses.RESOLVED -> "Resuelto" to financeColors.incomeAccent
            else -> "Cuadrado" to financeColors.periodAccent
          }
        Surface(
          modifier = Modifier.fillMaxWidth().testTag("reconciliation_row_${rec.id}"),
          shape = RoundedCornerShape(14.dp),
          color = MaterialTheme.colorScheme.surface,
          border = BorderStroke(1.dp, financeColors.cardBorder),
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = "$accName (${rec.reconciliationKind})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
              )
              Text(
                text = statusLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = statusColor,
              )
            }
            Text(
              text =
                "${FiscalPeriodCalculator.formatShortDate(rec.operationEpochDay)} • ${rec.fiscalPeriodKey}",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                text =
                  "App: ${FiscalPeriodCalculator.formatMxn(rec.previousBalanceCents)} → Real: ${FiscalPeriodCalculator.formatMxn(rec.declaredBalanceCents)}",
                style = MaterialTheme.typography.bodySmall,
              )
              Text(
                text =
                  if (rec.discrepancyCents == 0L) "$0.00"
                  else
                    FiscalPeriodCalculator.formatMxn(
                      cents = rec.absDiscrepancyCents,
                      includeSign = true,
                      isExpense = rec.discrepancyCents < 0L,
                    ),
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                color =
                  if (rec.discrepancyCents < 0L) financeColors.expenseAccent
                  else if (rec.discrepancyCents > 0L) financeColors.incomeAccent
                  else financeColors.periodAccent,
              )
            }
            if (rec.absDiscrepancyCents > 0L) {
              Text(
                text =
                  "Explicado: ${FiscalPeriodCalculator.formatMxn(rec.explainedCents)} • Pendiente: ${FiscalPeriodCalculator.formatMxn(rec.remainingUnexplainedCents)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }
      }
    }
  }
}
