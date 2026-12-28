# Tenaza v0.2.0 — Arquitectura de Pruebas y Checklist QA

**Fecha:** 2026-12-28  
**Rama:** `feat/v0.2-upgrade` (`/home/casa/Projects/tenaza`)  
**Dispositivo físico probado:** Huawei MediaPad T5 (`AGS2-W09`, Android 8.0 / API 26, `arm64-v8a`)  
**Gateway de prueba:** OpenClaw `2026.12.18` (protocolo v4, instancia aislada `--dev`)

---

## 1. Arquitectura de Pruebas Implementada

La suite queda integrada de forma permanente y reproducible en el repositorio en **3 capas**:

1. **Capa 1 — Tests Unitarios de Protocolo y Criptografía (`app/src/test/java/com/tenaza/ProtocolV4Test.kt`):**
   - Firma Ed25519 v3, huella SHA-256 `deviceId` y prioridad de `deviceToken`.
   - Parsing de `connect.challenge` (con `ts`), `hello-ok` v4 (`protocol=4`, `snapshot`, `policy`) y errores tipados (`PAIRING_REQUIRED`, `AUTH_TOKEN_MISMATCH`, `UNAVAILABLE` con `retryAfterMs`).
   - Streaming protocolo v4 (`delta` snapshot + `deltaText` incremental + `replace=true`).
2. **Capa 2 — Tests de Contratos de Features (`app/src/test/java/com/tenaza/FeatureContractsTest.kt`):**
   - Validación y normalización de URLs (localhost, LAN, Tailscale, upgrade automático a `wss://` en hosts públicos, rechazo de espacios/esquemas inválidos).
   - Extracción de texto multi-bloque en Chat/Arena (ignorando `thinking` y `toolCall`) y `errorDetail` con `providerErrorMessagePreview`.
   - Contratos de aprobaciones v4 (`exec.approval.requested` y `exec.approval.resolved`), `cron.list` y límites de `ReconnectPolicy`.
3. **Capa 3 — Script E2E Reproducible en Tablet Física (`scripts/e2e_tablet_qa.sh`):**
   - Levanta un gateway OpenClaw aislado (`OPENCLAW_STATE_DIR=/tmp/tenaza-e2e-gateway`) con 2 agentes (`Alpha` y `Beta`), configura `adb reverse`, recorre todas las pantallas de la app, captura screenshots y valida `logcat` sin crashes ni errores fatales, limpiando todo al salir.

**Comandos de ejecución:**
```bash
ANDROID_HOME=/home/casa/Android/Sdk ./gradlew testDebugUnitTest assembleDebug
bash scripts/e2e_tablet_qa.sh U8BBB20430100613 19877
```

---

## 2. Checklist Funcional y de UX (Estado Verificado)

### Conexión, Seguridad y Protocolo v4
- [x] **Handshake protocolo v4 (`minProtocol=3, maxProtocol=4`)** — **PASS (E2E real en tablet):** `Handshake OK: gateway=2026.12.18 protocol=4 scopes=[operator.admin, operator.read, operator.write, operator.approvals, operator.cron, operator.pairing]`.
- [x] **Firma Ed25519 usando `challenge.ts`** — **PASS (Unit + E2E real):** evita rechazos por desfase de reloj en dispositivos Android.
- [x] **Validación y normalización de URLs (LAN, Tailscale, TLS público)** — **PASS (Unit):** cubre `ws://`, `wss://`, `http://`, `https://`, Tailscale `100.x.y.z` y rechazo de entradas inválidas.
- [x] **Clasificación de errores de pairing/auth/reconexión** — **PASS (Unit):** pausa reconexión automática ante `PAIRING_REQUIRED` / `AUTH_TOKEN_MISMATCH` y muestra mensaje legible.
- [x] **Build en clones limpios sin `keystore.properties`** — **FIXED & PASS:** corregido `app/build.gradle.kts` (antes fallaba al compilar desde GitHub).
- [x] **Licencia Apache-2.0 incluida** — **FIXED & PASS:** añadido archivo `LICENSE` en la raíz del repo.

### Dashboard y Centro de Aprobaciones
- [x] **Estado del Gateway y Uptime** — **FIXED & PASS (E2E real):** muestra `Gateway Online · v2026.12.18` y `Uptime: 18s` (o `Protocol v4 · Ready` cuando `uptimeMs == 0`; eliminado `"Uptime desconocido"`).
- [x] **Carga de agentes con OpenClaw 2026.12+ (`agents.entries`)** — **FIXED & PASS (E2E real):** `AgentLoader.kt` actualizado para leer `config.agents.entries` además de `agents.list` legacy; muestra emojis y modelos reales (`🤖 Alpha · gpt-6.2-sol`, `⚡ Beta · gemini-4-neon`).
- [x] **Centro de Aprobaciones en vivo (`Pending Approvals`)** — **PASS (Unit + E2E RPC):** `exec.approval.list ok=true` en Dashboard; soporta eventos `exec.approval.requested` / `exec.approval.resolved` y botones `Allow once` / `Deny` (`exec.approval.resolve`).
- [x] **Tarjetas navegables de Arena y Crons** — **PASS (E2E real):** acceso directo desde Dashboard a Arena y Crons.

### Detalle de Agente
- [x] **Configuración, modelo, workspace y archivos** — **FIXED & PASS (E2E real):** `agents.files.list ok=true`, `sessions.list ok=true`; corregido Spanglish (`Model`, `Heartbeat: Not configured`, `Workspace files`, `Recent sessions`).
- [x] **Atajo `Chat with <Agent>`** — **PASS (E2E visual):** botón destacado visible y funcional.

### Chat 1-a-1
- [x] **Selector de agentes sin duplicados ni Spanglish** — **FIXED & PASS (E2E real):** eliminado el título duplicado `"Selecciona un agente"` y unificado en inglés (`Chat` / `Choose an agent`).
- [x] **Botón atrás en conversación** — **FIXED & PASS:** corregido bug en `ChatScreen.kt` que llamaba a `selectAgent("", "")` en vez de `clearAgent()`.
- [x] **Streaming protocolo v4 y mensajes multi-bloque** — **PASS (Unit):** `ChatStreamParser` soporta `deltaText` incremental, `replace=true`, `thinking`/`toolCall` previos y `errorDetail`.

### Multi-Agent Arena
- [x] **Pestaña dedicada en la barra principal** — **PASS (E2E real):** barra inferior de 5 pestañas (`Dashboard · Chat · Arena · Crons · Settings`).
- [x] **Setup multiagente (2 a 6 agentes)** — **PASS (E2E real):** carga agentes con emoji y modelo, habilita lanzamiento a partir de 2 participantes.
- [x] **Chips rápidos de `@mención` y exportar transcripción** — **PASS (Compilado + Unit):** chips `@all` y `@agente` en 1 toque + botón `Copy transcript` en Markdown.

### Crons
- [x] **Listado incluyendo desactivados (`includeDisabled: true`)** — **PASS (E2E real):** `cron.list ok=true`.
- [x] **Toggle activar/desactivar (`cron.update` con `patch: { enabled }`)** — **FIXED & PASS (Compilado + contrato v4):** corregido el payload de `cron.update`.
- [x] **Estado vacío y diálogos en inglés limpio** — **PASS (E2E real):** `No cron jobs configured`, `Delete cron job`.

### Settings y Apariencia (Auditoría UX)
- [x] **Estado de conexión, protocolo y scopes** — **PASS (E2E real):** muestra `Connected`, notificaciones y bloqueo biométrico.
- [x] **Modo Oscuro / Claro / Sistema en vivo** — **PASS (E2E real en tablet):** verificado visualmente en `07-settings-light.png` y `08-settings-dark.png`, contraste y legibilidad limpios.
- [x] **Consistencia de idioma y navegación** — **FIXED & PASS:** eliminados todos los textos en Spanglish detectados en la auditoría visual de las 8 pantallas.

---

## 3. Verificación Final en Vivo (Mock OpenClaw v4 Gateway sobre Tablet Física)
Ejecutada en tablet física (`U8BBB20430100613`) mediante `scripts/mock_v4_gateway.mjs`, `scripts/e2e_mock_live.sh` y `scripts/e2e_arena_live.sh`:
- [x] **Pending Approvals en vivo (`Allow once`):** tarjeta visible en Dashboard + botón `Allow once` confirmado en servidor (`approvalResolved=true, decision=allow-once`).
- [x] **Chat 1-a-1 streaming v4:** `chat.send` → `delta` snapshot (con bloque `thinking` ignorado) + `deltaText` incremental + `final` (`chatStreamed=true`).
- [x] **Multi-Agent Arena con 2 agentes en paralelo:** `Alpha` y `Beta` respondiendo en paralelo (`arenaParallelStreamed=2`), chips `@all`/`@Alpha`/`@Beta` y botón `Copy transcript` verificados visualmente.
- [x] **Toggle de Crons en vivo:** `cron.list` (`includeDisabled: true`) + `cron.update` con `patch: { enabled: false }` (`cronUpdatedWithPatch=true`).
- [x] **Build de release firmada (`assembleRelease`):** firmada con el keystore original de `v0.1.0` (actualización compatible sin desinstalar) y verificada por SHA-256.
- [ ] **Nota de hardware:** el escaneo óptico de QR con cámara física depende de apuntar la cámara a un código QR impreso/en pantalla; el parser de payload y el emparejado manual están verificados.
