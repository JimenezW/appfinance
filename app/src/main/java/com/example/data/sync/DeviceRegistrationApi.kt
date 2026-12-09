package com.example.data.sync

import com.example.data.local.DeviceStatus
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

/** Hardware / software metadata sent to POST /api/v1/devices/register and /recover. */
data class DeviceHardwareInfo(
  val manufacturer: String?,
  val model: String?,
  val osPlatform: String = DeviceRegistrationApi.OS_PLATFORM_ANDROID,
  val osVersion: String?,
  val appVersion: String?,
) {
  companion object {
    fun fromBuild(): DeviceHardwareInfo =
      DeviceHardwareInfo(
        manufacturer = android.os.Build.MANUFACTURER,
        model = android.os.Build.MODEL,
        osVersion = android.os.Build.VERSION.RELEASE,
        appVersion = com.example.BuildConfig.VERSION_NAME,
      )
  }
}

/** Response of POST /api/v1/devices/register. recoveryCode is only returned once. */
data class DeviceRegistrationResult(
  val deviceId: String,
  val ownerId: String?,
  val status: String,
  val enrolledAtMillis: Long?,
  val recoveryCode: String?,
)

/** Response of GET /api/v1/devices/me. */
data class DeviceProfile(
  val deviceId: String,
  val ownerId: String?,
  val deviceLabel: String?,
  val manufacturer: String?,
  val model: String?,
  val osPlatform: String?,
  val osVersion: String?,
  val appVersion: String?,
  val status: String,
  val enrolledAtMillis: Long?,
  val lastSeenAtMillis: Long?,
  val hasRecoveryConfigured: Boolean,
)

/** Response of POST /api/v1/devices/recover. */
data class DeviceRecoveryResult(
  val deviceId: String,
  val ownerId: String?,
  val status: String,
  val enrolledAtMillis: Long?,
  val recoveredFromDeviceIds: List<String>,
  val revokedPreviousDeviceIds: List<String>,
  val migratedCounts: Map<String, Int>,
) {
  val migratedTransactions: Int
    get() = migratedCounts["transactions"] ?: 0
}

/** Exception carrying backend HTTP and error code for the `/api/v1/devices` endpoints. */
class DeviceApiException(
  message: String,
  val httpCode: Int? = null,
  val errorCode: String? = null,
) : IllegalStateException(message)

/** Combined outcome of POST /api/v1/devices/recover and the subsequent initial pull. */
data class DeviceRecoveryOutcome(
  val recovery: DeviceRecoveryResult,
  val pullStatus: SyncRuntimeStatus,
)

/**
 * JSON contract helpers for the backFinanceApp `Devices` endpoints (OpenAPI 3.1, schemas with
 * `additionalProperties: false`). Only documented properties are ever emitted.
 */
object DeviceRegistrationApi {
  const val OS_PLATFORM_ANDROID = "ANDROID"

  const val DEVICE_LABEL_MAX = 120
  const val MANUFACTURER_MAX = 80
  const val MODEL_MAX = 120
  const val OS_PLATFORM_MAX = 32
  const val OS_VERSION_MAX = 32
  const val APP_VERSION_MAX = 32
  const val RECOVERY_ALIAS_MIN = 3
  const val RECOVERY_ALIAS_MAX = 180
  const val RECOVERY_CODE_MIN = 8
  const val RECOVERY_CODE_MAX = 64

  /** Returns a user-facing validation error, or null when the input is valid. */
  fun validateDeviceLabel(label: String): String? {
    val clean = label.trim()
    return when {
      clean.isEmpty() -> "Ingresa una etiqueta para el dispositivo."
      clean.length > DEVICE_LABEL_MAX -> "La etiqueta no puede exceder $DEVICE_LABEL_MAX caracteres."
      else -> null
    }
  }

  fun validateRecoveryAlias(alias: String): String? {
    val clean = alias.trim()
    return when {
      clean.length < RECOVERY_ALIAS_MIN ->
        "El alias o correo de recuperación debe tener al menos $RECOVERY_ALIAS_MIN caracteres."
      clean.length > RECOVERY_ALIAS_MAX ->
        "El alias o correo de recuperación no puede exceder $RECOVERY_ALIAS_MAX caracteres."
      else -> null
    }
  }

  fun validateRecoveryCode(code: String): String? {
    val clean = code.trim()
    return when {
      clean.length < RECOVERY_CODE_MIN ->
        "El código de recuperación debe tener al menos $RECOVERY_CODE_MIN caracteres."
      clean.length > RECOVERY_CODE_MAX ->
        "El código de recuperación no puede exceder $RECOVERY_CODE_MAX caracteres."
      else -> null
    }
  }

  fun buildRegisterPayload(
    deviceLabel: String,
    recoveryAlias: String,
    hardware: DeviceHardwareInfo,
  ): String =
    JSONObject()
      .apply {
        put("deviceLabel", deviceLabel.trim().take(DEVICE_LABEL_MAX))
        putHardware(hardware)
        put("recoveryAlias", recoveryAlias.trim().take(RECOVERY_ALIAS_MAX))
      }
      .toString()

  fun buildRecoverPayload(
    recoveryAlias: String,
    recoveryCode: String,
    deviceLabel: String,
    hardware: DeviceHardwareInfo,
    revokePreviousDevices: Boolean,
  ): String =
    JSONObject()
      .apply {
        put("recoveryAlias", recoveryAlias.trim().take(RECOVERY_ALIAS_MAX))
        put("recoveryCode", recoveryCode.trim().take(RECOVERY_CODE_MAX))
        put("deviceLabel", deviceLabel.trim().take(DEVICE_LABEL_MAX))
        putHardware(hardware)
        put("revokePreviousDevices", revokePreviousDevices)
      }
      .toString()

  private fun JSONObject.putHardware(hardware: DeviceHardwareInfo) {
    putIfNotBlank("manufacturer", hardware.manufacturer, MANUFACTURER_MAX)
    putIfNotBlank("model", hardware.model, MODEL_MAX)
    put(
      "osPlatform",
      hardware.osPlatform.trim().ifEmpty { OS_PLATFORM_ANDROID }.take(OS_PLATFORM_MAX),
    )
    putIfNotBlank("osVersion", hardware.osVersion, OS_VERSION_MAX)
    putIfNotBlank("appVersion", hardware.appVersion, APP_VERSION_MAX)
  }

  private fun JSONObject.putIfNotBlank(key: String, value: String?, maxLength: Int) {
    val clean = value?.trim().orEmpty()
    if (clean.isNotEmpty()) put(key, clean.take(maxLength))
  }

  private fun dataObject(body: String): JSONObject {
    val root = JSONObject(body.trim())
    return root.optJSONObject("data") ?: root
  }

  private fun JSONObject.optNullableString(key: String): String? =
    if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

  private fun JSONObject.optStringList(key: String): List<String> {
    val arr: JSONArray = optJSONArray(key) ?: return emptyList()
    return buildList {
      for (i in 0 until arr.length()) {
        arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
      }
    }
  }

  fun parseRegisterResponse(body: String): DeviceRegistrationResult {
    val data = dataObject(body)
    val deviceId = data.optNullableString("deviceId")
      ?: throw IllegalArgumentException("Respuesta de registro sin deviceId")
    return DeviceRegistrationResult(
      deviceId = deviceId,
      ownerId = data.optNullableString("ownerId"),
      status = DeviceStatus.normalize(data.optNullableString("status")),
      enrolledAtMillis = parseIsoMillis(data.optNullableString("enrolledAt")),
      recoveryCode = data.optNullableString("recoveryCode"),
    )
  }

  fun parseDeviceMeResponse(body: String): DeviceProfile {
    val data = dataObject(body)
    val deviceId = data.optNullableString("deviceId")
      ?: throw IllegalArgumentException("Respuesta de /devices/me sin deviceId")
    return DeviceProfile(
      deviceId = deviceId,
      ownerId = data.optNullableString("ownerId"),
      deviceLabel = data.optNullableString("deviceLabel"),
      manufacturer = data.optNullableString("manufacturer"),
      model = data.optNullableString("model"),
      osPlatform = data.optNullableString("osPlatform"),
      osVersion = data.optNullableString("osVersion"),
      appVersion = data.optNullableString("appVersion"),
      status = DeviceStatus.normalize(data.optNullableString("status")),
      enrolledAtMillis = parseIsoMillis(data.optNullableString("enrolledAt")),
      lastSeenAtMillis = parseIsoMillis(data.optNullableString("lastSeenAt")),
      hasRecoveryConfigured = data.optBoolean("hasRecoveryConfigured", false),
    )
  }

  fun parseRecoverResponse(body: String): DeviceRecoveryResult {
    val data = dataObject(body)
    val deviceId = data.optNullableString("deviceId")
      ?: throw IllegalArgumentException("Respuesta de recuperación sin deviceId")
    val countsObj = data.optJSONObject("migratedCounts")
    val counts =
      buildMap {
        if (countsObj != null) {
          val keys = countsObj.keys()
          while (keys.hasNext()) {
            val key = keys.next()
            put(key, countsObj.optInt(key, 0))
          }
        }
      }
    return DeviceRecoveryResult(
      deviceId = deviceId,
      ownerId = data.optNullableString("ownerId"),
      status = DeviceStatus.normalize(data.optNullableString("status")),
      enrolledAtMillis = parseIsoMillis(data.optNullableString("enrolledAt")),
      recoveredFromDeviceIds = data.optStringList("recoveredFromDeviceIds"),
      revokedPreviousDeviceIds = data.optStringList("revokedPreviousDeviceIds"),
      migratedCounts = counts,
    )
  }

  /** Parses ISO-8601 UTC timestamps such as `2026-12-04T06:00:00.000Z` (minSdk 24 safe). */
  fun parseIsoMillis(raw: String?): Long? {
    val value = raw?.trim().orEmpty()
    if (value.isEmpty()) return null
    val patterns = listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")
    for (pattern in patterns) {
      val sdf = SimpleDateFormat(pattern, Locale.US)
      sdf.timeZone = TimeZone.getTimeZone("UTC")
      sdf.isLenient = false
      val parsed = runCatching { sdf.parse(value) }.getOrNull()
      if (parsed != null) return parsed.time
    }
    return null
  }
}
