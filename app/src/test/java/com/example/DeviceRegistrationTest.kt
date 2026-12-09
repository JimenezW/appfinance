package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.DatabaseSeeder
import com.example.data.local.DeviceStatus
import com.example.data.local.SyncSettingsEntity
import com.example.data.local.TransactionTypes
import com.example.data.repository.FinanceRepository
import com.example.data.security.DeviceAuthContext
import com.example.data.sync.DeviceApiException
import com.example.data.sync.DeviceHardwareInfo
import com.example.data.sync.DeviceRegistrationApi
import com.example.data.sync.SyncManager
import com.example.data.sync.SyncPhase
import com.example.data.sync.SyncTransport
import com.example.data.sync.SyncTransportResult
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DeviceRegistrationTest {
  private lateinit var db: AppDatabase
  private lateinit var repository: FinanceRepository

  private val sampleHardware =
    DeviceHardwareInfo(
      manufacturer = "Samsung",
      model = "SM-S921B",
      osPlatform = "ANDROID",
      osVersion = "15",
      appVersion = "1.5.0",
    )

  @Before
  fun setup() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    db =
      Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    DatabaseSeeder.seedIfEmpty(db.financeDao())
    repository = FinanceRepository(db.financeDao())
    repository.ensureSeeded()
    db.financeDao().upsertSyncSettings(
      SyncSettingsEntity(
        deviceId = "8f3c2d10-1111-4222-8333-444455556666",
        apiEndpointUrl = "https://api.example.com",
        autoSyncOnWifi = true,
        deviceLabel = "Galaxy S24",
      )
    )
  }

  @After
  fun tearDown() {
    db.close()
  }

  // -----------------------------------------------------------------------------------------------
  // 1. OpenAPI 3.1 contract tests for DeviceRegistrationApi
  // -----------------------------------------------------------------------------------------------

  @Test
  fun registerPayload_matchesOpenApiSchemaWithoutAdditionalProperties() {
    val allowedKeys =
      setOf(
        "deviceLabel",
        "manufacturer",
        "model",
        "osPlatform",
        "osVersion",
        "appVersion",
        "recoveryAlias",
      )
    val json =
      JSONObject(
        DeviceRegistrationApi.buildRegisterPayload(
          deviceLabel = "  " + "A".repeat(150),
          recoveryAlias = "  usuario@correo.com  ",
          hardware =
            DeviceHardwareInfo(
              manufacturer = "M".repeat(120),
              model = "X".repeat(150),
              osPlatform = "",
              osVersion = "15.1",
              appVersion = "1.5.0",
            ),
        )
      )

    assertTrue(allowedKeys.containsAll(json.keys().asSequence().toSet()))
    assertEquals(120, json.getString("deviceLabel").length)
    assertEquals(80, json.getString("manufacturer").length)
    assertEquals(120, json.getString("model").length)
    assertEquals("ANDROID", json.getString("osPlatform"))
    assertEquals("usuario@correo.com", json.getString("recoveryAlias"))
  }

  @Test
  fun recoverPayload_matchesOpenApiSchemaAndIncludesRequiredBooleans() {
    val allowedKeys =
      setOf(
        "recoveryAlias",
        "recoveryCode",
        "deviceLabel",
        "manufacturer",
        "model",
        "osPlatform",
        "osVersion",
        "appVersion",
        "revokePreviousDevices",
      )
    val json =
      JSONObject(
        DeviceRegistrationApi.buildRecoverPayload(
          recoveryAlias = "usuario@correo.com",
          recoveryCode = "ABCD-EFGH-1234-5678",
          deviceLabel = "Pixel 9 Nuevo",
          hardware =
            DeviceHardwareInfo(
              manufacturer = null,
              model = "",
              osPlatform = "ANDROID",
              osVersion = null,
              appVersion = "1.5.0",
            ),
          revokePreviousDevices = false,
        )
      )

    assertTrue(allowedKeys.containsAll(json.keys().asSequence().toSet()))
    assertFalse(json.has("manufacturer"))
    assertFalse(json.has("model"))
    assertFalse(json.has("osVersion"))
    assertEquals("ANDROID", json.getString("osPlatform"))
    assertFalse(json.getBoolean("revokePreviousDevices"))
  }

  @Test
  fun validators_enforceSchemaMinAndMaxLengths() {
    assertNotNull(DeviceRegistrationApi.validateDeviceLabel("   "))
    assertNotNull(DeviceRegistrationApi.validateDeviceLabel("a".repeat(121)))
    assertNull(DeviceRegistrationApi.validateDeviceLabel("Pixel 9"))

    assertNotNull(DeviceRegistrationApi.validateRecoveryAlias("ab"))
    assertNotNull(DeviceRegistrationApi.validateRecoveryAlias("a".repeat(181)))
    assertNull(DeviceRegistrationApi.validateRecoveryAlias("usuario@correo.com"))

    assertNotNull(DeviceRegistrationApi.validateRecoveryCode("1234567"))
    assertNotNull(DeviceRegistrationApi.validateRecoveryCode("a".repeat(65)))
    assertNull(DeviceRegistrationApi.validateRecoveryCode("ABCD-EFGH-1234-5678"))
  }

  @Test
  fun parsers_decodeRegister201And200_deviceMeWithNullableOwner_andRecoverCounts() {
    val reg201 =
      DeviceRegistrationApi.parseRegisterResponse(
        """
        {
          "success": true,
          "data": {
            "deviceId": "8f3c2d10-1111-4222-8333-444455556666",
            "ownerId": "2a91b4c0-1111-4222-8333-444455556666",
            "status": "ACTIVE",
            "enrolledAt": "2026-12-04T06:00:00.000Z",
            "recoveryCode": "ABCD-EFGH-1234-5678"
          },
          "meta": {"timestamp": "2026-12-04T06:00:00.000Z"}
        }
        """.trimIndent()
      )
    assertEquals(DeviceStatus.ACTIVE, reg201.status)
    assertEquals("ABCD-EFGH-1234-5678", reg201.recoveryCode)
    assertNotNull(reg201.enrolledAtMillis)

    val reg200 =
      DeviceRegistrationApi.parseRegisterResponse(
        """
        {
          "success": true,
          "data": {
            "deviceId": "8f3c2d10-1111-4222-8333-444455556666",
            "ownerId": "2a91b4c0-1111-4222-8333-444455556666",
            "status": "ACTIVE",
            "enrolledAt": "2026-12-04T06:00:00Z"
          },
          "meta": {"timestamp": "2026-12-04T06:00:00Z"}
        }
        """.trimIndent()
      )
    assertNull(reg200.recoveryCode)
    assertNotNull(reg200.enrolledAtMillis)

    val meProfile =
      DeviceRegistrationApi.parseDeviceMeResponse(
        """
        {
          "success": true,
          "data": {
            "deviceId": "8f3c2d10-1111-4222-8333-444455556666",
            "ownerId": null,
            "deviceLabel": "Galaxy S24",
            "manufacturer": null,
            "model": null,
            "osPlatform": "ANDROID",
            "osVersion": "15",
            "appVersion": "1.5.0",
            "status": "ACTIVE",
            "enrolledAt": "2026-12-04T06:00:00.000Z",
            "lastSeenAt": "2026-12-04T06:15:00.000Z",
            "hasRecoveryConfigured": false
          },
          "meta": {"timestamp": "2026-12-04T06:15:00.000Z"}
        }
        """.trimIndent()
      )
    assertNull(meProfile.ownerId)
    assertFalse(meProfile.hasRecoveryConfigured)
    assertEquals("Galaxy S24", meProfile.deviceLabel)

    val rec =
      DeviceRegistrationApi.parseRecoverResponse(
        """
        {
          "success": true,
          "data": {
            "deviceId": "9f3c2d10-1111-4222-8333-444455556666",
            "ownerId": "2a91b4c0-1111-4222-8333-444455556666",
            "status": "ACTIVE",
            "enrolledAt": "2026-12-04T07:00:00.000Z",
            "recoveredFromDeviceIds": ["8f3c2d10-1111-4222-8333-444455556666"],
            "revokedPreviousDeviceIds": ["8f3c2d10-1111-4222-8333-444455556666"],
            "migratedCounts": {
              "transactions": 12,
              "budgets": 2,
              "budgetItems": 5,
              "budgetAlerts": 1,
              "bankStatementUploads": 1,
              "bankStatementEntries": 8,
              "bankMovementRules": 3
            }
          },
          "meta": {"timestamp": "2026-12-04T07:00:00.000Z"}
        }
        """.trimIndent()
      )
    assertEquals(12, rec.migratedTransactions)
    assertEquals(1, rec.revokedPreviousDeviceIds.size)
  }

  // -----------------------------------------------------------------------------------------------
  // 2. SyncManager register / devices/me / recover flow tests
  // -----------------------------------------------------------------------------------------------

  @Test
  fun registerDevice_201_persistsOwnerAndClearsTokenWithoutSavingRecoveryCode() = runTest {
    var capturedUrl: String? = null
    var capturedAuth: DeviceAuthContext? = null
    var capturedPayload: String? = null

    val fakeTransport =
      object : SyncTransport {
        override suspend fun postJson(
          endpointUrl: String,
          jsonPayload: String,
          authContext: DeviceAuthContext,
          idempotencyKey: String?,
        ): SyncTransportResult {
          capturedUrl = endpointUrl
          capturedAuth = authContext
          capturedPayload = jsonPayload
          return SyncTransportResult.Success(
            httpCode = 201,
            responseBody =
              """
              {
                "success": true,
                "data": {
                  "deviceId": "${authContext.deviceId}",
                  "ownerId": "2a91b4c0-1111-4222-8333-444455556666",
                  "status": "ACTIVE",
                  "enrolledAt": "2026-12-04T06:00:00.000Z",
                  "recoveryCode": "SECRET-CODE-9999"
                },
                "meta": {"timestamp": "2026-12-04T06:00:00.000Z"}
              }
              """.trimIndent(),
          )
        }

        override suspend fun getJson(
          endpointUrl: String,
          authContext: DeviceAuthContext,
        ): SyncTransportResult = error("Unexpected GET $endpointUrl")
      }

    val manager = SyncManager(dao = db.financeDao(), transport = fakeTransport, clockMillis = { 1_796_000_000_000L })
    val res =
      manager.registerDevice(
        deviceLabel = "Galaxy S24 Personal",
        recoveryAlias = "usuario@correo.com",
        enrollmentToken = "one-time-enroll-token",
        hardware = sampleHardware,
      )

    assertTrue(res.isSuccess)
    val reg = res.getOrThrow()
    assertEquals("SECRET-CODE-9999", reg.recoveryCode)
    assertEquals("https://api.example.com/api/v1/devices/register", capturedUrl)
    assertFalse(capturedAuth!!.isEnrolled)
    assertEquals("one-time-enroll-token", capturedAuth!!.enrollmentToken)
    assertEquals("Galaxy S24 Personal", JSONObject(capturedPayload!!).getString("deviceLabel"))

    val saved = db.financeDao().getSyncSettingsOnce()!!
    assertTrue(saved.isDeviceEnrolled)
    assertFalse(saved.isDeviceRevoked)
    assertEquals(DeviceStatus.ACTIVE, saved.deviceStatus)
    assertEquals("2a91b4c0-1111-4222-8333-444455556666", saved.ownerId)
    assertEquals("usuario@correo.com", saved.recoveryAlias)
    assertTrue(saved.hasRecoveryConfigured)
    assertEquals("", saved.enrollmentToken)
    assertFalse(saved.lastSyncMessage.orEmpty().contains("SECRET-CODE-9999"))
  }

  @Test
  fun registerDevice_handles409_403InvalidToken_andPendingApproval() = runTest {
    var mode = "409"
    val fakeTransport =
      object : SyncTransport {
        override suspend fun postJson(
          endpointUrl: String,
          jsonPayload: String,
          authContext: DeviceAuthContext,
          idempotencyKey: String?,
        ): SyncTransportResult =
          when (mode) {
            "409" ->
              SyncTransportResult.Failure(
                httpCode = 409,
                errorCode = "RECOVERY_ALIAS_EXISTS",
                message = "El alias ya existe",
              )
            "403" ->
              SyncTransportResult.Failure(
                httpCode = 403,
                errorCode = "INVALID_ENROLLMENT_TOKEN",
                message = "Token inválido",
              )
            else ->
              SyncTransportResult.Success(
                httpCode = 201,
                responseBody =
                  """
                  {
                    "success": true,
                    "data": {
                      "deviceId": "${authContext.deviceId}",
                      "ownerId": "2a91b4c0-1111-4222-8333-444455556666",
                      "status": "PENDING_APPROVAL",
                      "enrolledAt": "2026-12-04T06:00:00.000Z",
                      "recoveryCode": "PEND-CODE-1234"
                    },
                    "meta": {"timestamp": "2026-12-04T06:00:00.000Z"}
                  }
                  """.trimIndent(),
              )
          }

        override suspend fun getJson(
          endpointUrl: String,
          authContext: DeviceAuthContext,
        ): SyncTransportResult = error("Unexpected GET")
      }

    val manager = SyncManager(dao = db.financeDao(), transport = fakeTransport)

    val conflict =
      manager.registerDevice("Galaxy S24", "usuario@correo.com", "tok", sampleHardware)
    assertTrue(conflict.isFailure)
    val ex409 = conflict.exceptionOrNull() as DeviceApiException
    assertEquals(409, ex409.httpCode)
    assertTrue(ex409.message!!.contains("Recuperar mis datos"))

    mode = "403"
    val badToken =
      manager.registerDevice("Galaxy S24", "usuario@correo.com", "wrong-tok", sampleHardware)
    assertTrue(badToken.isFailure)
    val ex403 = badToken.exceptionOrNull() as DeviceApiException
    assertEquals(403, ex403.httpCode)
    assertEquals("INVALID_ENROLLMENT_TOKEN", ex403.errorCode)

    mode = "PENDING"
    val pending =
      manager.registerDevice("Galaxy S24", "usuario@correo.com", "valid-tok", sampleHardware)
    assertTrue(pending.isSuccess)
    val settings = db.financeDao().getSyncSettingsOnce()!!
    assertEquals(DeviceStatus.PENDING_APPROVAL, settings.deviceStatus)
    assertFalse(settings.isDeviceEnrolled)
    assertFalse(settings.isDeviceRevoked)
    assertTrue(settings.hasRecoveryConfigured)
  }

  @Test
  fun refreshDeviceStatus_handles200Active_200Revoked_and404() = runTest {
    var mode = "ACTIVE"
    var capturedUrl: String? = null
    var capturedAuth: DeviceAuthContext? = null

    val fakeTransport =
      object : SyncTransport {
        override suspend fun postJson(
          endpointUrl: String,
          jsonPayload: String,
          authContext: DeviceAuthContext,
          idempotencyKey: String?,
        ): SyncTransportResult = error("Unexpected POST")

        override suspend fun getJson(
          endpointUrl: String,
          authContext: DeviceAuthContext,
        ): SyncTransportResult {
          capturedUrl = endpointUrl
          capturedAuth = authContext
          return when (mode) {
            "ACTIVE" ->
              SyncTransportResult.Success(
                httpCode = 200,
                responseBody =
                  """
                  {
                    "success": true,
                    "data": {
                      "deviceId": "${authContext.deviceId}",
                      "ownerId": "2a91b4c0-1111-4222-8333-444455556666",
                      "deviceLabel": "Galaxy S24 Actualizado",
                      "manufacturer": "Samsung",
                      "model": "SM-S921B",
                      "osPlatform": "ANDROID",
                      "osVersion": "15",
                      "appVersion": "1.5.0",
                      "status": "ACTIVE",
                      "enrolledAt": "2026-12-04T06:00:00.000Z",
                      "lastSeenAt": "2026-12-04T06:15:00.000Z",
                      "hasRecoveryConfigured": true
                    },
                    "meta": {"timestamp": "2026-12-04T06:15:00.000Z"}
                  }
                  """.trimIndent(),
              )
            "REVOKED" ->
              SyncTransportResult.Success(
                httpCode = 200,
                responseBody =
                  """
                  {
                    "success": true,
                    "data": {
                      "deviceId": "${authContext.deviceId}",
                      "ownerId": "2a91b4c0-1111-4222-8333-444455556666",
                      "deviceLabel": "Galaxy S24 Actualizado",
                      "manufacturer": "Samsung",
                      "model": "SM-S921B",
                      "osPlatform": "ANDROID",
                      "osVersion": "15",
                      "appVersion": "1.5.0",
                      "status": "REVOKED",
                      "enrolledAt": "2026-12-04T06:00:00.000Z",
                      "lastSeenAt": "2026-12-04T06:20:00.000Z",
                      "hasRecoveryConfigured": true
                    },
                    "meta": {"timestamp": "2026-12-04T06:20:00.000Z"}
                  }
                  """.trimIndent(),
              )
            else ->
              SyncTransportResult.Failure(
                httpCode = 404,
                errorCode = "DEVICE_NOT_FOUND",
                message = "Not found",
              )
          }
        }
      }

    val manager = SyncManager(dao = db.financeDao(), transport = fakeTransport)

    val activeRes = manager.refreshDeviceStatus()
    assertTrue(activeRes.isSuccess)
    assertEquals("https://api.example.com/api/v1/devices/me", capturedUrl)
    // Must sign with isEnrolled=true so /devices/me never sends TOFU headers
    assertTrue(capturedAuth!!.isEnrolled)
    var settings = db.financeDao().getSyncSettingsOnce()!!
    assertTrue(settings.isDeviceEnrolled)
    assertTrue(settings.hasRecoveryConfigured)
    assertEquals("Galaxy S24 Actualizado", settings.deviceLabel)

    mode = "REVOKED"
    val revokedRes = manager.refreshDeviceStatus()
    assertTrue(revokedRes.isSuccess)
    assertEquals(SyncPhase.REVOKED, manager.runtimeStatus.value.phase)
    settings = db.financeDao().getSyncSettingsOnce()!!
    assertTrue(settings.isDeviceRevoked)
    assertFalse(settings.isDeviceEnrolled)
    assertFalse(settings.autoSyncOnWifi)
    assertEquals(DeviceStatus.REVOKED, settings.deviceStatus)

    mode = "404"
    val notFoundRes = manager.refreshDeviceStatus()
    assertTrue(notFoundRes.isFailure)
    assertEquals(404, (notFoundRes.exceptionOrNull() as DeviceApiException).httpCode)
    settings = db.financeDao().getSyncSettingsOnce()!!
    assertFalse(settings.isDeviceEnrolled)
    assertFalse(settings.isDeviceRevoked)
    assertFalse(settings.hasRecoveryConfigured)
    assertEquals(DeviceStatus.UNREGISTERED, settings.deviceStatus)
  }

  @Test
  fun recoverDevice_200_rotatesRevokedDeviceId_runsFullPullAndRestoresTransactions() = runTest {
    val oldRevokedDeviceId = "11111111-1111-4111-8111-111111111111"
    db.financeDao().upsertSyncSettings(
      SyncSettingsEntity(
        deviceId = oldRevokedDeviceId,
        apiEndpointUrl = "https://api.example.com",
        isDeviceEnrolled = false,
        isDeviceRevoked = true,
        deviceStatus = DeviceStatus.REVOKED,
        autoSyncOnWifi = false,
        deviceLabel = "Viejo",
      )
    )

    val cls = repository.classifications.first().first { TransactionTypes.isExpense(it.typeId) }
    val det = repository.details.first().first { it.classificationId == cls.id }
    val acc = repository.accounts.first().first()

    val calledUrls = mutableListOf<String>()
    var recoverAuth: DeviceAuthContext? = null

    val fakeTransport =
      object : SyncTransport {
        override suspend fun postJson(
          endpointUrl: String,
          jsonPayload: String,
          authContext: DeviceAuthContext,
          idempotencyKey: String?,
        ): SyncTransportResult {
          calledUrls.add("POST $endpointUrl")
          recoverAuth = authContext
          return SyncTransportResult.Success(
            httpCode = 200,
            responseBody =
              """
              {
                "success": true,
                "data": {
                  "deviceId": "${authContext.deviceId}",
                  "ownerId": "2a91b4c0-1111-4222-8333-444455556666",
                  "status": "ACTIVE",
                  "enrolledAt": "2026-12-08T01:00:00.000Z",
                  "recoveredFromDeviceIds": ["$oldRevokedDeviceId"],
                  "revokedPreviousDeviceIds": ["$oldRevokedDeviceId"],
                  "migratedCounts": {
                    "transactions": 1,
                    "budgets": 0,
                    "budgetItems": 0,
                    "budgetAlerts": 0,
                    "bankStatementUploads": 0,
                    "bankStatementEntries": 0,
                    "bankMovementRules": 0
                  }
                },
                "meta": {"timestamp": "2026-12-08T01:00:00.000Z"}
              }
              """.trimIndent(),
          )
        }

        override suspend fun getJson(
          endpointUrl: String,
          authContext: DeviceAuthContext,
        ): SyncTransportResult {
          calledUrls.add("GET $endpointUrl")
          return SyncTransportResult.Success(
            httpCode = 200,
            responseBody =
              """
              {
                "success": true,
                "data": {
                  "sinceMillis": 0,
                  "serverTimestampMillis": 1796100000000,
                  "changes": {
                    "transactions": [
                      {
                        "id": "e5ceb67e-987a-5ed9-9b80-62a842a8e4c4",
                        "operationEpochDay": 20775,
                        "operationDate": "18/11/2026",
                        "fiscalPeriodKey": "2026-12",
                        "fiscalPeriodLabel": "dic 2026",
                        "typeId": "${cls.typeId}",
                        "classificationId": "${cls.id}",
                        "detailId": "${det.id}",
                        "accountId": "${acc.id}",
                        "merchantName": "Mercado",
                        "amountCents": 45000,
                        "note": "Recuperado",
                        "default": false,
                        "updatedAtMillis": 1796099000000
                      }
                    ]
                  }
                }
              }
              """.trimIndent(),
          )
        }
      }

    val manager = SyncManager(dao = db.financeDao(), transport = fakeTransport)
    val res =
      manager.recoverDevice(
        recoveryAlias = "usuario@correo.com",
        recoveryCode = "ABCD-EFGH-1234-5678",
        deviceLabel = "Pixel 9 Nuevo",
        revokePreviousDevices = true,
        hardware = sampleHardware,
      )

    assertTrue(res.isSuccess)
    val outcome = res.getOrThrow()
    assertEquals(1, outcome.recovery.migratedTransactions)
    assertEquals(SyncPhase.SYNCED, outcome.pullStatus.phase)
    assertEquals(1, outcome.pullStatus.lastPulledCount)
    assertEquals(
      listOf(
        "POST https://api.example.com/api/v1/devices/recover",
        "GET https://api.example.com/api/v1/sync/changes?since=0",
      ),
      calledUrls,
    )
    assertNotEquals(oldRevokedDeviceId, recoverAuth!!.deviceId)
    assertNotNull(UUID.fromString(recoverAuth!!.deviceId))
    assertFalse(recoverAuth!!.isEnrolled)

    val saved = db.financeDao().getSyncSettingsOnce()!!
    assertEquals(recoverAuth!!.deviceId, saved.deviceId)
    assertTrue(saved.isDeviceEnrolled)
    assertFalse(saved.isDeviceRevoked)
    assertTrue(saved.autoSyncOnWifi)
    assertEquals(DeviceStatus.ACTIVE, saved.deviceStatus)
    assertEquals("usuario@correo.com", saved.recoveryAlias)
    assertEquals(1796100000000L, saved.lastSyncServerMillis)

    val restoredTxs = repository.transactions.first()
    assertEquals(1, restoredTxs.size)
    assertEquals("Mercado", restoredTxs.first().merchantName)
    assertEquals(45000L, restoredTxs.first().amountCents)
  }

  @Test
  fun recoverDevice_401And429_failWithoutCallingPull() = runTest {
    var mode = "401"
    var getCalls = 0
    val fakeTransport =
      object : SyncTransport {
        override suspend fun postJson(
          endpointUrl: String,
          jsonPayload: String,
          authContext: DeviceAuthContext,
          idempotencyKey: String?,
        ): SyncTransportResult =
          if (mode == "401") {
            SyncTransportResult.Failure(
              httpCode = 401,
              errorCode = "INVALID_RECOVERY_CREDENTIALS",
              message = "Invalid recovery credentials",
            )
          } else {
            SyncTransportResult.Failure(
              httpCode = 429,
              errorCode = "RATE_LIMIT_EXCEEDED",
              message = "Too many attempts",
            )
          }

        override suspend fun getJson(
          endpointUrl: String,
          authContext: DeviceAuthContext,
        ): SyncTransportResult {
          getCalls++
          return SyncTransportResult.Success(200, "{}")
        }
      }

    val manager = SyncManager(dao = db.financeDao(), transport = fakeTransport)

    val res401 =
      manager.recoverDevice(
        recoveryAlias = "usuario@correo.com",
        recoveryCode = "WRONG-CODE-1234",
        deviceLabel = "Pixel 9",
        revokePreviousDevices = true,
        hardware = sampleHardware,
      )
    assertTrue(res401.isFailure)
    assertEquals(401, (res401.exceptionOrNull() as DeviceApiException).httpCode)

    mode = "429"
    val res429 =
      manager.recoverDevice(
        recoveryAlias = "usuario@correo.com",
        recoveryCode = "ABCD-EFGH-1234-5678",
        deviceLabel = "Pixel 9",
        revokePreviousDevices = true,
        hardware = sampleHardware,
      )
    assertTrue(res429.isFailure)
    assertEquals(429, (res429.exceptionOrNull() as DeviceApiException).httpCode)
    assertEquals(0, getCalls)
  }
}
