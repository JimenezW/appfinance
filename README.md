# Mis Finanzas — App Móvil Android

Aplicación móvil Android **offline-first** para gestión de finanzas personales, construida con **Kotlin**, **Jetpack Compose (Material 3)**, **Room**, **WorkManager** y **OkHttp**. Permite capturar ingresos y gastos en cascada al instante sin conexión, calcular saldos por periodo fiscal con corte el día 15, gestionar presupuestos con alertas, confirmar movimientos recurrentes y sincronizar de forma segura con `backFinanceApp`.

---

## Características Principales

### 1. Captura Rápida (`CaptureScreen`)
- Selector de tipo (**Gasto / Ingreso**) y teclado numérico de importe en MXN con precisión en **centavos enteros (`Long`)**.
- Selección en cascada: **Tipo → Clasificación → Detalle → Cuenta**, más autocompletado de **Comercios** y nota opcional con auto-scroll (`imePadding` + `BringIntoViewRequester`).
- **Banner reactivo de impacto presupuestario (`CaptureBudgetImpactBanner`):** calcula en vivo cómo afectará el gasto al rubro y sub-límite antes de guardar (`OK`, `En Alerta`, `Sobregiro`).
- **Reglas automáticas de dominio (`WithdrawalTransferRule`):**
  - `Ingreso → Otro → Retiro`: descuenta automáticamente de la cuenta de **Débito** y abona en **Efectivo** sin inflar ingresos ni gastos.
  - `Ingreso → Otro → Vales`: redirige automáticamente el abono hacia la cuenta **Vales**.
- Banner superior para confirmar o posponer movimientos recurrentes pendientes directamente desde Captura.

### 2. Resumen y Saldos por Periodo (`BalancesScreen`)
- Navegación por **Periodo Fiscal (corte día 15)**:
  - Días `1–14` corresponden al mes en curso (`YYYY-MM`).
  - Días `15–31` corresponden al mes siguiente (`YYYY-MM`, avanzando año en diciembre).
  - Bloqueo de navegación a periodos futuros vacíos.
- **Tarjeta principal (`HeroTotalBalanceCard`):**
  - Saldo neto del periodo, ingresos, gastos y **Acumulado histórico hasta el periodo seleccionado** (actualizado dinámicamente por periodo y por cuenta filtrada).
- Mosaico de cuentas con saldo del periodo y filtro interactivo por cuenta.
- Desglose por categoría, búsqueda, ordenamiento ascendente/descendente por fecha de operación y bloqueo de edición en periodos cerrados.
- **Descarga de Estado de Cuenta en PDF:** consulta `GET /api/v1/reports/financial.pdf` firmado con ECDSA P-256 y abre/guarda el documento en el dispositivo.

### 3. Presupuestos Offline-First (`BudgetScreen` + `BudgetEngine`)
- Tarjeta KPI global del periodo: presupuesto efectivo, gastado, disponible, ritmo diario sugerido (*daily allowance*), proyección de cierre (*burn rate*) y gastos fijos pendientes informativos.
- **Herencia automática por periodo:** `EXPLICIT` → `INHERITED_FROM_PREVIOUS` → `CATALOG_DEFAULT`.
- Configuración por clasificación (`BudgetConfigBottomSheet`): límite base mensual, umbral preventivo configurable (`1%–99%`, default `80%`), **Rollover positivo** opcional con tope (*Cap*) y **sub-límites por Detalle** validados en vivo.
- Configuración de metas globales (`BudgetGoalsBottomSheet`): ingreso esperado, meta de ahorro y tope global de gasto.
- Acciones rápidas: **Clonar periodo anterior** y **Sugerencias automáticas** (promedio de los últimos 3 periodos cerrados redondeado a múltiplos de \$50 MXN).
- Listado de gastos sin presupuesto asignado con acceso directo para asignar límite.

### 4. Movimientos Recurrentes / Programados (`ScheduledScreen`)
- Reubicados dentro de **Admin → Reglas Recurrentes**.
- Alta y edición de reglas mensuales, quincenales (día 15) o de fin de mes (`isEndOfMonth`) sin mostrar saldos en los selectores de cuenta.
- Confirmación unificada con el flujo de captura (aplica reglas de Retiro/Vales, actualiza saldos/metas, registra comercio y evalúa alertas de presupuesto).
- Detección robusta de pendientes con tolerancia al cambio de mes y confirmación consistente por periodo fiscal (`lastConfirmedPeriodKey`), además de opción de posponer 24h.

### 5. Notificaciones en Segundo Plano (`WorkManager`)
- **`FinanceAlertsWorker`** (`PeriodicWorkRequest` cada 6 horas, 100% offline, sobrevive a cierres de la app y reinicios del dispositivo):
  - Notifica movimientos programados pendientes de confirmación (deep-link a *Reglas Recurrentes*).
  - Notifica alertas de presupuesto cuando un rubro o el presupuesto global alcanza `WARNING` o `EXCEEDED` (deep-link a *Presupuesto*).
  - Deduplicación persistente mediante `SharedPreferences` (`FinanceAlertEvaluator`) compartida entre primer plano y segundo plano.
- **`WifiSyncWorker`**: al completar un `pull` en segundo plano con cambios nuevos, reevalúa automáticamente las alertas de presupuesto y programados.

### 6. Administración, Biometría y Sincronización Wi-Fi (`AdminScreen` + `SyncAndExportSection`)
- CRUD completo offline-first de **Clasificaciones**, **Detalles**, **Cuentas**, **Comercios** y **Reglas Recurrentes**.
- Bloqueo opcional de la app con **Biometría / PIN del dispositivo** (`BiometricLockHelper`).
- Sincronización bidireccional automática por Wi-Fi (`POST /api/v1/sync/batch` y `GET /api/v1/sync/changes?since=...`) con cola *outbox* persistente, debounce de **5 min** en inactividad (o envío garantizado vía `WorkManager` al pasar a segundo plano), cooldown de **60 min** para pull automático, worker periódico cada **12h**, backoff exponencial persistido (`30s → 2m → 10m`) y telemetría diaria local.
- Exportación manual de respaldos en **JSON** y **CSV**.

---

## Seguridad y Autenticación (App ↔ Backend)

La comunicación con el servidor (`backFinanceApp`) utiliza el esquema **ECDSA P-256 por dispositivo + Enrolamiento controlado de un solo uso**:

1. **HTTPS estricto:** `network_security_config.xml` prohíbe tráfico HTTP en texto plano (`cleartextTrafficPermitted="false"`).
2. **URL inyectada en compilación:** el usuario final **no** configura ni visualiza la URL del backend; se inyecta desde `.env` (ignorado por Git) o CI Secrets en `BuildConfig.API_BASE_URL`.
3. **Identidad en hardware (`AndroidKeyStore`):** [`AndroidKeyStoreDeviceSigner`](app/src/main/java/com/example/data/security/DeviceKeyManager.kt) genera un par de llaves `EC` (`secp256r1`) cuya llave privada nunca abandona el hardware seguro.
4. **Firma por petición:** [`DeviceSignatureInterceptor`](app/src/main/java/com/example/data/security/DeviceSignatureInterceptor.kt) firma toda petición a `/api/v1/*` con `X-Device-Id`, `X-Timestamp` (±5 min), `X-Nonce` (anti-replay) y `X-Signature` (`SHA256withECDSA` sobre método, ruta+query y SHA-256 del cuerpo).
5. **Vinculación controlada (TOFU):** en el primer contacto el usuario ingresa el **código de vinculación de un solo uso** (`X-Enrollment-Token`) emitido desde el administrador web. Una vez vinculado (`isDeviceEnrolled = true`), el código se borra localmente y el campo se oculta.

> Consulta el estado funcional y técnico actualizado en [docs/ESTADO_ACTUAL_APP_MOVIL.md](docs/ESTADO_ACTUAL_APP_MOVIL.md), las validaciones del lado del servidor en [docs/AJUSTES_BACKEND_SEGURIDAD_Y_ENROLAMIENTO.md](docs/AJUSTES_BACKEND_SEGURIDAD_Y_ENROLAMIENTO.md) y la referencia de contratos en [docs/02-guia-integracion-app-movil-seguridad-y-apis.md](docs/02-guia-integracion-app-movil-seguridad-y-apis.md).

---

## Arquitectura y Estructura del Proyecto

```text
app/src/main/java/com/example/
├── MainActivity.kt                        # Host Compose, navegación adaptativa, biometría y deep-links
├── data/
│   ├── local/
│   │   ├── AppDatabase.kt                 # Room DB v6 + migraciones MIGRATION_1_2 .. MIGRATION_5_6
│   │   ├── DatabaseSeeder.kt              # Catálogo inicial determinista (UUIDv5)
│   │   ├── Entities.kt                    # Entidades Room (transacciones, catálogos, presupuestos, sync)
│   │   ├── FinanceDao.kt                  # Queries reactivas (Flow) y operaciones atómicas (@Transaction)
│   │   └── UuidV5.kt                      # Generador UUIDv5 determinista
│   ├── notifications/
│   │   ├── AppNotificationHelper.kt       # Canales y construcción de notificaciones Android
│   │   └── FinanceAlertsWorker.kt         # WorkManager periódico offline + FinanceAlertEvaluator
│   ├── repository/
│   │   └── FinanceRepository.kt           # Fuente única de datos y encolado offline-first
│   ├── security/
│   │   ├── BiometricLockHelper.kt         # Bloqueo biométrico / credencial del dispositivo
│   │   ├── CanonicalRequestSigner.kt      # Construcción canónica y SHA-256 del payload
│   │   ├── DeviceKeyManager.kt            # Par de llaves ECDSA P-256 en AndroidKeyStore
│   │   └── DeviceSignatureInterceptor.kt  # Interceptor OkHttp de firma criptográfica
│   └── sync/
│       ├── ApiJsonBuilder.kt              # Serialización JSON de lotes y exportaciones
│       ├── SyncManager.kt                 # Orquestador push/pull, cooldown, backoff y singleton compartido
│       ├── SyncTelemetryStore.kt          # Contadores diarios locales de consumo API
│       ├── SyncTransport.kt               # Cliente OkHttp + construcción de endpoints /api/v1/*
│       ├── WifiConnectivityObserver.kt    # Monitor de red Wi-Fi no medida
│       └── WifiSyncWorker.kt              # WorkManager de sincronización automática en Wi-Fi (12h)
├── domain/
│   ├── BudgetEngine.kt                    # Motor de presupuestos, rollover, burn rate y sugerencias
│   ├── FiscalPeriodCalculator.kt          # Cálculo de periodos fiscales (corte día 15) y formato MXN
│   └── WithdrawalTransferRule.kt          # Reglas de Retiro (Débito → Efectivo) y Vales
└── ui/
    ├── FinanceViewModel.kt                # StateFlow unificado (FinanceUiState) y casos de uso UI
    ├── components/CommonComponents.kt     # Barra de navegación, selectores y componentes compartidos
    ├── screens/
    │   ├── CaptureScreen.kt               # Captura rápida + banner de impacto presupuestario
    │   ├── BalancesScreen.kt              # Resumen, acumulado por periodo, cuentas y descarga PDF
    │   ├── BudgetScreen.kt                # Vista de Presupuesto y hojas de configuración
    │   ├── ScheduledScreen.kt             # Gestión y confirmación de reglas recurrentes
    │   ├── AdminScreen.kt                 # Hub de administración
    │   ├── AdminCatalogCrudViews.kt       # CRUD de catálogos
    │   ├── SyncAndExportSection.kt        # Estado Wi-Fi, vinculación de dispositivo y exportación
    │   └── SplashScreen.kt                # Pantalla de arranque
    └── theme/                             # Paleta, tipografía y tema Material 3
```

---

## Configuración de Compilación (`.env`) y Entornos

El proyecto utiliza `secrets-gradle-plugin` ([app/build.gradle.kts](app/build.gradle.kts)) para inyectar variables en `BuildConfig`:

1. **Plantilla base (sin URLs reales):** [.env.example](.env.example) define un placeholder genérico (`https://api.example.com`).
2. **Override local:** copia `.env.example` a `.env` en la raíz (ignorado por Git) y configura tu URL real:
   ```properties
   API_BASE_URL=https://tu-servidor-backend.com
   ```
3. **CI/CD (GitHub Actions):** el workflow [.github/workflows/android-ci.yml](.github/workflows/android-ci.yml) lee el secret `API_BASE_URL` del repositorio para generar `.env` antes de compilar.

> [!IMPORTANT]
> Nunca registres URLs reales de servidores de desarrollo/producción, tokens ni keystores en archivos versionados. Utiliza `.env` en local y GitHub Secrets en CI.

---

## Compilación, Pruebas y CI/CD

### Requisitos
- **JDK 21**
- **Gradle 9.3.1**
- **Android SDK 36** (`minSdk = 24`, `targetSdk = 36`)

### Comandos principales
```bash
# Ejecutar pruebas unitarias (Robolectric, Room migrations, BudgetEngine, Sync, WithdrawalTransferRule)
gradle testDebugUnitTest --no-daemon

# Compilar APK debug
gradle assembleDebug --no-daemon
```

### GitHub Actions (`Android CI`)
Cada `push` a `main`, `feat/**`, `fix/**` o `pull_request` hacia `main` ejecuta:
1. Restauración de `debug.keystore` persistente (desde `secrets.DEBUG_KEYSTORE_BASE64` o fallback).
2. Inyección de `API_BASE_URL` en `.env` (si está definido en GitHub Secrets).
3. `gradle testDebugUnitTest assembleDebug --no-daemon`.
4. Publicación del artefacto `mis-finanzas-debug-apk` (retención de 14 días).
