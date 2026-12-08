# Estado Actual de la Aplicación — Mis Finanzas

> **Fecha de corte:** 7 de diciembre de 2026  
> **Versión actual:** `v1.5.0` (`versionCode = 6`, `versionName = "1.5.0"`)  
> **Documento base comparado:** `estado_app_movil.md` (`v1.1`, `versionCode = 2`, 19 nov 2026)  
> **Plataforma:** Android nativo (Kotlin `2.2.10` + Jetpack Compose Material 3 + Room `2.7.0` + WorkManager `2.10.0` + OkHttp `4.10.0`)  
> **Application ID:** `com.aistudio.misfinanzas.krmvpx` (`minSdk = 24`, `targetSdk = 36`, `compileSdk = 36`)

---

## 1. Resumen Ejecutivo y Evolución desde `v1.1`

**Mis Finanzas** es una aplicación Android **offline-first** para el control personal de finanzas con captura rápida en cascada (`Tipo → Clasificación → Detalle → Cuenta`), cálculo de periodos fiscales con corte el día 15, presupuestos completos con rollover y alertas, reglas recurrentes en segundo plano, descarga de estados de cuenta PDF y sincronización bidireccional segura con `backFinanceApp`.

Respecto al corte anterior (`v1.1`, `versionCode = 2`), **todos los pendientes arquitectónicos y de seguridad fueron completados** y el proyecto evolucionó de ~10,000 LOC (25 archivos) a **~20,935 LOC totales** (33 archivos Kotlin en `main` y 9 suites en `test`):

| Dimensión | Estado en `v1.1` (doc anterior) | Estado actual (`v1.5.0`) |
| :--- | :--- | :--- |
| **Navegación (4 tabs)** | Capturar, Saldos, Programados, Admin | **Capturar, Saldos, Presupuesto, Admin** (*Programados* pasó a Admin → Reglas Recurrentes) |
| **Base de datos Room** | Esquema `v3` (9 tablas, IDs `Long`) | Esquema **`v6`** (11 tablas, **UUID `String`** en todas las entidades, *soft delete*, `budgets`, `budget_items`, `MIGRATION_1_2`..`MIGRATION_5_6`) |
| **Presupuestos** | Solo tope mensual simple por categoría | Motor completo **`BudgetEngine`**: herencia por periodo, rollover con tope, sub-límites, umbrales, metas globales, clonado, sugerencias y preview en vivo en Captura |
| **Reglas de dominio** | Transferencia básica | **`WithdrawalTransferRule`**: `Retiro` (Débito → Efectivo) sin inflar ingresos/gastos y enrutamiento automático de `Vales` |
| **Seguridad y Auth** | `Bearer` genérico sin firma, `allowBackup=true` | **ECDSA P-256 en `AndroidKeyStore`**, firma canónica OkHttp, **TOFU** con código de un solo uso, **Biometría/PIN**, `allowBackup="false"` y HTTPS estricto |
| **Sincronización y Cuota** | Solo Push unidireccional en foreground | **Bidireccional (Push + Pull `/changes?since=`)**, `WifiSyncWorker` (12h), **debounce 5 min** (o `WorkManager` al salir), **cooldown Pull 60 min**, **backoff persistido `429`/`5xx`** y telemetría diaria local |
| **Notificaciones** | Sin notificaciones en segundo plano | **`FinanceAlertsWorker`** periódico cada 6h (offline) + alertas tras `pull` con deep-links |
| **Control y CI/CD** | Git local sin remoto (3 suites de test) | GitHub (`JimenezW/appfinance`), **GitHub Actions (`Android CI`)**, **9 suites de pruebas** y artefacto APK debug |

---

## 2. Identidad Visual, Arranque y Navegación

- **Ícono adaptativo y Splash:** Alcancía blanca sobre fondo azul cobalto (`#105FAA`), arranque sin pantalla negra (`splash_window_background.xml`, Android 12+ `values-v31/themes.xml`) y `SplashScreen` con transición `Crossfade`.
- **Bloqueo biométrico opcional (`BiometricLockHelper`):** `MainActivity` hereda de `FragmentActivity` y solicita huella, rostro o PIN del dispositivo al iniciar cuando el usuario activa la protección.
- **Tipografía y tema Material 3:** Fuentes locales **Plus Jakarta Sans** y **JetBrains Mono**, modo claro/oscuro, `enableEdgeToEdge()` con `WindowInsets.safeDrawing` e `imePadding()`.
- **Navegación adaptativa:**
  - Teléfonos (`< 600dp`): `FinanceBottomNavigationBar` con 4 pestañas (**Capturar**, **Saldos**, **Presupuesto**, **Admin**) y badge de reglas programadas pendientes.
  - Pantallas anchas (`≥ 600dp`): `FinanceNavigationRail` lateral y ancho máximo `1040dp`.
  - Deep-links desde notificaciones hacia *Presupuesto*, *Reglas Recurrentes* y *Admin Sync*.

---

## 3. Módulos y Funcionalidades Implementadas (`v1.5.0`)

### 3.1. Capturar (`CaptureScreen`)
- **Barra Wi-Fi / Sync:** Estado en tiempo real, contador de registros pendientes y acceso directo a *Admin → Sincronización*.
- **Banner contextual de programados:** Confirmación en 1 toque (**Realizado**) para reglas pendientes dentro de ventana.
- **Captura en cascada + teclado propio:** `Gasto / Ingreso` → `Clasificación` → `Detalle` → `Cuenta` → `Comercio` → `Nota` (con `BringIntoViewRequester` + `imePadding` para auto-scroll), teclado numérico colapsable y montos en centavos enteros (`Long`).
- **Ergonomía inteligente:** Favoritos fijados (`★`), ordenamiento por frecuencia/uso reciente, `SearchableOptionBottomSheet`, creación rápida inline de clasificaciones/detalles y atajos de ingreso (`Anticipo`, `Nómina`, `Vales`).
- **Nuevo desde `v1.1` — Banner de impacto presupuestario (`CaptureBudgetImpactBanner`):** Calcula en vivo contra `BudgetEngine` cómo afectará el gasto al rubro y sub-límite antes de guardar (`OK`, `En Alerta`, `Sobregiro`).
- **Nuevo desde `v1.1` — Reglas automáticas (`WithdrawalTransferRule`):**
  - `Ingreso → Otro → Retiro`: descuenta de **Débito** y abona a **Efectivo** sin inflar ingresos ni gastos.
  - `Ingreso → Otro → Vales`: redirige automáticamente a la cuenta **Vales**.
- **Layout 2 columnas en tablet (`≥ 700dp`).**

### 3.2. Saldos y Balance (`BalancesScreen`)
- **Periodo fiscal (corte día 15):** Días `1–14` en el mes actual, `15–31` en el mes siguiente (`FiscalPeriodCalculator`).
- **Bloqueos de integridad:** Bloquea navegación a periodos futuros vacíos (`canNavigateNextPeriod`) y vuelve de solo lectura los periodos anteriores al actual (`isSelectedPeriodReadOnly`).
- **Tarjeta principal (`HeroTotalBalanceCard`):** Saldo neto del periodo, ingresos, gastos y **Saldo acumulado histórico hasta el periodo seleccionado** (respeta el filtro de cuenta activo).
- **Saldos por cuenta acotados al periodo (`periodAccountBalancesCents`)** con filtro interactivo por cuenta.
- **Analítica e historial:** Mayor rubro, desglose Gastos/Ingresos con barras de presupuesto, búsqueda textual y toggle de orden ascendente/descendente por fecha de operación.
- **Nuevo desde `v1.1` — Estado de Cuenta PDF:** Descarga `GET /api/v1/reports/financial.pdf` firmado con ECDSA P-256, guarda en Descargas/SAF y **cachea localmente** PDFs de periodos cerrados en `cacheDir/statements/` para evitar lecturas repetidas al backend.

### 3.3. Presupuesto (`BudgetScreen` + `BudgetEngine`) *(Nuevo módulo principal)*
- **KPI global del periodo:** Presupuesto efectivo, gastado, disponible, ritmo diario sugerido (*daily allowance*), proyección de cierre (*burn rate*) y gastos fijos pendientes informativos.
- **Herencia automática:** `EXPLICIT` → `INHERITED_FROM_PREVIOUS` → `CATALOG_DEFAULT`.
- **Configuración granular (`BudgetConfigBottomSheet`):** Tope por clasificación, umbral de alerta configurable (`1%–99%`, default `80%`), **Rollover positivo** con tope opcional (*Cap*) y **sub-límites por Detalle** validados contra el límite base.
- **Metas del periodo (`BudgetGoalsBottomSheet`):** Ingreso esperado, meta de ahorro y límite global de gasto.
- **Productividad:** **Clonar periodo anterior**, **Sugerencias automáticas** (promedio de últimos 3 periodos cerrados redondeado a múltiplos de \$50 MXN) y lista de gastos sin presupuesto asignado.

### 3.4. Reglas Recurrentes y Notificaciones (`ScheduledScreen` + `FinanceAlertsWorker`)
- Ubicado en **Admin → Reglas Recurrentes** (con badge visible en navegación).
- Reglas mensuales (`1–28`), quincenales (día 15) o fin de mes (`isEndOfMonth`), posposición `24h` y confirmación unificada con `WithdrawalTransferRule` y evaluación de presupuesto.
- **Notificaciones en segundo plano (`WorkManager`):** `FinanceAlertsWorker` corre cada **6 horas** 100% offline evaluando reglas pendientes y umbrales de presupuesto (`WARNING` / `EXCEEDED`) con deduplicación en `SharedPreferences` (`FinanceAlertEvaluator`).

### 3.5. Administración y Sincronización (`AdminScreen`, `SyncAndExportSection`)
- **CRUD completo** de Clasificaciones, Detalles, Cuentas, Comercios y Reglas Recurrentes (con buscador, chips de filtro, favoritos `★`, conteo de usos y *soft delete*).
- **Seguridad y enrolamiento de dispositivo:** Muestra `Device ID` (UUIDv4), estado (`Pendiente` / `Vinculado (ECDSA P-256)` / `REVOCADO`), campo de código de vinculación de un solo uso (oculto automáticamente tras vincular) y etiqueta del dispositivo. La URL del servidor ya **no** es editable en UI.
- **Sincronización Wi-Fi optimizada para cuota Firestore (50k lecturas/día):**
  - **Singleton compartido (`SyncManager.shared`):** Un único `Mutex` compartido entre UI y `WifiSyncWorker` evita envíos o pulls duplicados en paralelo.
  - **Debounce de 5 min + `WorkManager` al salir (`ON_STOP`) + transacciones atómicas:** Agrupa capturas y cambios consecutivos en `sync_queue` dentro de `@Transaction` y los envía en 1 solo `POST /api/v1/sync/batch` con JSON compacto al pasar 5 min de inactividad en foreground o al pasar la app a segundo plano.
  - **Separación Push / Pull:** Los envíos automáticos solo ejecutan Push (`pullAfterPush = false`) y persisten `serverTimestampMillis` devuelto por el backend para evitar efecto eco.
  - **Cooldown de Pull automático (60 min) y Worker periódico (12h):** Limita `GET /api/v1/sync/changes?since=<millis>` en arranques/reconexiones Wi-Fi y protege contra bucles `since=0`.
  - **Backoff exponencial persistido (`30s → 2m → 10m`):** Aplicado ante `429`, `5xx` y `RESOURCE_EXHAUSTED` en `sync_settings`; `WifiSyncWorker` evita reintentos en bucle ante errores `401/403/429/5xx`.
  - **Guardarraíles UX y telemetría:** Diálogo de confirmación + cooldown de 5 min en *"Descargar histórico"* (`since=0`), cooldown suave de 60s en *"Sincronizar ahora"* sin pendientes, cola limitada a los últimos 3 ítems en UI y contador diario local en pantalla (`SharedPrefsSyncTelemetryStore`: lotes, pulls, PDFs y documentos descargados hoy).
- **Exportación manual:** JSON Admin (`admin_configuration`), JSON Captura (`captured_transactions`), Respaldo completo JSON (`full_backup`) y CSV vía SAF, además de vista previa y copia al portapapeles.

---

## 4. Arquitectura Técnica, Base de Datos y Seguridad

### 4.1. Capa de Persistencia (`AppDatabase` — Versión `6`)
- **Migraciones activas:** `MIGRATION_1_2` → `MIGRATION_2_3` → `MIGRATION_3_4` (UUIDs y *soft delete*) → `MIGRATION_4_5` (`budgets` y `budget_items`) → **`MIGRATION_5_6`** (`lastPullSuccessMillis`, `nextAllowedAttemptMillis`, `consecutiveFailures` en `sync_settings`).
- **Tablas (11 entidades):**
  1. `transaction_types` (UUIDv5 + `code` `"GASTO"` / `"INGRESO"`)
  2. `classifications` (UUID, `isPinned`, `isDefault`, `monthlyBudgetCents`, `deletedAtMillis`)
  3. `detail_items` (UUID, cascada sobre clasificación, `deletedAtMillis`)
  4. `accounts` (UUID, `accountKind`, `currency`, `balanceCents`, `deletedAtMillis`)
  5. `merchants` (UUID, `deletedAtMillis`)
  6. `scheduled_rules` (UUID, `dayOfMonth`, `isEndOfMonth`, `lastConfirmedPeriodKey`, `snoozedUntilEpochDay`, `deletedAtMillis`)
  7. `finance_transactions` (UUID, `operationEpochDay`, `fiscalPeriodKey`, `amountCents`, `syncStatus`, `deletedAtMillis`)
  8. `budgets` (UUID determinista por periodo, `expectedIncomeCents`, `savingsGoalCents`, `globalExpenseLimitCents`, `deletedAtMillis`)
  9. `budget_items` (UUID determinista, `warningThresholdPercent`, `rolloverEnabled`, `rolloverCapCents`, `deletedAtMillis`)
  10. `sync_queue` (outbox persistente con `PENDING` / `SYNCED` / `FAILED`, `retryCount`, `lastError`)
  11. `sync_settings` (`deviceId`, `apiEndpointUrl`, `isDeviceEnrolled`, `isDeviceRevoked`, `lastSyncServerMillis`, `lastPullSuccessMillis`, `nextAllowedAttemptMillis`, `consecutiveFailures`)

### 4.2. Capa de Seguridad y Transporte
- **Criptografía en hardware:** `AndroidKeyStoreDeviceSigner` (ECDSA P-256 / `secp256r1`, `SHA256withECDSA`) + `CanonicalRequestSigner` (`{METHOD}|{PATH_AND_QUERY}|{deviceId}|{timestampMillis}|{nonce}|{bodySha256}`).
- **Transporte:** `OkHttpSyncTransport` con `DeviceSignatureInterceptor`, timeouts `45s / 60s / 45s` (tolerancia a cold start), reintento único en `REPLAY_DETECTED` e `Idempotency-Key`.
- **Seguridad en manifiesto y XML:**
  - `android:allowBackup="false"`, `backup_rules.xml` y `data_extraction_rules.xml` excluyendo `database` y `sharedpref`.
  - `network_security_config.xml` con `cleartextTrafficPermitted="false"` en `release` (y `true` únicamente en `src/debug` para pruebas LAN).
  - Permisos: `INTERNET`, `ACCESS_NETWORK_STATE`, `POST_NOTIFICATIONS`.
- **Inyección de URL por entorno:** `secrets-gradle-plugin` lee `.env` (gitignored) o `.env.example` (solo placeholder genérico) hacia `BuildConfig.API_BASE_URL`. Ninguna URL real ni secreto está versionado en el repositorio.

---

## 5. Estado de Pruebas, Versiones y CI/CD

### 5.1. Suites de Pruebas Unitarias (`app/src/test/`)
1. `ExampleUnitTest` y `ExampleRobolectricTest`
2. `FiscalPeriodCalculatorTest` (corte día 15, cambios de año, formato MXN)
3. `ErgonomicCatalogTest` (ordenamiento por favoritos + uso, `isPinned`)
4. `BudgetEngineTest` (herencia, rollover, sub-límites, burn rate, sugerencias, `WithdrawalTransferRule`)
5. `DeviceSecurityTest` (canonicalización SHA-256, firma ECDSA P-256, headers TOFU)
6. `DatabaseMigrationTest` (migración end-to-end `v3 → v6` con validación estricta de esquema Room)
7. `SyncAndExportTest` (outbox offline, contratos JSON, `applyPullChangesResponse`, `DEVICE_REVOKED`, descarga PDF)
8. `SyncQuotaOptimizationTest` (agrupación de 5 capturas, JSON compacto, cursor en `POST /batch`, cooldown 60 min + respuestas vacías, backoff persistido `30s→2m→10m`, errores `401` no reintentables y cooldown de histórico completo)

### 5.2. Control de Versiones (GitHub `JimenezW/appfinance`)

| Tag | Versión | Resumen de hito |
| :--- | :--- | :--- |
| `v1.0` | `1.0` (`versionCode 1`) | Base offline-first, sync Wi-Fi inicial, exportación JSON, splash e ícono |
| `v1.1.0` | `1.1` (`versionCode 2`) | Favoritos fijados (`★`), ordenamiento inteligente, creación rápida y `NavigationRail` |
| `v1.3.0` | `1.3.0` | Motor de presupuestos `BudgetEngine`, reglas `WithdrawalTransferRule`, balances por periodo |
| `v1.4.0` | `1.4.0` (`versionCode 5`) | Estado de cuenta PDF, bloqueo de periodos futuros, `Vales`, ordenamiento por fecha y contrato batch |
| **`v1.5.0`** | **`1.5.0` (`versionCode 6`)** | Seguridad ECDSA P-256 + TOFU + Biometría, `WorkManager` alertas/sync, URL por `.env` y optimización de consumo Firestore (50k lecturas/día) |

- **CI/CD (`Android CI` — `.github/workflows/android-ci.yml`):** Ejecuta `gradle testDebugUnitTest assembleDebug --no-daemon` con JDK 21 y Gradle `9.3.1` en cada `push`/`PR` y publica `mis-finanzas-debug-apk`.

---

## 6. Próximos Pasos Opcionales

1. **Alineación continua con `backFinanceApp`:** Monitorear en producción los contadores diarios locales (*Consumo API hoy*) frente a la cuota de 50k lecturas en Firestore tras aplicar los bloques A–E en el backend.
2. **Pruebas instrumentadas (`androidTest`):** Ampliar cobertura UI en Compose para flujos de biometría, presupuestos y confirmación de descarga histórica.
3. **Endurecimiento adicional opcional:** Cifrado de SQLite en reposo con SQLCipher si se requiere protección adicional ante acceso físico al almacenamiento del sistema.
