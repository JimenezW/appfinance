package com.example.ui.screens

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.sync.SyncManager
import com.example.ui.BankStatementsUiState
import com.example.ui.FinanceUiState
import com.example.ui.theme.LocalFinanceColors

private enum class PdfDocumentType(val label: String) {
  BANK_STATEMENT("Estado de cuenta"),
  INVOICE("Factura"),
}

@Composable
fun BankStatementUploadScreen(
  state: FinanceUiState,
  bankState: BankStatementsUiState,
  onBack: () -> Unit,
  onRefresh: (fiscalPeriodKey: String?) -> Unit,
  onUploadPdf: (
    fileName: String,
    fileBytes: ByteArray,
    fiscalPeriodKey: String,
    parserId: String?,
    password: String?,
    strictReconciliation: Boolean,
    onCompleted: () -> Unit,
  ) -> Unit,
  onNotify: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val financeColors = LocalFinanceColors.current

  var selectedDocType by remember { mutableStateOf(PdfDocumentType.BANK_STATEMENT) }
  var selectedPeriod by remember { mutableStateOf(state.selectedPeriod) }
  var selectedParserId by remember { mutableStateOf<String?>(null) }
  var selectedFileName by remember { mutableStateOf<String?>(null) }
  var selectedFileBytes by remember { mutableStateOf<ByteArray?>(null) }
  var password by remember { mutableStateOf("") }
  var showPassword by remember { mutableStateOf(false) }
  var strictReconciliation by remember { mutableStateOf(true) }

  LaunchedEffect(selectedPeriod.key) {
    onRefresh(selectedPeriod.key)
  }

  val pdfPickerLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
      if (uri == null) return@rememberLauncherForActivityResult
      val readResult = readPdfFromUri(context, uri)
      readResult.fold(
        onSuccess = { (name, bytes) ->
          if (bytes.size > SyncManager.MAX_BANK_STATEMENT_BYTES) {
            onNotify("El PDF supera el límite máximo de 5 MB.")
          } else if (bytes.isEmpty()) {
            onNotify("El archivo PDF seleccionado está vacío.")
          } else {
            selectedFileName = name
            selectedFileBytes = bytes
          }
        },
        onFailure = { err ->
          onNotify("No se pudo leer el PDF: ${err.message ?: "error desconocido"}")
        },
      )
    }

  Column(modifier = modifier.fillMaxSize()) {
    // Top bar
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
          Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Volver")
        }
        Text(
          text = "Documentos PDF",
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
        )
      }
      IconButton(
        onClick = { onRefresh(selectedPeriod.key) },
        enabled = !bankState.isLoadingParsers && !bankState.isLoadingHistory,
      ) {
        Icon(Icons.Rounded.Refresh, contentDescription = "Actualizar")
      }
    }

    LazyColumn(
      modifier = Modifier.fillMaxSize(),
      contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      // Document type selector
      item {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          PdfDocumentType.entries.forEach { docType ->
            val selected = selectedDocType == docType
            Surface(
              onClick = { selectedDocType = docType },
              shape = RoundedCornerShape(12.dp),
              color =
                if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant,
              modifier = Modifier.weight(1f).height(44.dp),
            ) {
              Box(contentAlignment = Alignment.Center) {
                Text(
                  text = docType.label,
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                )
              }
            }
          }
        }
      }

      if (selectedDocType == PdfDocumentType.INVOICE) {
        item {
          Surface(
            shape = RoundedCornerShape(16.dp),
            color = financeColors.subtleSurface,
            border = BorderStroke(1.dp, financeColors.cardBorder),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.padding(16.dp),
              horizontalArrangement = Arrangement.spacedBy(12.dp),
              verticalAlignment = Alignment.Top,
            ) {
              Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
              )
              Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                  text = "Carga de Facturas PDF — Próximamente",
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                )
                Text(
                  text =
                    "El backend aún no cuenta con un endpoint para procesar facturas en PDF. " +
                      "En cuanto se habilite el API de facturas, podrás cargarlas desde esta sección.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        }
      } else {
        // Bank statement upload form
        item {
          Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, financeColors.cardBorder),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              Text(
                text = "Cargar Estado de Cuenta (PDF)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
              )

              // Fiscal period selector
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column {
                  Text(
                    text = "Periodo fiscal",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                  Text(
                    text = "${selectedPeriod.label} (${selectedPeriod.key})",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                  )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                  IconButton(onClick = { selectedPeriod = selectedPeriod.previous() }) {
                    Icon(Icons.Rounded.ChevronLeft, contentDescription = "Periodo anterior")
                  }
                  IconButton(onClick = { selectedPeriod = selectedPeriod.next() }) {
                    Icon(Icons.Rounded.ChevronRight, contentDescription = "Periodo siguiente")
                  }
                }
              }

              // Bank parser selector
              Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                  text = "Parser bancario (opcional)",
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  item {
                    FilterChip(
                      selected = selectedParserId == null,
                      onClick = { selectedParserId = null },
                      label = { Text("Automático") },
                    )
                  }
                  items(bankState.parsers, key = { it.id }) { parser ->
                    FilterChip(
                      selected = selectedParserId == parser.id,
                      onClick = { selectedParserId = parser.id },
                      label = { Text(parser.label) },
                    )
                  }
                }
              }

              // PDF file picker
              OutlinedButton(
                onClick = { pdfPickerLauncher.launch(arrayOf("application/pdf")) },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp),
              ) {
                Icon(
                  imageVector = Icons.Rounded.PictureAsPdf,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                  text =
                    if (selectedFileName != null) "Cambiar archivo PDF"
                    else "Seleccionar archivo PDF (máx. 5 MB)",
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }

              if (selectedFileName != null && selectedFileBytes != null) {
                val sizeKb = (selectedFileBytes!!.size / 1024.0)
                val sizeText =
                  if (sizeKb >= 1024.0) "%.2f MB".format(sizeKb / 1024.0)
                  else "%.0f KB".format(sizeKb.coerceAtLeast(1.0))
                Surface(
                  shape = RoundedCornerShape(10.dp),
                  color = financeColors.subtleSurface,
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                  ) {
                    Icon(
                      imageVector = Icons.Rounded.Description,
                      contentDescription = null,
                      tint = MaterialTheme.colorScheme.primary,
                      modifier = Modifier.size(18.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                      Text(
                        text = selectedFileName!!,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                      Text(
                        text = sizeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                      )
                    }
                  }
                }
              }

              // Optional PDF password
              OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("Contraseña del PDF (opcional)") },
                supportingText = {
                  Text("Solo se usa en memoria para abrir el PDF; nunca se guarda.")
                },
                leadingIcon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
                trailingIcon = {
                  IconButton(onClick = { showPassword = !showPassword }) {
                    Icon(
                      imageVector =
                        if (showPassword) Icons.Rounded.VisibilityOff
                        else Icons.Rounded.Visibility,
                      contentDescription =
                        if (showPassword) "Ocultar contraseña" else "Mostrar contraseña",
                    )
                  }
                },
                visualTransformation =
                  if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
              )

              // Strict reconciliation switch
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                  Text(
                    text = "Conciliación estricta",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                  )
                  Text(
                    text = "Valida consistencia de saldos del periodo",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
                Switch(
                  checked = strictReconciliation,
                  onCheckedChange = { strictReconciliation = it },
                )
              }

              // Upload button
              Button(
                onClick = {
                  val bytes = selectedFileBytes ?: return@Button
                  val name = selectedFileName ?: "estado_cuenta.pdf"
                  val pwd = password.takeIf { it.isNotEmpty() }
                  onUploadPdf(
                    name,
                    bytes,
                    selectedPeriod.key,
                    selectedParserId,
                    pwd,
                    strictReconciliation,
                  ) {
                    password = ""
                    selectedFileName = null
                    selectedFileBytes = null
                  }
                },
                enabled =
                  !bankState.isUploading &&
                    selectedFileBytes != null &&
                    state.syncSettings.apiEndpointUrl.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp),
              ) {
                if (bankState.isUploading) {
                  CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                  )
                  Spacer(modifier = Modifier.width(8.dp))
                  Text("Procesando PDF...")
                } else {
                  Icon(
                    imageVector = Icons.Rounded.CloudUpload,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                  )
                  Spacer(modifier = Modifier.width(8.dp))
                  Text("Subir y procesar PDF")
                }
              }

              if (state.syncSettings.apiEndpointUrl.isBlank()) {
                Text(
                  text = "Configura la URL del API en Administración → Cola de Sincronización.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.error,
                )
              }
            }
          }
        }

        // Result / Error banner
        if (bankState.lastSuccessMessage != null) {
          item {
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = financeColors.incomeContainer,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Row(
                modifier = Modifier.padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
              ) {
                Icon(
                  imageVector = Icons.Rounded.CheckCircle,
                  contentDescription = null,
                  tint = financeColors.incomeAccent,
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                  Text(
                    text = bankState.lastSuccessMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                  )
                  bankState.lastSuccessDetails?.let { details ->
                    Text(
                      text = details,
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                }
              }
            }
          }
        }

        if (bankState.lastErrorMessage != null) {
          item {
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = financeColors.expenseContainer,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Row(
                modifier = Modifier.padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
              ) {
                Icon(
                  imageVector = Icons.Rounded.ErrorOutline,
                  contentDescription = null,
                  tint = financeColors.expenseAccent,
                )
                Text(
                  text = bankState.lastErrorMessage,
                  style = MaterialTheme.typography.bodySmall,
                )
              }
            }
          }
        }

        // Upload history header
        item {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = "Historial de cargas (${selectedPeriod.key})",
              style = MaterialTheme.typography.titleSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (bankState.isLoadingHistory) {
              CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            }
          }
        }

        if (bankState.records.isEmpty() && !bankState.isLoadingHistory) {
          item {
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = financeColors.subtleSurface,
              border = BorderStroke(1.dp, financeColors.cardBorder),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(
                text = "Sin estados de cuenta cargados para este periodo.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(14.dp),
              )
            }
          }
        } else {
          items(bankState.records, key = { it.id }) { record ->
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = MaterialTheme.colorScheme.surface,
              border = BorderStroke(1.dp, financeColors.cardBorder),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Text(
                    text = record.fileName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                  )
                  Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = financeColors.periodContainer,
                  ) {
                    Text(
                      text = record.status,
                      style = MaterialTheme.typography.labelSmall,
                      color = financeColors.periodAccent,
                      modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                  }
                }
                if (record.summary.isNotBlank()) {
                  Text(
                    text = record.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
                if (record.createdAtLabel.isNotBlank()) {
                  Text(
                    text = record.createdAtLabel,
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
  }
}

private fun readPdfFromUri(context: Context, uri: Uri): Result<Pair<String, ByteArray>> =
  runCatching {
    var displayName = "estado_cuenta.pdf"
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
      ?.use { cursor ->
        if (cursor.moveToFirst()) {
          val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
          if (idx >= 0) {
            cursor.getString(idx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
          }
        }
      }
    val bytes =
      context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        ?: throw IllegalStateException("No se pudo abrir el flujo del archivo")
    displayName to bytes
  }
