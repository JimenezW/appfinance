package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.example.data.local.DeviceStatus
import com.example.data.local.SyncQueueItemEntity
import com.example.data.local.SyncStatus
import com.example.data.sync.SyncPhase
import com.example.ui.DeviceRegistrationUiState
import com.example.ui.FinanceUiState
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.MonoFontFamily
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SyncAndExportView(
  state: FinanceUiState,
  onBack: () -> Unit,
  onSaveSyncConfig: (endpointUrl: String, authToken: String, autoSyncOnWifi: Boolean, deviceLabel: String) -> Unit,
  onTriggerManualSync: () -> Unit,
  onTriggerFullHistorySync: () -> Unit = {},
  onLoadSyncBatchPreview: ((String) -> Unit) -> Unit,
  onGenerateAdminConfigJson: () -> String,
  onGenerateCapturedDataJson: () -> String,
  onGenerateCsv: () -> String,
  onGenerateJson: () -> String,
  onResetAllData: () -> Unit,
  onNotify: (String) -> Unit,
  deviceRegistrationState: DeviceRegistrationUiState = DeviceRegistrationUiState(),
  onRegisterDevice: (deviceLabel: String, recoveryAlias: String, enrollmentToken: String) -> Unit =
    { _, _, _ -> },
  onRefreshDeviceStatus: () -> Unit = {},
  onRecoverDevice: (
    recoveryAlias: String,
    recoveryCode: String,
    deviceLabel: String,
    revokePreviousDevices: Boolean,
  ) -> Unit = { _, _, _, _ -> },
  onDismissRecoveryCode: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  @Suppress("DEPRECATION")
  val clipboardManager = LocalClipboardManager.current
  val financeColors = LocalFinanceColors.current

  var authTokenInput by remember(state.syncSettings.apiAuthToken) {
    mutableStateOf(state.syncSettings.apiAuthToken)
  }
  var deviceLabelInput by remember(state.syncSettings.deviceLabel) {
    mutableStateOf(state.syncSettings.deviceLabel)
  }
  var recoveryAliasInput by remember(state.syncSettings.recoveryAlias) {
    mutableStateOf(state.syncSettings.recoveryAlias.orEmpty())
  }
  var isRecoverMode by remember { mutableStateOf(false) }
  var recoverAliasInput by remember { mutableStateOf("") }
  var recoverCodeInput by remember { mutableStateOf("") }
  var revokePreviousDevices by remember { mutableStateOf(true) }
  var confirmReset by remember { mutableStateOf(false) }
  var confirmFullHistory by remember { mutableStateOf(false) }
  var jsonPreviewTitle by remember { mutableStateOf<String?>(null) }
  var jsonPreviewContent by remember { mutableStateOf("") }

  val adminJsonLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
      if (uri != null) {
        runCatching {
            context.contentResolver.openOutputStream(uri)?.use { stream ->
              stream.write(onGenerateAdminConfigJson().toByteArray(Charsets.UTF_8))
            }
          }
          .onSuccess { onNotify("JSON de configuración Admin exportado") }
          .onFailure { onNotify("No se pudo guardar el JSON de Admin") }
      }
    }

  val capturedJsonLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
      if (uri != null) {
        runCatching {
            context.contentResolver.openOutputStream(uri)?.use { stream ->
              stream.write(onGenerateCapturedDataJson().toByteArray(Charsets.UTF_8))
            }
          }
          .onSuccess { onNotify("JSON de data capturada exportado") }
          .onFailure { onNotify("No se pudo guardar el JSON de captura") }
      }
    }

  val fullJsonLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
      if (uri != null) {
        runCatching {
            context.contentResolver.openOutputStream(uri)?.use { stream ->
              stream.write(onGenerateJson().toByteArray(Charsets.UTF_8))
            }
          }
          .onSuccess { onNotify("Respaldo completo JSON exportado") }
          .onFailure { onNotify("No se pudo guardar el archivo JSON") }
      }
    }

  val csvLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
      if (uri != null) {
        runCatching {
            context.contentResolver.openOutputStream(uri)?.use { stream ->
              stream.write(onGenerateCsv().toByteArray(Charsets.UTF_8))
            }
          }
          .onSuccess { onNotify("Respaldo CSV exportado correctamente") }
          .onFailure { onNotify("No se pudo guardar el archivo CSV") }
      }
    }

  Column(modifier = modifier.fillMaxSize()) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(onClick = onBack, modifier = Modifier.testTag("admin_sub_back_btn")) {
        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Volver a Administración")
      }
      Text(
        text = "Sincronización Wi-Fi y JSON",
        style = MaterialTheme.typography.titleMedium,
      )
    }

    LazyColumn(
      modifier = Modifier.fillMaxSize(),
      contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      // 1. Live Wi-Fi Sync Status Card
      item {
        val isWifi = state.wifiState.isWifiConnected
        val isSyncing = state.syncRuntimeStatus.phase == SyncPhase.SYNCING
        val statusColor =
          when {
            state.syncRuntimeStatus.phase == SyncPhase.ERROR ||
              state.syncRuntimeStatus.phase == SyncPhase.REVOKED -> financeColors.expenseAccent
            isWifi && state.pendingSyncCount == 0 -> financeColors.incomeAccent
            isWifi -> financeColors.periodAccent
            else -> financeColors.pendingAccent
          }
        val containerColor =
          when {
            state.syncRuntimeStatus.phase == SyncPhase.ERROR ||
              state.syncRuntimeStatus.phase == SyncPhase.REVOKED -> financeColors.expenseContainer
            isWifi && state.pendingSyncCount == 0 -> financeColors.incomeContainer
            isWifi -> financeColors.periodContainer
            else -> financeColors.pendingContainer
          }

        Surface(
          shape = RoundedCornerShape(16.dp),
          color = MaterialTheme.colorScheme.surface,
          border = BorderStroke(1.dp, financeColors.cardBorder),
          modifier = Modifier.fillMaxWidth().testTag("sync_status_card"),
        ) {
          Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = containerColor,
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  Icon(
                    imageVector = if (isWifi) Icons.Rounded.Wifi else Icons.Rounded.WifiOff,
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier.size(16.dp),
                  )
                  Text(
                    text = state.wifiState.statusLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = statusColor,
                  )
                }
              }

              Surface(
                shape = RoundedCornerShape(10.dp),
                color =
                  if (state.pendingSyncCount > 0) financeColors.pendingContainer
                  else financeColors.incomeContainer,
              ) {
                Text(
                  text =
                    if (state.pendingSyncCount > 0) "${state.pendingSyncCount} pendientes"
                    else "Al día",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.Bold,
                  color =
                    if (state.pendingSyncCount > 0) financeColors.pendingAccent
                    else financeColors.incomeAccent,
                  modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
              }
            }

            Text(
              text = state.syncRuntimeStatus.message,
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurface,
            )

            state.syncSettings.lastSuccessfulSyncMillis?.let { lastMs ->
              Text(
                text = "Última sincronización exitosa: ${formatDateTime(lastMs)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }

            val telemetry = state.syncDailyTelemetry
            Text(
              text =
                "Consumo API hoy: ${telemetry.batchCallsToday} lotes • ${telemetry.pullCallsToday} pulls • ${telemetry.pdfCallsToday} PDF (${telemetry.pulledDocsToday} docs)",
              style = MaterialTheme.typography.labelSmall,
              fontFamily = MonoFontFamily,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.testTag("sync_daily_telemetry_text"),
            )

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                  text = "Sincronización automática por Wi-Fi",
                  style = MaterialTheme.typography.titleSmall,
                )
                Text(
                  text = "Agrupa cambios (5 min o al salir) y consulta novedades cada 60 min en Wi-Fi",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              Switch(
                checked = state.syncSettings.autoSyncOnWifi,
                onCheckedChange = { enabled ->
                  onSaveSyncConfig(
                    state.syncSettings.apiEndpointUrl,
                    authTokenInput,
                    enabled,
                    deviceLabelInput,
                  )
                },
                modifier = Modifier.testTag("auto_wifi_sync_switch"),
              )
            }

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Button(
                onClick = onTriggerManualSync,
                enabled = !isSyncing,
                modifier = Modifier.weight(1f).height(48.dp).testTag("sync_now_btn"),
                shape = RoundedCornerShape(12.dp),
              ) {
                if (isSyncing) {
                  CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = Color.White,
                  )
                } else {
                  Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text("Sincronizar ahora", maxLines = 1, overflow = TextOverflow.Ellipsis)
              }

              OutlinedButton(
                onClick = {
                  onLoadSyncBatchPreview { json ->
                    jsonPreviewTitle = "Payload JSON de Sincronización Wi-Fi"
                    jsonPreviewContent = json
                  }
                },
                modifier = Modifier.height(48.dp).testTag("preview_sync_batch_btn"),
                shape = RoundedCornerShape(12.dp),
              ) {
                Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Ver Payload")
              }
            }

            OutlinedButton(
              onClick = { confirmFullHistory = true },
              enabled = !isSyncing,
              modifier = Modifier.fillMaxWidth().height(44.dp).testTag("full_history_sync_btn"),
              shape = RoundedCornerShape(12.dp),
            ) {
              Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Descargar histórico")
            }

            val latestDiagnostic =
              state.syncRuntimeStatus.diagnosticReport
                ?: state.syncSettings.lastSyncMessage?.takeIf { it.contains("=== Diagnóstico") }
            if (!latestDiagnostic.isNullOrBlank()) {
              OutlinedButton(
                onClick = {
                  jsonPreviewTitle = "Diagnóstico del Último Error"
                  jsonPreviewContent = latestDiagnostic
                },
                modifier = Modifier.fillMaxWidth().height(42.dp).testTag("view_sync_diagnostic_btn"),
                shape = RoundedCornerShape(12.dp),
                colors =
                  ButtonDefaults.outlinedButtonColors(
                    contentColor = financeColors.expenseAccent
                  ),
              ) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Ver / Copiar diagnóstico del error")
              }
            }
          }
        }
      }

      // 2. Device Security, Explicit Registration & Self-Service Recovery Card
      item {
        val settings = state.syncSettings
        val normalizedStatus =
          DeviceStatus.normalize(settings.deviceStatus).let { parsed ->
            if (parsed == DeviceStatus.UNREGISTERED) {
              when {
                settings.isDeviceRevoked -> DeviceStatus.REVOKED
                settings.isDeviceEnrolled -> DeviceStatus.ACTIVE
                else -> DeviceStatus.UNREGISTERED
              }
            } else {
              parsed
            }
          }
        val isBusy =
          deviceRegistrationState.isRegistering ||
            deviceRegistrationState.isCheckingStatus ||
            deviceRegistrationState.isRecovering
        val needsTokenOrNotEnrolled = !settings.isDeviceEnrolled || settings.isDeviceRevoked
        val needsRegistrationOrRecovery =
          !settings.isDeviceEnrolled || settings.isDeviceRevoked || !settings.hasRecoveryConfigured

        val statusLabel =
          when (normalizedStatus) {
            DeviceStatus.ACTIVE -> "Activo (ECDSA P-256)"
            DeviceStatus.PENDING_APPROVAL -> "Pendiente de aprobación"
            DeviceStatus.REVOKED -> "REVOCADO"
            else -> "Sin registrar"
          }
        val statusColor =
          when (normalizedStatus) {
            DeviceStatus.REVOKED -> financeColors.expenseAccent
            DeviceStatus.ACTIVE -> financeColors.incomeAccent
            DeviceStatus.PENDING_APPROVAL -> financeColors.pendingAccent
            else -> MaterialTheme.colorScheme.onSurfaceVariant
          }

        Surface(
          shape = RoundedCornerShape(16.dp),
          color = MaterialTheme.colorScheme.surface,
          border = BorderStroke(1.dp, financeColors.cardBorder),
          modifier = Modifier.fillMaxWidth().testTag("device_security_card"),
        ) {
          Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.CloudSync,
                contentDescription = null,
                tint = financeColors.periodAccent,
              )
              Text(
                text = "Seguridad y Vinculación del Dispositivo",
                style = MaterialTheme.typography.titleSmall,
              )
            }

            if (settings.deviceId.isNotBlank()) {
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = financeColors.subtleSurface,
                border = BorderStroke(1.dp, financeColors.cardBorder),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Column(
                  modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp, bottom = 10.dp, end = 4.dp),
                  verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                  ) {
                    Column(modifier = Modifier.weight(1f)) {
                      Text(
                        text = "Device ID • $statusLabel",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = statusColor,
                      )
                      Text(
                        text = settings.deviceId,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = MonoFontFamily,
                        color = MaterialTheme.colorScheme.onSurface,
                      )
                    }
                    IconButton(
                      onClick = {
                        clipboardManager.setText(AnnotatedString(settings.deviceId))
                        onNotify("Device ID copiado al portapapeles")
                      },
                      modifier = Modifier.testTag("copy_device_id_btn"),
                    ) {
                      Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "Copiar Device ID",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                      )
                    }
                  }

                  if (!settings.ownerId.isNullOrBlank()) {
                    Text(
                      text = "Owner ID: ${settings.ownerId}",
                      style = MaterialTheme.typography.labelSmall,
                      fontFamily = MonoFontFamily,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                  if (!settings.recoveryAlias.isNullOrBlank()) {
                    Text(
                      text = "Alias de recuperación: ${settings.recoveryAlias}",
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }

                  Row(
                    modifier = Modifier.padding(top = 4.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Surface(
                      shape = RoundedCornerShape(8.dp),
                      color =
                        if (settings.hasRecoveryConfigured) financeColors.incomeContainer
                        else financeColors.pendingContainer,
                    ) {
                      Text(
                        text =
                          if (settings.hasRecoveryConfigured) "Recuperación configurada"
                          else "Sin recuperación configurada",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color =
                          if (settings.hasRecoveryConfigured) financeColors.incomeAccent
                          else financeColors.pendingAccent,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                      )
                    }
                  }
                }
              }
            }

            OutlinedButton(
              onClick = onRefreshDeviceStatus,
              enabled = !isBusy,
              modifier = Modifier.fillMaxWidth().height(44.dp).testTag("check_device_status_btn"),
              shape = RoundedCornerShape(12.dp),
            ) {
              if (deviceRegistrationState.isCheckingStatus) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
              } else {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
              }
              Spacer(modifier = Modifier.width(6.dp))
              Text("Verificar estado en servidor")
            }

            deviceRegistrationState.lastErrorMessage?.let { errorMsg ->
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = financeColors.expenseContainer,
                modifier = Modifier.fillMaxWidth().testTag("device_registration_error_banner"),
              ) {
                Text(
                  text = errorMsg,
                  style = MaterialTheme.typography.bodySmall,
                  color = financeColors.expenseAccent,
                  modifier = Modifier.padding(10.dp),
                )
              }
            }

            deviceRegistrationState.lastStatusMessage?.let { statusMsg ->
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = financeColors.incomeContainer,
                modifier = Modifier.fillMaxWidth().testTag("device_registration_status_banner"),
              ) {
                Text(
                  text = statusMsg,
                  style = MaterialTheme.typography.bodySmall,
                  color = financeColors.incomeAccent,
                  modifier = Modifier.padding(10.dp),
                )
              }
            }

            deviceRegistrationState.lastRecoverySummary?.let { summary ->
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = financeColors.subtleSurface,
                border = BorderStroke(1.dp, financeColors.cardBorder),
                modifier = Modifier.fillMaxWidth().testTag("device_recovery_summary_banner"),
              ) {
                Text(
                  text = summary,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurface,
                  modifier = Modifier.padding(10.dp),
                )
              }
            }

            if (needsRegistrationOrRecovery) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                if (!isRecoverMode) {
                  Button(
                    onClick = { isRecoverMode = false },
                    modifier = Modifier.weight(1f).height(42.dp).testTag("device_mode_register_tab"),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                  ) {
                    Text("Registrar dispositivo", maxLines = 1, overflow = TextOverflow.Ellipsis)
                  }
                  OutlinedButton(
                    onClick = { isRecoverMode = true },
                    modifier = Modifier.weight(1f).height(42.dp).testTag("device_mode_recover_tab"),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                  ) {
                    Text("Recuperar mis datos", maxLines = 1, overflow = TextOverflow.Ellipsis)
                  }
                } else {
                  OutlinedButton(
                    onClick = { isRecoverMode = false },
                    modifier = Modifier.weight(1f).height(42.dp).testTag("device_mode_register_tab"),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                  ) {
                    Text("Registrar dispositivo", maxLines = 1, overflow = TextOverflow.Ellipsis)
                  }
                  Button(
                    onClick = { isRecoverMode = true },
                    modifier = Modifier.weight(1f).height(42.dp).testTag("device_mode_recover_tab"),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                  ) {
                    Text("Recuperar mis datos", maxLines = 1, overflow = TextOverflow.Ellipsis)
                  }
                }
              }

              if (!isRecoverMode) {
                Text(
                  text =
                    if (settings.isDeviceEnrolled && !settings.hasRecoveryConfigured) {
                      "Este dispositivo ya está vinculado, pero aún no tiene perfil de recuperación. Regístralo para guardar sus metadatos y generar tu código único de respaldo."
                    } else {
                      "Registra este dispositivo explícitamente con firma ECDSA P-256 (AndroidKeyStore) y configura un alias para recibir tu código único de recuperación."
                    },
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                  value = deviceLabelInput,
                  onValueChange = { deviceLabelInput = it },
                  label = { Text("Etiqueta del dispositivo") },
                  singleLine = true,
                  modifier = Modifier.fillMaxWidth().testTag("device_label_input"),
                  shape = RoundedCornerShape(12.dp),
                )
                OutlinedTextField(
                  value = recoveryAliasInput,
                  onValueChange = { recoveryAliasInput = it },
                  label = { Text("Correo o alias de recuperación") },
                  placeholder = { Text("ej. usuario@correo.com") },
                  singleLine = true,
                  modifier = Modifier.fillMaxWidth().testTag("recovery_alias_input"),
                  shape = RoundedCornerShape(12.dp),
                )
                if (needsTokenOrNotEnrolled) {
                  OutlinedTextField(
                    value = authTokenInput,
                    onValueChange = { authTokenInput = it },
                    label = { Text("Código de vinculación (si aplica)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("api_token_input"),
                    shape = RoundedCornerShape(12.dp),
                  )
                }
                Button(
                  onClick = {
                    onRegisterDevice(
                      deviceLabelInput,
                      recoveryAliasInput,
                      if (needsTokenOrNotEnrolled) authTokenInput else "",
                    )
                  },
                  enabled = !isBusy,
                  modifier = Modifier.fillMaxWidth().height(48.dp).testTag("register_device_btn"),
                  shape = RoundedCornerShape(12.dp),
                ) {
                  if (deviceRegistrationState.isRegistering) {
                    CircularProgressIndicator(
                      modifier = Modifier.size(16.dp),
                      strokeWidth = 2.dp,
                      color = Color.White,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                  }
                  Text("Registrar dispositivo")
                }
              } else {
                Text(
                  text =
                    "Si cambiaste o perdiste tu teléfono, ingresa tu alias y el código de recuperación para migrar tus movimientos, cuentas y presupuestos a este dispositivo.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                  value = recoverAliasInput,
                  onValueChange = { recoverAliasInput = it },
                  label = { Text("Correo o alias de recuperación") },
                  placeholder = { Text("ej. usuario@correo.com") },
                  singleLine = true,
                  modifier = Modifier.fillMaxWidth().testTag("recover_alias_input"),
                  shape = RoundedCornerShape(12.dp),
                )
                OutlinedTextField(
                  value = recoverCodeInput,
                  onValueChange = { recoverCodeInput = it },
                  label = { Text("Código de recuperación") },
                  placeholder = { Text("ej. ABCD-EFGH-1234-5678") },
                  singleLine = true,
                  modifier = Modifier.fillMaxWidth().testTag("recover_code_input"),
                  shape = RoundedCornerShape(12.dp),
                )
                OutlinedTextField(
                  value = deviceLabelInput,
                  onValueChange = { deviceLabelInput = it },
                  label = { Text("Etiqueta de este dispositivo") },
                  singleLine = true,
                  modifier = Modifier.fillMaxWidth().testTag("device_label_input"),
                  shape = RoundedCornerShape(12.dp),
                )
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                      text = "Revocar dispositivos anteriores",
                      style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                      text = "Desactiva el acceso del teléfono anterior al completar la migración",
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                  Switch(
                    checked = revokePreviousDevices,
                    onCheckedChange = { revokePreviousDevices = it },
                    modifier = Modifier.testTag("recover_revoke_previous_switch"),
                  )
                }
                Button(
                  onClick = {
                    onRecoverDevice(
                      recoverAliasInput,
                      recoverCodeInput,
                      deviceLabelInput,
                      revokePreviousDevices,
                    )
                  },
                  enabled = !isBusy,
                  modifier = Modifier.fillMaxWidth().height(48.dp).testTag("recover_device_btn"),
                  shape = RoundedCornerShape(12.dp),
                ) {
                  if (deviceRegistrationState.isRecovering) {
                    CircularProgressIndicator(
                      modifier = Modifier.size(16.dp),
                      strokeWidth = 2.dp,
                      color = Color.White,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                  }
                  Text("Restaurar mis datos")
                }
              }
            } else {
              Text(
                text =
                  "Dispositivo registrado y autenticado con firma criptográfica ECDSA P-256 (AndroidKeyStore). La conexión con el servidor es automática y segura.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              OutlinedTextField(
                value = deviceLabelInput,
                onValueChange = { deviceLabelInput = it },
                label = { Text("Etiqueta del dispositivo") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("device_label_input"),
                shape = RoundedCornerShape(12.dp),
              )
              Button(
                onClick = {
                  onSaveSyncConfig(
                    settings.apiEndpointUrl,
                    "",
                    settings.autoSyncOnWifi,
                    deviceLabelInput,
                  )
                },
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("save_api_config_btn"),
                shape = RoundedCornerShape(12.dp),
              ) {
                Text("Guardar etiqueta del dispositivo")
              }
            }
          }
        }
      }

      // 3. Manual JSON Export Section (Admin Config & Captured Data)
      item {
        Surface(
          shape = RoundedCornerShape(16.dp),
          color = MaterialTheme.colorScheme.surface,
          border = BorderStroke(1.dp, financeColors.cardBorder),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Text(
              text = "Extracción Manual en JSON (Base para API)",
              style = MaterialTheme.typography.titleSmall,
            )
            Text(
              text =
                "Extrae por separado la configuración del administrador y los movimientos capturados para diseñar y probar el contrato JSON de tu API.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            JsonExportActionRow(
              title = "Exportar Admin configurado (JSON)",
              subtitle =
                "${state.allClassifications.size} clasif. • ${state.allAccounts.size} cuentas • ${state.allMerchants.size} comercios • ${state.allScheduledRules.size} reglas",
              isPrimary = true,
              exportTag = "export_admin_json_btn",
              previewTag = "preview_admin_json_btn",
              onExport = { adminJsonLauncher.launch("mis_finanzas_admin_config.json") },
              onPreview = {
                jsonPreviewTitle = "JSON Configuración Admin"
                jsonPreviewContent = onGenerateAdminConfigJson()
              },
            )

            JsonExportActionRow(
              title = "Exportar Data capturada (JSON)",
              subtitle =
                "${state.allTransactions.size} movimientos • ${state.pendingSyncCount} pendientes de envío",
              isPrimary = true,
              exportTag = "export_captured_json_btn",
              previewTag = "preview_captured_json_btn",
              onExport = { capturedJsonLauncher.launch("mis_finanzas_data_capturada.json") },
              onPreview = {
                jsonPreviewTitle = "JSON Data Capturada"
                jsonPreviewContent = onGenerateCapturedDataJson()
              },
            )

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              OutlinedButton(
                onClick = { fullJsonLauncher.launch("mis_finanzas_respaldo_completo.json") },
                modifier = Modifier.weight(1f).height(48.dp).testTag("export_json_btn"),
                shape = RoundedCornerShape(12.dp),
              ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Respaldo JSON", maxLines = 1, overflow = TextOverflow.Ellipsis)
              }
              OutlinedButton(
                onClick = { csvLauncher.launch("mis_finanzas_movimientos.csv") },
                modifier = Modifier.weight(1f).height(48.dp).testTag("export_csv_btn"),
                shape = RoundedCornerShape(12.dp),
              ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("CSV", maxLines = 1, overflow = TextOverflow.Ellipsis)
              }
            }
          }
        }
      }

      // 4. Outbox Queue History
      item {
        Text(
          text = "Cola de Sincronización (${state.syncQueueHistory.size})",
          style = MaterialTheme.typography.titleSmall,
        )
      }

      if (state.syncQueueHistory.isEmpty()) {
        item {
          Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, financeColors.cardBorder),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.padding(16.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.CloudDone,
                contentDescription = null,
                tint = financeColors.incomeAccent,
              )
              Text(
                text =
                  "Aún no hay cambios locales en cola. Cada movimiento o edición offline se registrará aquí automáticamente.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }
      } else {
        items(state.syncQueueHistory.take(3), key = { it.id }) { qItem ->
          SyncQueueItemCard(item = qItem)
        }
      }

      // 5. Reset Local Data
      item {
        Spacer(modifier = Modifier.height(6.dp))
        OutlinedButton(
          onClick = { confirmReset = true },
          modifier = Modifier.fillMaxWidth().height(48.dp),
          shape = RoundedCornerShape(12.dp),
          colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        ) {
          Icon(Icons.Rounded.RestartAlt, contentDescription = null)
          Spacer(modifier = Modifier.width(6.dp))
          Text("Restablecer catálogos y limpiar movimientos")
        }
      }
    }
  }

  jsonPreviewTitle?.let { title ->
    JsonPreviewDialog(
      title = title,
      jsonContent = jsonPreviewContent,
      onDismiss = { jsonPreviewTitle = null },
      onNotify = onNotify,
    )
  }

  if (confirmFullHistory) {
    AlertDialog(
      onDismissRequest = { confirmFullHistory = false },
      title = { Text("Descargar histórico completo") },
      text = {
        Text(
          "Esta acción consultará todos los registros del servidor desde el inicio (since=0), lo que consume más lecturas de la cuota diaria. Úsala solo si instalaste la app en un dispositivo nuevo o necesitas reconstruir el historial."
        )
      },
      confirmButton = {
        Button(
          onClick = {
            confirmFullHistory = false
            onTriggerFullHistorySync()
          },
          modifier = Modifier.testTag("confirm_full_history_btn"),
        ) {
          Text("Descargar todo")
        }
      },
      dismissButton = {
        TextButton(onClick = { confirmFullHistory = false }) { Text("Cancelar") }
      },
    )
  }

  if (confirmReset) {
    AlertDialog(
      onDismissRequest = { confirmReset = false },
      title = { Text("Restablecer datos locales") },
      text = {
        Text(
          "Se borrarán todas las transacciones registradas, la cola de sincronización y se restaurarán los catálogos semilla originales."
        )
      },
      confirmButton = {
        Button(
          onClick = {
            confirmReset = false
            onResetAllData()
          },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
        ) {
          Text("Restablecer")
        }
      },
      dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancelar") } },
    )
  }

  deviceRegistrationState.oneTimeRecoveryCode?.let { recoveryCode ->
    AlertDialog(
      onDismissRequest = {},
      properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
      title = { Text("Guarda tu código de recuperación") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(
            text =
              "Este código se muestra una única vez y NO se guarda en el teléfono ni se puede volver a consultar. Si cambias o pierdes este dispositivo, lo necesitarás para restaurar tus datos.",
            style = MaterialTheme.typography.bodySmall,
          )
          if (!deviceRegistrationState.oneTimeRecoveryAlias.isNullOrBlank()) {
            Text(
              text = "Alias: ${deviceRegistrationState.oneTimeRecoveryAlias}",
              style = MaterialTheme.typography.bodySmall,
              fontWeight = FontWeight.SemiBold,
            )
          }
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text(
              text = recoveryCode,
              fontFamily = MonoFontFamily,
              fontWeight = FontWeight.Bold,
              style = MaterialTheme.typography.titleMedium,
              modifier = Modifier.padding(14.dp).testTag("one_time_recovery_code_text"),
            )
          }
          OutlinedButton(
            onClick = {
              clipboardManager.setText(AnnotatedString(recoveryCode))
              onNotify("Código de recuperación copiado")
            },
            modifier = Modifier.fillMaxWidth().testTag("copy_recovery_code_btn"),
            shape = RoundedCornerShape(10.dp),
          ) {
            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Copiar código")
          }
        }
      },
      confirmButton = {
        Button(
          onClick = onDismissRecoveryCode,
          modifier = Modifier.testTag("acknowledge_recovery_code_btn"),
        ) {
          Text("Ya guardé mi código")
        }
      },
    )
  }
}

@Composable
fun JsonExportActionRow(
  title: String,
  subtitle: String,
  isPrimary: Boolean,
  exportTag: String,
  previewTag: String,
  onExport: () -> Unit,
  onPreview: () -> Unit,
) {
  val financeColors = LocalFinanceColors.current
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (isPrimary) {
      Button(
        onClick = onExport,
        modifier = Modifier.weight(1f).height(52.dp).testTag(exportTag),
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
      ) {
        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.85f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    } else {
      OutlinedButton(
        onClick = onExport,
        modifier = Modifier.weight(1f).height(52.dp).testTag(exportTag),
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
      ) {
        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }

    Surface(
      onClick = onPreview,
      modifier = Modifier.size(52.dp).testTag(previewTag),
      shape = RoundedCornerShape(12.dp),
      color = financeColors.subtleSurface,
      border = BorderStroke(1.dp, financeColors.cardBorder),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
      ) {
        Icon(
          imageVector = Icons.Rounded.Code,
          contentDescription = "Ver y copiar JSON",
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(20.dp),
        )
      }
    }
  }
}

@Composable
fun JsonPreviewDialog(
  title: String,
  jsonContent: String,
  onDismiss: () -> Unit,
  onNotify: (String) -> Unit,
) {
  @Suppress("DEPRECATION")
  val clipboard = LocalClipboardManager.current

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title, style = MaterialTheme.typography.titleMedium) },
    text = {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 360.dp),
      ) {
        Text(
          text = jsonContent,
          fontFamily = MonoFontFamily,
          fontSize = 11.sp,
          lineHeight = 15.sp,
          modifier =
            Modifier.padding(10.dp)
              .verticalScroll(rememberScrollState())
              .horizontalScroll(rememberScrollState()),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = {
          clipboard.setText(AnnotatedString(jsonContent))
          onNotify("JSON copiado al portapapeles")
          onDismiss()
        },
        modifier = Modifier.testTag("copy_json_dialog_btn"),
      ) {
        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text("Copiar JSON")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cerrar") }
    },
  )
}

@Composable
private fun SyncQueueItemCard(item: SyncQueueItemEntity) {
  val financeColors = LocalFinanceColors.current
  val (badgeBg, badgeText, statusLabel) =
    when (item.syncStatus) {
      SyncStatus.SYNCED -> Triple(financeColors.incomeContainer, financeColors.incomeAccent, "SINCRONIZADO")
      SyncStatus.FAILED -> Triple(financeColors.expenseContainer, financeColors.expenseAccent, "ERROR")
      else -> Triple(financeColors.pendingContainer, financeColors.pendingAccent, "PENDIENTE")
    }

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
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Icon(
            imageVector =
              if (item.syncStatus == SyncStatus.SYNCED) Icons.Rounded.CloudDone
              else Icons.Rounded.CloudQueue,
            contentDescription = null,
            tint = badgeText,
            modifier = Modifier.size(16.dp),
          )
          Text(
            text = "${item.entityType} • ${item.operation}",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
          )
        }
        Surface(shape = RoundedCornerShape(8.dp), color = badgeBg) {
          Text(
            text = statusLabel,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = badgeText,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
          )
        }
      }
      Text(
        text = "ID: ${item.entityId} • ${formatDateTime(item.createdAtMillis)}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      if (!item.lastError.isNullOrBlank()) {
        Text(
          text = "Último error (intento #${item.retryCount}): ${item.lastError}",
          style = MaterialTheme.typography.bodySmall,
          color = financeColors.expenseAccent,
        )
      }
    }
  }
}

private fun formatDateTime(millis: Long): String {
  val sdf = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
  return sdf.format(Date(millis))
}
