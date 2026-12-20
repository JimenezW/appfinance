package com.example.data.sync

import com.example.data.security.AndroidKeyStoreDeviceSigner
import com.example.data.security.DeviceAuthContext
import com.example.data.security.DeviceSignatureInterceptor
import com.example.data.security.DeviceSigner
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

sealed interface SyncTransportResult {
  data class Success(val httpCode: Int, val responseBody: String) : SyncTransportResult

  data class Failure(
    val httpCode: Int? = null,
    val errorCode: String? = null,
    val message: String,
  ) : SyncTransportResult
}

sealed interface BinaryDownloadResult {
  data class Success(
    val httpCode: Int,
    val bytes: ByteArray,
    val fileName: String,
    val sha256: String? = null,
    val pages: Int? = null,
  ) : BinaryDownloadResult

  data class Failure(
    val httpCode: Int? = null,
    val errorCode: String? = null,
    val message: String,
  ) : BinaryDownloadResult
}

interface SyncTransport {
  suspend fun postJson(
    endpointUrl: String,
    jsonPayload: String,
    authContext: DeviceAuthContext,
    idempotencyKey: String? = null,
  ): SyncTransportResult

  suspend fun getJson(
    endpointUrl: String,
    authContext: DeviceAuthContext,
  ): SyncTransportResult

  suspend fun getBinary(
    endpointUrl: String,
    acceptMimeType: String = "application/pdf",
    authContext: DeviceAuthContext,
  ): BinaryDownloadResult =
    BinaryDownloadResult.Failure(message = "Descarga binaria no implementada en este transporte")

  suspend fun putJson(
    endpointUrl: String,
    jsonPayload: String,
    authContext: DeviceAuthContext,
  ): SyncTransportResult =
    SyncTransportResult.Failure(message = "PUT no implementado en este transporte")

  suspend fun deleteJson(
    endpointUrl: String,
    authContext: DeviceAuthContext,
  ): SyncTransportResult =
    SyncTransportResult.Failure(message = "DELETE no implementado en este transporte")

  suspend fun postMultipart(
    endpointUrl: String,
    fileFieldName: String,
    fileName: String,
    fileMimeType: String,
    fileBytes: ByteArray,
    formFields: Map<String, String>,
    authContext: DeviceAuthContext,
  ): SyncTransportResult =
    SyncTransportResult.Failure(message = "Subida multipart no implementada en este transporte")
}

object SyncUrlHelper {
  fun normalizeBaseUrl(rawUrl: String): String {
    var trimmed = rawUrl.trim().trimEnd('/')
    val suffixes = listOf("/api/v1/sync/batch", "/api/v1/sync/changes", "/api/v1")
    for (suffix in suffixes) {
      if (trimmed.endsWith(suffix, ignoreCase = true)) {
        trimmed = trimmed.removeSuffix(suffix).trimEnd('/')
      }
    }
    return trimmed
  }

  fun syncBatchUrl(rawUrl: String): String = "${normalizeBaseUrl(rawUrl)}/api/v1/sync/batch"

  fun syncChangesUrl(rawUrl: String, sinceMillis: Long): String =
    "${normalizeBaseUrl(rawUrl)}/api/v1/sync/changes?since=$sinceMillis"

  fun adminConfigUrl(rawUrl: String): String =
    "${normalizeBaseUrl(rawUrl)}/api/v1/catalogs/admin-config"

  fun financialReportPdfUrl(
    rawUrl: String,
    periodKey: String,
    includeBudgetSuggestions: Boolean = true,
    includeTransactions: Boolean = true,
  ): String =
    "${normalizeBaseUrl(rawUrl)}/api/v1/reports/financial.pdf?periodKey=$periodKey&includeBudgetSuggestions=$includeBudgetSuggestions&includeTransactions=$includeTransactions"

  fun budgetPeriodUrl(rawUrl: String, fiscalPeriodKey: String): String =
    "${normalizeBaseUrl(rawUrl)}/api/v1/budgets/$fiscalPeriodKey"

  fun budgetCloneUrl(rawUrl: String, fiscalPeriodKey: String): String =
    "${normalizeBaseUrl(rawUrl)}/api/v1/budgets/$fiscalPeriodKey/clone"

  fun budgetSuggestionsUrl(
    rawUrl: String,
    referencePeriodKey: String,
    lookbackPeriods: Int = 3,
  ): String =
    "${normalizeBaseUrl(rawUrl)}/api/v1/budgets/suggestions?lookbackPeriods=$lookbackPeriods&referencePeriodKey=$referencePeriodKey"

  fun budgetHistoryUrl(
    rawUrl: String,
    endPeriodKey: String,
    months: Int = 6,
  ): String =
    "${normalizeBaseUrl(rawUrl)}/api/v1/budgets/history?months=$months&endPeriodKey=$endPeriodKey"

  fun bankStatementsParsersUrl(rawUrl: String): String =
    "${normalizeBaseUrl(rawUrl)}/api/v1/bank-statements/parsers"

  fun bankStatementsListUrl(rawUrl: String, fiscalPeriodKey: String? = null): String {
    val base = "${normalizeBaseUrl(rawUrl)}/api/v1/bank-statements"
    val cleanPeriod = fiscalPeriodKey?.trim().orEmpty()
    return if (cleanPeriod.isNotEmpty()) "$base?fiscalPeriodKey=$cleanPeriod" else base
  }

  fun bankStatementsUploadUrl(rawUrl: String): String =
    "${normalizeBaseUrl(rawUrl)}/api/v1/bank-statements/upload"

  fun scheduledRulesUrl(rawUrl: String, syncDue: Boolean = false): String {
    val base = "${normalizeBaseUrl(rawUrl)}/api/v1/scheduled-rules"
    return if (syncDue) "$base?syncDue=true" else base
  }

  fun creditPlansUrl(rawUrl: String, syncDue: Boolean = false): String {
    val base = "${normalizeBaseUrl(rawUrl)}/api/v1/credit-plans"
    return if (syncDue) "$base?syncDue=true" else base
  }

  fun cancelCreditPlanUrl(rawUrl: String, planId: String): String =
    "${normalizeBaseUrl(rawUrl)}/api/v1/credit-plans/$planId/cancel"

  fun reconcileAccountUrl(rawUrl: String, accountId: String): String =
    "${normalizeBaseUrl(rawUrl)}/api/v1/accounts/$accountId/reconcile"

  fun explainReconciliationUrl(rawUrl: String, reconciliationId: String): String =
    "${normalizeBaseUrl(rawUrl)}/api/v1/reconciliations/$reconciliationId/explain"

  fun deleteReconciliationUrl(rawUrl: String, reconciliationId: String): String =
    "${normalizeBaseUrl(rawUrl)}/api/v1/reconciliations/$reconciliationId"

  fun analyticsSummaryUrl(rawUrl: String, periodKey: String? = null): String {
    val base = "${normalizeBaseUrl(rawUrl)}/api/v1/analytics/summary"
    val clean = periodKey?.trim().orEmpty()
    return if (clean.isNotEmpty()) "$base?periodKey=$clean" else base
  }

  fun deviceRegisterUrl(rawUrl: String): String =
    "${normalizeBaseUrl(rawUrl)}/api/v1/devices/register"

  fun deviceMeUrl(rawUrl: String): String = "${normalizeBaseUrl(rawUrl)}/api/v1/devices/me"

  fun deviceRecoverUrl(rawUrl: String): String =
    "${normalizeBaseUrl(rawUrl)}/api/v1/devices/recover"
}

class OkHttpSyncTransport(
  private val signer: DeviceSigner = AndroidKeyStoreDeviceSigner(),
  private val baseClient: OkHttpClient =
    OkHttpClient.Builder()
      .connectTimeout(45, TimeUnit.SECONDS)
      .readTimeout(60, TimeUnit.SECONDS)
      .writeTimeout(45, TimeUnit.SECONDS)
      .build(),
) : SyncTransport {

  private fun clientFor(authContext: DeviceAuthContext): OkHttpClient {
    return baseClient
      .newBuilder()
      .addInterceptor(
        DeviceSignatureInterceptor(
          signer = signer,
          authContextProvider = { authContext },
        )
      )
      .build()
  }

  override suspend fun postJson(
    endpointUrl: String,
    jsonPayload: String,
    authContext: DeviceAuthContext,
    idempotencyKey: String?,
  ): SyncTransportResult =
    withContext(Dispatchers.IO) {
      val trimmedUrl = endpointUrl.trim()
      if (!trimmedUrl.startsWith("http://") && !trimmedUrl.startsWith("https://")) {
        return@withContext SyncTransportResult.Failure(
          message = "La URL del API debe iniciar con http:// o https://"
        )
      }

      val mediaType = "application/json; charset=utf-8".toMediaType()
      val requestBuilder =
        Request.Builder()
          .url(trimmedUrl)
          .post(jsonPayload.toRequestBody(mediaType))
          .header("Accept", "application/json")
          .header("Content-Type", "application/json; charset=utf-8")
          .header("X-Client-App", "MisFinanzas-Android")
          .header("X-Schema-Version", ApiJsonBuilder.SCHEMA_VERSION)

      if (!idempotencyKey.isNullOrBlank()) {
        requestBuilder.header(DeviceSignatureInterceptor.HEADER_IDEMPOTENCY_KEY, idempotencyKey)
      }

      executeSigned(clientFor(authContext), requestBuilder.build())
    }

  override suspend fun getJson(
    endpointUrl: String,
    authContext: DeviceAuthContext,
  ): SyncTransportResult =
    withContext(Dispatchers.IO) {
      val trimmedUrl = endpointUrl.trim()
      if (!trimmedUrl.startsWith("http://") && !trimmedUrl.startsWith("https://")) {
        return@withContext SyncTransportResult.Failure(
          message = "La URL del API debe iniciar con http:// o https://"
        )
      }

      val request =
        Request.Builder()
          .url(trimmedUrl)
          .get()
          .header("Accept", "application/json")
          .header("X-Client-App", "MisFinanzas-Android")
          .header("X-Schema-Version", ApiJsonBuilder.SCHEMA_VERSION)
          .build()

      executeSigned(clientFor(authContext), request)
    }

  override suspend fun getBinary(
    endpointUrl: String,
    acceptMimeType: String,
    authContext: DeviceAuthContext,
  ): BinaryDownloadResult =
    withContext(Dispatchers.IO) {
      val trimmedUrl = endpointUrl.trim()
      if (!trimmedUrl.startsWith("http://") && !trimmedUrl.startsWith("https://")) {
        return@withContext BinaryDownloadResult.Failure(
          message = "La URL del API debe iniciar con http:// o https://"
        )
      }

      val request =
        Request.Builder()
          .url(trimmedUrl)
          .get()
          .header("Accept", acceptMimeType)
          .header("X-Client-App", "MisFinanzas-Android")
          .header("X-Schema-Version", ApiJsonBuilder.SCHEMA_VERSION)
          .build()

      val downloadClient =
        clientFor(authContext).newBuilder().readTimeout(45, TimeUnit.SECONDS).build()

      try {
        downloadClient.newCall(request).execute().use { response ->
          if (response.isSuccessful) {
            val bytes = response.body?.bytes() ?: ByteArray(0)
            if (bytes.isEmpty()) {
              return@withContext BinaryDownloadResult.Failure(
                httpCode = response.code,
                message = "El servidor devolvió un archivo PDF vacío",
              )
            }
            val fileName =
              parseFileNameFromContentDisposition(response.header("Content-Disposition"))
                ?: "MisFinanzas_EstadoCuenta.pdf"
            val sha256 = response.header("X-Report-Sha256")?.takeIf { it.isNotBlank() }
            val pages = response.header("X-Report-Pages")?.toIntOrNull()
            BinaryDownloadResult.Success(
              httpCode = response.code,
              bytes = bytes,
              fileName = fileName,
              sha256 = sha256,
              pages = pages,
            )
          } else {
            val body = response.body?.string().orEmpty()
            val parsedError = parseBackendError(body)
            BinaryDownloadResult.Failure(
              httpCode = response.code,
              errorCode = parsedError?.first,
              message =
                parsedError?.second
                  ?: "HTTP ${response.code}: ${response.message.ifBlank { "Error del servidor" }}",
            )
          }
        }
      } catch (e: IOException) {
        BinaryDownloadResult.Failure(
          message = "Sin respuesta del API (${e.message ?: "Error de red"})"
        )
      } catch (e: IllegalArgumentException) {
        BinaryDownloadResult.Failure(message = "URL del API inválida: ${e.message}")
      } catch (e: Exception) {
        BinaryDownloadResult.Failure(
          message = "Error al descargar el estado de cuenta: ${e.message ?: "desconocido"}"
        )
      }
    }

  private fun parseFileNameFromContentDisposition(headerValue: String?): String? {
    if (headerValue.isNullOrBlank()) return null
    val match = Regex("""filename="?([^";]+)"?""", RegexOption.IGNORE_CASE).find(headerValue)
    return match?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
  }

  override suspend fun putJson(
    endpointUrl: String,
    jsonPayload: String,
    authContext: DeviceAuthContext,
  ): SyncTransportResult =
    withContext(Dispatchers.IO) {
      val trimmedUrl = endpointUrl.trim()
      if (!trimmedUrl.startsWith("http://") && !trimmedUrl.startsWith("https://")) {
        return@withContext SyncTransportResult.Failure(
          message = "La URL del API debe iniciar con http:// o https://"
        )
      }

      val mediaType = "application/json; charset=utf-8".toMediaType()
      val request =
        Request.Builder()
          .url(trimmedUrl)
          .put(jsonPayload.toRequestBody(mediaType))
          .header("Accept", "application/json")
          .header("Content-Type", "application/json; charset=utf-8")
          .header("X-Client-App", "MisFinanzas-Android")
          .header("X-Schema-Version", ApiJsonBuilder.SCHEMA_VERSION)
          .build()

      executeSigned(clientFor(authContext), request)
    }

  override suspend fun deleteJson(
    endpointUrl: String,
    authContext: DeviceAuthContext,
  ): SyncTransportResult =
    withContext(Dispatchers.IO) {
      val trimmedUrl = endpointUrl.trim()
      if (!trimmedUrl.startsWith("http://") && !trimmedUrl.startsWith("https://")) {
        return@withContext SyncTransportResult.Failure(
          message = "La URL del API debe iniciar con http:// o https://"
        )
      }

      val request =
        Request.Builder()
          .url(trimmedUrl)
          .delete()
          .header("Accept", "application/json")
          .header("X-Client-App", "MisFinanzas-Android")
          .header("X-Schema-Version", ApiJsonBuilder.SCHEMA_VERSION)
          .build()

      executeSigned(clientFor(authContext), request)
    }

  override suspend fun postMultipart(
    endpointUrl: String,
    fileFieldName: String,
    fileName: String,
    fileMimeType: String,
    fileBytes: ByteArray,
    formFields: Map<String, String>,
    authContext: DeviceAuthContext,
  ): SyncTransportResult =
    withContext(Dispatchers.IO) {
      val trimmedUrl = endpointUrl.trim()
      if (!trimmedUrl.startsWith("http://") && !trimmedUrl.startsWith("https://")) {
        return@withContext SyncTransportResult.Failure(
          message = "La URL del API debe iniciar con http:// o https://"
        )
      }

      val multipartBuilder =
        MultipartBody.Builder()
          .setType(MultipartBody.FORM)
          .addFormDataPart(
            fileFieldName,
            fileName,
            fileBytes.toRequestBody(fileMimeType.toMediaType()),
          )
      formFields.forEach { (key, value) ->
        multipartBuilder.addFormDataPart(key, value)
      }

      val request =
        Request.Builder()
          .url(trimmedUrl)
          .post(multipartBuilder.build())
          .header("Accept", "application/json")
          .header("X-Client-App", "MisFinanzas-Android")
          .header("X-Schema-Version", ApiJsonBuilder.SCHEMA_VERSION)
          .build()

      val uploadClient =
        clientFor(authContext)
          .newBuilder()
          .readTimeout(90, TimeUnit.SECONDS)
          .writeTimeout(90, TimeUnit.SECONDS)
          .build()

      executeSigned(uploadClient, request)
    }

  private fun executeSigned(client: OkHttpClient, request: Request): SyncTransportResult {
    return try {
      client.newCall(request).execute().use { response ->
        val body = response.body?.string().orEmpty()
        if (response.isSuccessful) {
          SyncTransportResult.Success(httpCode = response.code, responseBody = body)
        } else {
          val parsedError = parseBackendError(body)
          SyncTransportResult.Failure(
            httpCode = response.code,
            errorCode = parsedError?.first,
            message =
              parsedError?.second
                ?: "HTTP ${response.code}: ${response.message.ifBlank { "Error del servidor" }}",
          )
        }
      }
    } catch (e: IOException) {
      SyncTransportResult.Failure(
        message = "Sin respuesta del API (${e.message ?: "Error de red"})"
      )
    } catch (e: IllegalArgumentException) {
      SyncTransportResult.Failure(message = "URL del API inválida: ${e.message}")
    } catch (e: Exception) {
      SyncTransportResult.Failure(message = "Error de firma/transporte: ${e.message ?: "desconocido"}")
    }
  }

  private fun parseBackendError(body: String): Pair<String?, String?>? {
    if (body.isBlank()) return null
    return runCatching {
        val root = JSONObject(body)
        val err = root.optJSONObject("error") ?: return@runCatching null
        val code = err.optString("code").takeIf { it.isNotBlank() }
        val msg = err.optString("message").takeIf { it.isNotBlank() }
        val detailsArr = err.optJSONArray("details")
        val detailsSummary =
          if (detailsArr != null && detailsArr.length() > 0) {
            buildList {
                val limit = minOf(detailsArr.length(), 4)
                for (i in 0 until limit) {
                  val item = detailsArr.opt(i)
                  when (item) {
                    is JSONObject -> {
                      val path = item.optString("path").ifBlank { item.optString("field") }
                      val dMsg = item.optString("message").ifBlank { item.toString() }
                      add(if (path.isNotBlank()) "$path: $dMsg" else dMsg)
                    }
                    else -> add(item.toString())
                  }
                }
              }
              .joinToString("; ")
          } else null
        val fullMsg =
          when {
            msg != null && !detailsSummary.isNullOrBlank() -> "$msg ($detailsSummary)"
            msg != null -> msg
            !detailsSummary.isNullOrBlank() -> detailsSummary
            else -> null
          }
        code to fullMsg
      }
      .getOrNull()
  }
}
