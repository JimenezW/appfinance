# Solicitud al Backend (`backFinanceApp`): Registro de Dispositivos y Restauración ante Cambio o Pérdida

> **Referencia Swagger revisada:** `https://backfinanceapp-dev.onrender.com/docswg/` (`backFinanceApp API 1.0.0`, OpenAPI `3.1.0`)  
> **Objetivo:** Definir el API y el modelo de datos necesarios para registrar explícitamente la información del dispositivo móvil en la base de datos y permitir la **restauración de información** cuando el usuario cambie o pierda su teléfono.

---

## 1. Situación Actual (Diagnóstico)

En la especificación actual del backend existen únicamente 4 endpoints bajo el tag **Devices**:

| Método | Ruta | Seguridad | Uso actual |
| :--- | :--- | :--- | :--- |
| `PUT` | `/api/v1/devices/me/push-token` | `DeviceSignatureAuth` | Registrar o limpiar token FCM. |
| `GET` | `/api/v1/devices` | `AdminKeyAuth` | Listar dispositivos enrolados. |
| `POST` | `/api/v1/devices/{id}/revoke` | `AdminKeyAuth` | Revocar un dispositivo perdido/robado. |
| `POST` | `/api/v1/devices/{targetDeviceId}/reassign-transactions` | `AdminKeyAuth` | Reasignar transacciones manualmente desde Admin. |

**Limitaciones identificadas:**
1. **No existe un endpoint explícito de registro de dispositivo** (el enrolamiento hoy ocurre solo de forma implícita por *Trust On First Use* en la primera llamada a `/api/v1/*`).
2. **No se persisten metadatos completos del equipo** ni un vínculo de propietario/recuperación.
3. Dado que la llave privada ECDSA P-256 en Android se almacena en `AndroidKeyStore` (hardware-backed) y **no es exportable**, un teléfono nuevo siempre generará un `deviceId` y un par de llaves nuevos. Sin un mecanismo de recuperación, el usuario depende de intervención manual vía `X-Admin-Key` (`reassign-transactions`).

---

## 2. Datos Recomendados a Guardar en Base de Datos

### 2.1 Tabla / Colección `devices` (Registro del dispositivo)

| Campo | Tipo | Obligatorio | Propósito |
| :--- | :--- | :---: | :--- |
| `deviceId` | `UUID` (PK) | Sí | Identificador único generado por la app (`X-Device-Id`). |
| `ownerId` | `UUID` (FK) | Sí | Vincula el dispositivo a un propietario/perfil lógico para desacoplar los datos de un solo teléfono. |
| `publicKeySpki` | `TEXT` | Sí | Llave pública ECDSA P-256 en formato X.509 SPKI DER (Base64). **Inmutable** tras el registro. |
| `keyAlgorithm` | `VARCHAR(32)` | Sí | Ej. `ECDSA_P256`. |
| `status` | `ENUM` | Sí | `ACTIVE`, `PENDING_APPROVAL`, `REVOKED`. |
| `deviceLabel` | `VARCHAR(120)` | Sí | Alias legible elegido por el usuario (ej. `"Galaxy S24 Personal"`). |
| `manufacturer` | `VARCHAR(80)` | No | Fabricante del equipo (ej. `Samsung`, `Google`). |
| `model` | `VARCHAR(120)` | No | Modelo del equipo (ej. `SM-S921B`, `Pixel 8`). |
| `osPlatform` | `VARCHAR(32)` | Sí | `ANDROID` (preparado para futuro `IOS`). |
| `osVersion` | `VARCHAR(32)` | No | Versión del sistema operativo (ej. `15`). |
| `appVersion` | `VARCHAR(32)` | No | Versión instalada de la app (ej. `1.4.0 (14)`). |
| `fcmToken` | `VARCHAR(512)` | No | Token push de Firebase (actualizable vía `PUT /api/v1/devices/me/push-token`). |
| `enrolledAt` | `TIMESTAMP` | Sí | Fecha/hora de enrolamiento inicial. |
| `lastSeenAt` | `TIMESTAMP` | Sí | Última petición autenticada recibida. |
| `revokedAt` | `TIMESTAMP` | No | Fecha/hora de revocación (si aplica). |
| `replacedByDeviceId` | `UUID` | No | Referencia al nuevo `deviceId` cuando hubo migración/reemplazo. |

### 2.2 Tabla / Colección `device_owners` (o extensión de perfil para recuperación)

| Campo | Tipo | Obligatorio | Propósito |
| :--- | :--- | :---: | :--- |
| `ownerId` | `UUID` (PK) | Sí | Identificador lógico del dueño de los datos financieros. |
| `recoveryAlias` / `email` | `VARCHAR(180)` (UNIQUE) | Sí | Identificador que el usuario recuerda al cambiar de teléfono (correo o alias). |
| `recoveryCodeHash` | `TEXT` | Sí | Hash seguro (`Argon2id` o `bcrypt`) de una frase/código de recuperación configurado por el usuario o generado al enrolar por primera vez. **Nunca guardar en texto plano.** |
| `createdAt` | `TIMESTAMP` | Sí | Fecha de creación del perfil. |
| `updatedAt` | `TIMESTAMP` | Sí | Última actualización. |

> **Nota sobre aislamiento de datos:** Si actualmente las tablas (`transactions`, `accounts`, `budgets`, `scheduled_rules`, `bank_statements`, catálogos personalizados) se filtran solo por `deviceId`, se puede:
> - **Opción recomendada (largo plazo):** asociar los registros a `ownerId` (manteniendo `deviceId` como auditoría de origen).
> - **Opción incremental (corto plazo):** mantener el esquema actual por `deviceId` y reutilizar internamente la lógica de `reassign-transactions` + `revoke` cuando se ejecute el flujo de recuperación.

---

## 3. Endpoints Solicitados al Backend

### 3.1 `POST /api/v1/devices/register` — Registro explícito de dispositivo
Permite registrar el dispositivo de forma controlada y guardar sus metadatos completos.

- **Seguridad:** `DeviceSignatureAuth` (firmado con la nueva llave ECDSA P-256) + header `X-Enrollment-Token` (si aplica enrolamiento controlado) y `X-Device-Public-Key`.
- **Request (`application/json`):**
```json
{
  "deviceLabel": "Galaxy S24 Personal",
  "manufacturer": "Samsung",
  "model": "SM-S921B",
  "osPlatform": "ANDROID",
  "osVersion": "15",
  "appVersion": "1.4.0",
  "recoveryAlias": "usuario@correo.com"
}
```
- **Response (`201 Created` / `200 OK`):**
```json
{
  "success": true,
  "data": {
    "deviceId": "8f3c2d10-...",
    "ownerId": "2a91b4c0-...",
    "status": "ACTIVE",
    "enrolledAt": "2026-12-04T06:00:00.000Z",
    "recoveryCode": "ABCD-EFGH-1234-5678"
  }
}
```
> `recoveryCode` solo se devuelve **una única vez** al crear el perfil por primera vez para que el usuario lo guarde en un lugar seguro.

---

### 3.2 `GET /api/v1/devices/me` — Consultar estado y metadatos del dispositivo actual
Permite a la app móvil verificar si el dispositivo ya está registrado, su estado (`ACTIVE` / `REVOKED`) y si requiere actualización de metadatos.

- **Seguridad:** `DeviceSignatureAuth`.
- **Response (`200 OK`):**
```json
{
  "success": true,
  "data": {
    "deviceId": "8f3c2d10-...",
    "ownerId": "2a91b4c0-...",
    "deviceLabel": "Galaxy S24 Personal",
    "status": "ACTIVE",
    "enrolledAt": "2026-12-04T06:00:00.000Z",
    "lastSeenAt": "2026-12-04T06:15:00.000Z",
    "hasRecoveryConfigured": true
  }
}
```

---

### 3.3 `POST /api/v1/devices/recover` — Restaurar datos en un dispositivo nuevo
Flujo autoservicio cuando el usuario cambia o pierde su teléfono.

- **Seguridad:** `DeviceSignatureAuth` (firmado con el nuevo `deviceId` y su nueva llave en `AndroidKeyStore`) + `X-Device-Public-Key`.
- **Request (`application/json`):**
```json
{
  "recoveryAlias": "usuario@correo.com",
  "recoveryCode": "ABCD-EFGH-1234-5678",
  "deviceLabel": "Pixel 9 Nuevo",
  "manufacturer": "Google",
  "model": "Pixel 9",
  "osPlatform": "ANDROID",
  "osVersion": "15",
  "appVersion": "1.4.0",
  "revokePreviousDevices": true
}
```
- **Comportamiento esperado en backend (transacción atómica):**
  1. Validar `recoveryAlias` + `recoveryCode` contra `recoveryCodeHash` (con rate-limiting estricto, ej. 5 intentos / 15 min por IP).
  2. Registrar el nuevo `deviceId` y su `publicKeySpki` como `ACTIVE` bajo el mismo `ownerId`.
  3. Reasignar transacciones, cuentas, catálogos personalizados, reglas programadas y presupuestos al nuevo `deviceId` (si el aislamiento sigue siendo por `deviceId`).
  4. Si `revokePreviousDevices = true`, marcar los dispositivos anteriores como `REVOKED` y llenar `replacedByDeviceId`.
  5. Responder `200 OK` para que la app móvil ejecute inmediatamente un pull completo (`GET /api/v1/sync/changes?since=0`) y restaure toda la información localmente.

---

## 4. Consideraciones de Seguridad Adicionales a Confirmar con Backend

1. **Inmutabilidad de llave pública:** Nunca sobreescribir `publicKeySpki` de un `deviceId` ya existente.
2. **Protección global en `/api/v1/*`:** En el Swagger actual, solo 6 endpoints (`Reports`, `Bank Statements` y `PUT /api/v1/devices/me/push-token`) tienen declarado `DeviceSignatureAuth`. Confirmar si el middleware `DEVICE_AUTH_ENABLED=true` ya protege el resto de rutas (`/sync/*`, `/transactions/*`, `/accounts/*`, `/catalogs/*`, `/budgets/*`) y reflejarlo en el OpenAPI.
3. **Firma sobre `multipart/form-data`:** Confirmar cómo valida el middleware `SHA256(rawBody)` en `POST /api/v1/bank-statements/upload` (si se calcula sobre el stream crudo completo del multipart o si usa hash de cuerpo vacío para multipart) antes de conectar la subida de PDF desde Android.
