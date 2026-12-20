package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.DeviceStatus
import com.example.data.local.TransactionTypes
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DatabaseMigrationTest {

  @Test
  fun migration3To4_preservesDataAndRemapsNumericIdsToUuids() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "migration_test_3_4_${System.currentTimeMillis()}.db"

    // 1. Create a real v3 SQLite database matching Room v3 schema
    val helper =
      object : SQLiteOpenHelper(context, dbName, null, 3) {
        override fun onCreate(db: SQLiteDatabase) {
          db.execSQL(
            """
            CREATE TABLE transaction_types (
              id TEXT NOT NULL PRIMARY KEY,
              name TEXT NOT NULL,
              sortOrder INTEGER NOT NULL
            )
            """.trimIndent()
          )
          db.execSQL(
            """
            CREATE TABLE classifications (
              id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
              typeId TEXT NOT NULL,
              name TEXT NOT NULL,
              sortOrder INTEGER NOT NULL,
              isActive INTEGER NOT NULL,
              monthlyBudgetCents INTEGER,
              isPinned INTEGER NOT NULL,
              FOREIGN KEY(typeId) REFERENCES transaction_types(id) ON UPDATE NO ACTION ON DELETE RESTRICT
            )
            """.trimIndent()
          )
          db.execSQL(
            """
            CREATE TABLE detail_items (
              id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
              classificationId INTEGER NOT NULL,
              name TEXT NOT NULL,
              sortOrder INTEGER NOT NULL,
              isActive INTEGER NOT NULL,
              isPinned INTEGER NOT NULL,
              FOREIGN KEY(classificationId) REFERENCES classifications(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent()
          )
          db.execSQL(
            """
            CREATE TABLE accounts (
              id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
              name TEXT NOT NULL,
              shortLabel TEXT NOT NULL,
              balanceCents INTEGER NOT NULL,
              accountKind TEXT NOT NULL,
              sortOrder INTEGER NOT NULL,
              isActive INTEGER NOT NULL,
              isPinned INTEGER NOT NULL
            )
            """.trimIndent()
          )
          db.execSQL(
            """
            CREATE TABLE merchants (
              id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
              name TEXT NOT NULL,
              sortOrder INTEGER NOT NULL,
              isActive INTEGER NOT NULL,
              isPinned INTEGER NOT NULL
            )
            """.trimIndent()
          )
          db.execSQL(
            """
            CREATE TABLE scheduled_rules (
              id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
              title TEXT NOT NULL,
              typeId TEXT NOT NULL,
              classificationId INTEGER NOT NULL,
              detailId INTEGER NOT NULL,
              accountId INTEGER NOT NULL,
              merchantName TEXT,
              amountCents INTEGER NOT NULL,
              dayOfMonth INTEGER NOT NULL,
              isEndOfMonth INTEGER NOT NULL,
              isActive INTEGER NOT NULL,
              lastConfirmedPeriodKey TEXT,
              snoozedUntilEpochDay INTEGER
            )
            """.trimIndent()
          )
          db.execSQL(
            """
            CREATE TABLE finance_transactions (
              id TEXT NOT NULL PRIMARY KEY,
              createdAtMillis INTEGER NOT NULL,
              operationEpochDay INTEGER NOT NULL,
              fiscalPeriodKey TEXT NOT NULL,
              fiscalPeriodLabel TEXT NOT NULL,
              typeId TEXT NOT NULL,
              classificationId INTEGER NOT NULL,
              detailId INTEGER NOT NULL,
              accountId INTEGER NOT NULL,
              merchantName TEXT,
              amountCents INTEGER NOT NULL,
              note TEXT,
              updatedAtMillis INTEGER NOT NULL,
              syncStatus TEXT NOT NULL,
              syncedAtMillis INTEGER
            )
            """.trimIndent()
          )
          db.execSQL(
            """
            CREATE TABLE sync_queue (
              id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
              entityType TEXT NOT NULL,
              entityId TEXT NOT NULL,
              operation TEXT NOT NULL,
              payloadJson TEXT NOT NULL,
              syncStatus TEXT NOT NULL,
              createdAtMillis INTEGER NOT NULL,
              lastAttemptMillis INTEGER,
              syncedAtMillis INTEGER,
              retryCount INTEGER NOT NULL,
              lastError TEXT
            )
            """.trimIndent()
          )
          db.execSQL(
            "CREATE INDEX index_sync_queue_syncStatus ON sync_queue(syncStatus)"
          )
          db.execSQL(
            "CREATE INDEX index_sync_queue_createdAtMillis ON sync_queue(createdAtMillis)"
          )
          db.execSQL(
            """
            CREATE TABLE sync_settings (
              id INTEGER PRIMARY KEY NOT NULL,
              apiEndpointUrl TEXT NOT NULL,
              apiAuthToken TEXT NOT NULL,
              autoSyncOnWifi INTEGER NOT NULL,
              deviceLabel TEXT NOT NULL,
              lastSuccessfulSyncMillis INTEGER,
              lastAttemptMillis INTEGER,
              lastSyncMessage TEXT
            )
            """.trimIndent()
          )

          // Seed realistic v3 user rows
          db.execSQL("INSERT INTO transaction_types VALUES ('GASTO', 'Gasto', 0)")
          db.execSQL("INSERT INTO transaction_types VALUES ('INGRESO', 'Ingreso', 1)")
          db.execSQL("INSERT INTO classifications VALUES (10, 'GASTO', 'Alimentación', 1, 1, 500000, 1)")
          db.execSQL("INSERT INTO detail_items VALUES (20, 10, 'Despensa', 1, 1, 0)")
          db.execSQL("INSERT INTO accounts VALUES (30, 'BBVA Débito', 'BBVA', 125000, 'DEBIT', 0, 1, 1)")
          db.execSQL("INSERT INTO merchants VALUES (40, 'Chedraui', 0, 1, 0)")
          db.execSQL(
            "INSERT INTO scheduled_rules VALUES (50, 'Internet', 'GASTO', 10, 20, 30, NULL, 34000, 14, 0, 1, NULL, NULL)"
          )
          db.execSQL(
            """
            INSERT INTO finance_transactions VALUES (
              'cbcabee2-089e-43b1-809b-c1b19ed99f92', 1700000000000, 20770, '2026-11', 'nov 2026',
              'GASTO', 10, 20, 30, 'Chedraui', 26900, 'Super', 1700000000000, 'PENDING', NULL
            )
            """.trimIndent()
          )
          db.execSQL(
            "INSERT INTO sync_settings VALUES (1, 'https://example.com/sync', '', 1, 'Pixel', NULL, NULL, NULL)"
          )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
      }
    helper.writableDatabase.close()

    // 2. Open with Room v7 + MIGRATION_3_4 .. MIGRATION_6_7 (runs Room's strict schema validation!)
    val migratedDb =
      Room.databaseBuilder(context, AppDatabase::class.java, dbName)
        .addMigrations(
          AppDatabase.MIGRATION_1_2,
          AppDatabase.MIGRATION_2_3,
          AppDatabase.MIGRATION_3_4,
          AppDatabase.MIGRATION_4_5,
          AppDatabase.MIGRATION_5_6,
          AppDatabase.MIGRATION_6_7,
          AppDatabase.MIGRATION_7_8,
        )
        .allowMainThreadQueries()
        .build()

    try {
      val dao = migratedDb.financeDao()
      val types = dao.observeTypes().first()
      val classifications = dao.observeAllClassifications().first()
      val details = dao.observeAllDetails().first()
      val accounts = dao.observeAllAccounts().first()
      val merchants = dao.observeAllMerchants().first()
      val rules = dao.observeAllScheduledRules().first()
      val txs = dao.getAllTransactionsOnce()
      val settings = dao.getSyncSettingsOnce()

      assertEquals(2, types.size)
      assertTrue(types.any { it.id == TransactionTypes.GASTO_UUID && it.code == "GASTO" })
      assertTrue(types.any { it.id == TransactionTypes.INGRESO_UUID && it.code == "INGRESO" })

      assertEquals(1, classifications.size)
      val cls = classifications.first()
      assertNotNull(UUID.fromString(cls.id))
      assertEquals(TransactionTypes.GASTO_UUID, cls.typeId)
      assertEquals("Alimentación", cls.name)
      assertEquals(500000L, cls.monthlyBudgetCents)
      assertTrue(cls.isPinned)

      assertEquals(1, details.size)
      val det = details.first()
      assertNotNull(UUID.fromString(det.id))
      assertEquals(cls.id, det.classificationId)

      assertEquals(1, accounts.size)
      val acc = accounts.first()
      assertNotNull(UUID.fromString(acc.id))
      assertEquals(125000L, acc.balanceCents)
      assertEquals("MXN", acc.currency)

      assertEquals(1, merchants.size)
      assertNotNull(UUID.fromString(merchants.first().id))

      assertEquals(1, rules.size)
      val rule = rules.first()
      assertEquals(cls.id, rule.classificationId)
      assertEquals(det.id, rule.detailId)
      assertEquals(acc.id, rule.accountId)
      assertEquals(TransactionTypes.GASTO_UUID, rule.typeId)

      assertEquals(1, txs.size)
      val tx = txs.first()
      assertEquals("cbcabee2-089e-43b1-809b-c1b19ed99f92", tx.id)
      assertEquals(TransactionTypes.GASTO_UUID, tx.typeId)
      assertEquals(cls.id, tx.classificationId)
      assertEquals(det.id, tx.detailId)
      assertEquals(acc.id, tx.accountId)

      assertNotNull(settings)
      assertNotNull(UUID.fromString(settings!!.deviceId))
      assertEquals(0L, settings.lastPullSuccessMillis)
      assertEquals(0L, settings.nextAllowedAttemptMillis)
      assertEquals(0, settings.consecutiveFailures)
      assertNull(settings.ownerId)
      assertNull(settings.recoveryAlias)
      assertFalse(settings.hasRecoveryConfigured)
      assertEquals(DeviceStatus.UNREGISTERED, settings.deviceStatus)
      assertNull(settings.enrolledAtMillis)
      assertNull(settings.lastStatusCheckMillis)
    } finally {
      migratedDb.close()
      context.deleteDatabase(dbName)
    }
  }

  @Test
  fun migration6To7_preservesSettingsAndBackfillsDeviceStatus() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "migration_test_6_7_${System.currentTimeMillis()}.db"
    val existingDeviceId = "f47ac10b-58cc-4372-a567-0e02b2c3d479"

    val helper =
      object : SQLiteOpenHelper(context, dbName, null, 6) {
        override fun onCreate(db: SQLiteDatabase) {
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `transaction_types` (`id` TEXT NOT NULL, `code` TEXT NOT NULL, `name` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, `isDefault` INTEGER NOT NULL, PRIMARY KEY(`id`))"
          )
          db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_transaction_types_code` ON `transaction_types` (`code`)"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `classifications` (`id` TEXT NOT NULL, `typeId` TEXT NOT NULL, `name` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, `isActive` INTEGER NOT NULL, `monthlyBudgetCents` INTEGER, `isPinned` INTEGER NOT NULL, `isDefault` INTEGER NOT NULL, `deletedAtMillis` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`typeId`) REFERENCES `transaction_types`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_classifications_typeId` ON `classifications` (`typeId`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_classifications_deletedAtMillis` ON `classifications` (`deletedAtMillis`)"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `detail_items` (`id` TEXT NOT NULL, `classificationId` TEXT NOT NULL, `name` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, `isActive` INTEGER NOT NULL, `isPinned` INTEGER NOT NULL, `isDefault` INTEGER NOT NULL, `deletedAtMillis` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`classificationId`) REFERENCES `classifications`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_detail_items_classificationId` ON `detail_items` (`classificationId`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_detail_items_deletedAtMillis` ON `detail_items` (`deletedAtMillis`)"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `accounts` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `shortLabel` TEXT NOT NULL, `balanceCents` INTEGER NOT NULL, `currency` TEXT NOT NULL, `accountKind` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, `isActive` INTEGER NOT NULL, `isPinned` INTEGER NOT NULL, `isDefault` INTEGER NOT NULL, `deletedAtMillis` INTEGER, PRIMARY KEY(`id`))"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_accounts_deletedAtMillis` ON `accounts` (`deletedAtMillis`)"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `merchants` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, `isActive` INTEGER NOT NULL, `isPinned` INTEGER NOT NULL, `isDefault` INTEGER NOT NULL, `deletedAtMillis` INTEGER, PRIMARY KEY(`id`))"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_merchants_deletedAtMillis` ON `merchants` (`deletedAtMillis`)"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `scheduled_rules` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `typeId` TEXT NOT NULL, `classificationId` TEXT NOT NULL, `detailId` TEXT NOT NULL, `accountId` TEXT NOT NULL, `merchantName` TEXT, `amountCents` INTEGER NOT NULL, `dayOfMonth` INTEGER NOT NULL, `isEndOfMonth` INTEGER NOT NULL, `isActive` INTEGER NOT NULL, `lastConfirmedPeriodKey` TEXT, `snoozedUntilEpochDay` INTEGER, `isDefault` INTEGER NOT NULL, `deletedAtMillis` INTEGER, PRIMARY KEY(`id`))"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_scheduled_rules_deletedAtMillis` ON `scheduled_rules` (`deletedAtMillis`)"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `finance_transactions` (`id` TEXT NOT NULL, `createdAtMillis` INTEGER NOT NULL, `operationEpochDay` INTEGER NOT NULL, `fiscalPeriodKey` TEXT NOT NULL, `fiscalPeriodLabel` TEXT NOT NULL, `typeId` TEXT NOT NULL, `classificationId` TEXT NOT NULL, `detailId` TEXT NOT NULL, `accountId` TEXT NOT NULL, `merchantName` TEXT, `amountCents` INTEGER NOT NULL, `note` TEXT, `updatedAtMillis` INTEGER NOT NULL, `syncStatus` TEXT NOT NULL, `syncedAtMillis` INTEGER, `isDefault` INTEGER NOT NULL, `deletedAtMillis` INTEGER, PRIMARY KEY(`id`))"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_finance_transactions_fiscalPeriodKey` ON `finance_transactions` (`fiscalPeriodKey`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_finance_transactions_operationEpochDay` ON `finance_transactions` (`operationEpochDay`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_finance_transactions_accountId` ON `finance_transactions` (`accountId`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_finance_transactions_deletedAtMillis` ON `finance_transactions` (`deletedAtMillis`)"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_queue` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `entityType` TEXT NOT NULL, `entityId` TEXT NOT NULL, `operation` TEXT NOT NULL, `payloadJson` TEXT NOT NULL, `syncStatus` TEXT NOT NULL, `createdAtMillis` INTEGER NOT NULL, `lastAttemptMillis` INTEGER, `syncedAtMillis` INTEGER, `retryCount` INTEGER NOT NULL, `lastError` TEXT)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_sync_queue_syncStatus` ON `sync_queue` (`syncStatus`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_sync_queue_createdAtMillis` ON `sync_queue` (`createdAtMillis`)"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `budgets` (`id` TEXT NOT NULL, `fiscalPeriodKey` TEXT NOT NULL, `expectedIncomeCents` INTEGER, `savingsGoalCents` INTEGER, `globalExpenseLimitCents` INTEGER, `notes` TEXT, `isDefault` INTEGER NOT NULL, `createdAtMillis` INTEGER NOT NULL, `updatedAtMillis` INTEGER NOT NULL, `deletedAtMillis` INTEGER, PRIMARY KEY(`id`))"
          )
          db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_budgets_fiscalPeriodKey` ON `budgets` (`fiscalPeriodKey`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_budgets_deletedAtMillis` ON `budgets` (`deletedAtMillis`)"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `budget_items` (`id` TEXT NOT NULL, `budgetId` TEXT NOT NULL, `fiscalPeriodKey` TEXT NOT NULL, `classificationId` TEXT NOT NULL, `detailId` TEXT, `amountCents` INTEGER NOT NULL, `warningThresholdPercent` INTEGER NOT NULL, `rolloverEnabled` INTEGER NOT NULL, `rolloverCapCents` INTEGER, `isDefault` INTEGER NOT NULL, `createdAtMillis` INTEGER NOT NULL, `updatedAtMillis` INTEGER NOT NULL, `deletedAtMillis` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`budgetId`) REFERENCES `budgets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_budget_items_budgetId` ON `budget_items` (`budgetId`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_budget_items_fiscalPeriodKey` ON `budget_items` (`fiscalPeriodKey`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_budget_items_classificationId` ON `budget_items` (`classificationId`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_budget_items_deletedAtMillis` ON `budget_items` (`deletedAtMillis`)"
          )
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `sync_settings` (
              `id` INTEGER NOT NULL,
              `deviceId` TEXT NOT NULL,
              `apiEndpointUrl` TEXT NOT NULL,
              `apiAuthToken` TEXT NOT NULL,
              `enrollmentToken` TEXT NOT NULL,
              `isDeviceEnrolled` INTEGER NOT NULL,
              `isDeviceRevoked` INTEGER NOT NULL,
              `autoSyncOnWifi` INTEGER NOT NULL,
              `deviceLabel` TEXT NOT NULL,
              `lastSuccessfulSyncMillis` INTEGER,
              `lastAttemptMillis` INTEGER,
              `lastSyncServerMillis` INTEGER NOT NULL,
              `lastSyncMessage` TEXT,
              `lastPullSuccessMillis` INTEGER NOT NULL DEFAULT 0,
              `nextAllowedAttemptMillis` INTEGER NOT NULL DEFAULT 0,
              `consecutiveFailures` INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(`id`)
            )
            """.trimIndent()
          )
          db.execSQL(
            """
            INSERT INTO sync_settings VALUES (
              1, '$existingDeviceId', 'https://api.example.com', '', '',
              1, 0, 1, 'Pixel 9', 1795105000000, 1795105000000, 1795105000000,
              'OK', 1795106000000, 0, 0
            )
            """.trimIndent()
          )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
      }
    helper.writableDatabase.close()

    val migratedDb =
      Room.databaseBuilder(context, AppDatabase::class.java, dbName)
        .addMigrations(AppDatabase.MIGRATION_6_7, AppDatabase.MIGRATION_7_8)
        .allowMainThreadQueries()
        .build()

    try {
      val settings = migratedDb.financeDao().getSyncSettingsOnce()
      assertNotNull(settings)
      assertEquals(existingDeviceId, settings!!.deviceId)
      assertEquals("Pixel 9", settings.deviceLabel)
      assertEquals(1795106000000L, settings.lastPullSuccessMillis)
      assertTrue(settings.isDeviceEnrolled)
      assertFalse(settings.isDeviceRevoked)
      assertEquals(DeviceStatus.ACTIVE, settings.deviceStatus)
      assertFalse(settings.hasRecoveryConfigured)
      assertNull(settings.ownerId)
      assertNull(settings.recoveryAlias)
    } finally {
      migratedDb.close()
      context.deleteDatabase(dbName)
    }
  }
}
