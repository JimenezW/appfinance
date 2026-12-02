# Ajustes y Validaciones Requeridas en Backend (`backFinanceApp`)

> **Servidor actual:** `https://backfinanceapp-dev.onrender.com`  
> **Swagger UI:** `https://backfinanceapp-dev.onrender.com/docswg`  
> **Esquema de seguridad elegido:** **Opción A — Firma ECDSA P-256 por dispositivo + Enrolamiento controlado de un solo uso**.

Este documento detalla todo lo que se debe **validar** y **ajustar** en el backend desplegado en Render para proteger la comunicación con la app móvil *Mis Finanzas* (sin necesidad de login con usuario/contraseña).

---

## 1. Variables de Entorno a Validar en Render

Verificar en el dashboard de Render (**Environment**) que estén configuradas las siguientes variables:

| Variable | Valor recomendado (`dev` / `prod`) | Propósito |
| :--- | :--- | :--- |
| `NODE_ENV` | `production` (en entorno productivo) | Activa validaciones estrictas de seguridad. |
| `DEVICE_AUTH_ENABLED` | `true` | **Crítico.** Obliga a que todas las rutas `/api/v1/*` validen firma ECDSA P-256 (`X-Device-Id`, `X-Timestamp`, `X-Nonce`, `X-Signature`). |
| `ENFORCE_HTTPS` | `true` | Rechaza tráfico HTTP sin cifrar (respetando `X-Forwarded-Proto: https` detrás del proxy de Render). |
| `TRUST_PROXY` | `1` (o `true`) | Necesario en Render para que `req.protocol`, `req.ip` y el rate-limiter funcionen correctamente detrás del reverse proxy. |
| `SWAGGER_ENABLED` | `false` en `prod` (o protegido con Basic Auth / Admin Auth) | Evita exponer `/docswg` y `/api/v1/openapi.json` públicamente en producción. |
| `DEVICE_ENROLLMENT_TOKEN` | Secreto aleatorio fuerte (solo si se usa modo token estático temporal) | En la **Opción A completa**, se reemplaza por códigos de un solo uso emitidos desde el Admin Web (ver sección 2). |

---

## 2. Flujo de Enrolamiento Controlado (Opción A)

La app móvil ya implementa:
- Generación de `deviceId` (UUIDv4) y par de llaves ECDSA P-256 (`secp256r1`) dentro de `AndroidKeyStore`.
- Envío de `X-Device-Public-Key`, `X-Enrollment-Token` y `X-Device-Label` **únicamente mientras el dispositivo no esté enrolado** (`isDeviceEnrolled = false`).
- Eliminación automática del código de vinculación de SQLite local en cuanto el servidor responde `2xx` (el usuario ya no vuelve a verlo ni enviarlo).

### Ajustes recomendados en el Backend

1. **Códigos de vinculación de un solo uso (One-Time Enrollment Tokens):**
   - Crear tabla/colección `device_enrollment_tokens`:
     - `tokenHash` (SHA-256 del código, nunca guardar en texto plano)
     - `expiresAt` (TTL sugerido: **10 minutos**)
     - `usedAt` (`null` hasta que se consuma)
     - `usedByDeviceId` (`null` hasta que se consuma)
     - `createdBy` / `label`
   - Endpoint administrativo (protegido para el Admin Web):
     - `POST /api/v1/admin/enrollment-tokens` → genera un código corto legible (ej. `ABCD-1234-EFGH`) con TTL de 10 min y lo muestra una sola vez en el Admin Web.
   - En el middleware `DeviceSignatureAuth` durante el primer contacto de un `X-Device-Id` desconocido:
     - Validar que `X-Enrollment-Token` corresponda a un registro activo (`usedAt IS NULL` y `expiresAt > now()`).
     - Si el código no existe o ya fue usado → responder `403` con `error.code = "INVALID_ENROLLMENT_TOKEN"`.
     - Si el código expiró → responder `403` con `error.code = "ENROLLMENT_TOKEN_EXPIRED"`.
     - Si es válido → registrar el dispositivo (`deviceId`, `publicKeySpki`, `label`, `status = ACTIVE`), marcar `usedAt = now()` y `usedByDeviceId = deviceId` de forma atómica, y permitir la petición.

2. **Alternativa / Complemento — Aprobación manual desde Admin Web:**
   - Si prefieres no generar códigos previos, el primer contacto puede registrar el dispositivo en estado `PENDING_APPROVAL` y responder `403` con `error.code = "DEVICE_PENDING_APPROVAL"`.
   - Desde el Admin Web se aprueba el `deviceId` (cambiando estado a `ACTIVE`) o se revoca (`REVOKED`).
   - La app móvil ya muestra mensajes específicos para `DEVICE_PENDING_APPROVAL`, `ENROLLMENT_TOKEN_EXPIRED`, `INVALID_ENROLLMENT_TOKEN` y `DEVICE_REVOKED`.

3. **Gestión de dispositivos en Admin Web:**
   - Listar dispositivos enrolados (`deviceId`, `label`, `enrolledAt`, `lastSeenAt`, `status`).
   - Botón **Revocar dispositivo** → cambia estado a `REVOKED`. En la siguiente petición, el middleware responde `403` con `error.code = "DEVICE_REVOKED"` y la app móvil detiene la sincronización automática.

---

## 3. Validaciones Criptográficas y de Seguridad en el Middleware

Confirmar que el middleware `DeviceSignatureAuth` en `backFinanceApp` cumpla exactamente con el contrato implementado por [`DeviceSignatureInterceptor`](file:///home/antigravity/JimenezW/appfinance/app/src/main/java/com/example/data/security/DeviceSignatureInterceptor.kt):

1. **Mensaje canónico exacto:**
   ```text
   {METHOD}|{PATH_AND_QUERY}|{deviceId}|{timestampMillis}|{nonce}|{bodySha256}
   ```
   - `METHOD`: en mayúsculas (`GET`, `POST`, `PUT`, `DELETE`).
   - `PATH_AND_QUERY`: ruta codificada + `?query` si existe (ej. `/api/v1/sync/changes?since=0`).
   - `bodySha256`: SHA-256 hexadecimal en minúsculas del `rawBody` exacto en UTF-8 (para `GET`/`DELETE` sin cuerpo: `e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855`).
   - **Importante en Express/Fastify/NestJS:** capturar los bytes crudos del body (`rawBody`) antes de parsear JSON; si se vuelve a serializar `JSON.stringify(req.body)` la firma puede fallar por orden de llaves o espacios.
2. **Ventana de tiempo (`X-Timestamp`):**
   - Permitir ±5 minutos (`300_000 ms`). Si excede → `401 TIMESTAMP_EXPIRED`.
3. **Anti-Replay (`X-Nonce`):**
   - Rechazar nonces repetidos por `(deviceId, nonce)` dentro de una ventana de 10 minutos → `401 REPLAY_DETECTED`.
4. **Firma (`X-Signature`):**
   - Verificar `SHA256withECDSA` (formato DER en Base64) contra la llave pública SPKI DER guardada en BD para ese `deviceId`.
   - Ignorar `X-Device-Public-Key` en peticiones posteriores al enrolamiento (nunca sobreescribir la llave pública de un dispositivo ya enrolado).
5. **Aislamiento de datos:**
   - Todas las consultas y mutaciones de transacciones, presupuestos, catálogos de usuario y reportes PDF deben filtrarse por el `deviceId` autenticado en el middleware (nunca confiar únicamente en un `deviceId` enviado dentro del body JSON).

---

## 4. Endurecimiento de Infraestructura (Render)

- **Rate limiting:**
  - General `/api/v1/*`: `120 req/min` por `X-Device-Id` e IP → responder `429 RATE_LIMIT_EXCEEDED` (la app aplica *exponential backoff* automático).
  - Enrolamiento (primer contacto): límite más estricto (ej. `5 intentos / 15 min` por IP) para evitar fuerza bruta sobre códigos de vinculación.
- **Protección de Swagger (`/docswg` y `/api/v1/openapi.json`):**
  - En `dev` puede mantenerse activo (idealmente con Basic Auth).
  - En `prod`, deshabilitarlo completamente (`SWAGGER_ENABLED=false`).
- **CORS:**
  - Restringir `Access-Control-Allow-Origin` únicamente al dominio del Administrador Web (la app móvil Android nativa no requiere CORS).
- **Cabeceras de seguridad:**
  - Activar `helmet` / HSTS (`Strict-Transport-Security`), `X-Content-Type-Options: nosniff`.
- **Cold Start en Render:**
  - La app móvil ya ajustó los timeouts de `OkHttpSyncTransport` a `45s` conexión / `60s` lectura para tolerar el arranque en frío del plan gratuito de Render.

---

## 5. Checklist Rápido de Pruebas de Validación

1. **Petición sin cabeceras a `/api/v1/sync/changes?since=0`:** debe devolver `401`.
2. **Primer contacto con código inválido:** debe devolver `403 INVALID_ENROLLMENT_TOKEN`.
3. **Primer contacto con código válido de un solo uso:** debe devolver `200`, registrar el dispositivo y marcar el código como usado.
4. **Reutilización del mismo código desde otro `deviceId`:** debe devolver `403 INVALID_ENROLLMENT_TOKEN`.
5. **Reenvío exacto de una petición ya firmada (mismo `X-Nonce`):** debe devolver `401 REPLAY_DETECTED`.
6. **Petición con `X-Timestamp` de hace 10 minutos:** debe devolver `401 TIMESTAMP_EXPIRED`.
7. **Revocación del dispositivo en BD/Admin Web:** la siguiente petición debe devolver `403 DEVICE_REVOKED`.
8. **Descarga de PDF (`/api/v1/reports/financial.pdf?periodKey=...`):** debe validar firma ECDSA igual que los endpoints JSON.
