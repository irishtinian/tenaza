# Tenaza

**Your OpenClaw AI agents, in your pocket.**

[![Release](https://img.shields.io/github/v/release/irishtinian/tenaza?color=6750A4)](https://github.com/irishtinian/tenaza/releases)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-8.0%2B-green.svg)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1-purple.svg)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack_Compose-Material_3-4285F4.svg)](https://developer.android.com/jetpack/compose)

Tenaza is a native Android remote control for self-hosted [OpenClaw](https://github.com/openclaw/openclaw) gateways (**OpenClaw 2026.12+ / Protocol v4**, with v3 backwards compatibility). Run parallel multi-agent debates in **Arena**, approve or deny pending actions live from your **Dashboard**, chat with streaming agents, and toggle cron jobs on the go — all secured with Ed25519 device authentication and optional biometric lock.

---

## What's New in v0.2.0

- **OpenClaw Protocol v4 (2026.12+):** Full `minProtocol=3..maxProtocol=4` handshake negotiation, `challenge.ts` clock-skew-safe signing, `deviceToken` support, and keyed `agents.entries` config loading.
- **Multi-Agent Arena in Main Navigation:** Promoted to a first-class tab alongside Dashboard, Chat, Crons, and Settings, with 1-tap `@all` / `@agent` mention chips and **Copy transcript** (Markdown) export.
- **Live Pending Approvals Center:** View and resolve `exec.approval.requested` requests directly on the Dashboard (**Allow once** / **Deny** via `exec.approval.resolve`) in addition to push notifications.
- **Protocol v4 Streaming & Multi-Block Support:** Handles incremental `deltaText` appends, `replace=true`, multi-block responses (skipping `thinking` / `toolCall` blocks), and rich provider error previews.
- **Cron Management Fixes:** `cron.list` now includes disabled jobs (`includeDisabled: true`) and toggles use the v4 `cron.update` `patch: { enabled }` schema.
- **Polished English UI & Clean Source Builds:** Unified English interface across all screens (Light / Dark / System themes), Apache-2.0 `LICENSE` file included, and clean `./gradlew assembleDebug` builds without requiring private signing files.

---

## Screenshots

| Dashboard & Live Pending Approvals | Multi-Agent Arena (Parallel Streaming) | Dark Mode Settings |
|---|---|---|
| ![Dashboard & Approvals](docs/screenshots/dashboard-approvals.png) | ![Multi-Agent Arena](docs/screenshots/arena-live.png) | ![Dark Mode Settings](docs/screenshots/settings-dark.png) |

---

## Features

### Dashboard & Live Approvals
- Gateway health status, version, negotiated protocol, and uptime
- **Pending Approvals** section with real-time **Allow once** / **Deny** controls
- Quick-launch cards for **Multi-Agent Arena** and **Scheduled Crons**
- Channel connection status (e.g., Telegram) and per-agent token/cost summary
- Full agent directory with emoji, primary model, and fallback chain

### Multi-Agent Arena
- Select **2 to 6 agents** to compare or debate in parallel
- 1-tap mention chips (`@all`, `@AgentName`) for targeted or broadcast prompts
- Real-time parallel streaming with color-coded agent bubbles
- **Copy transcript** button to export the entire multi-agent session as Markdown

### Chat
- 1-on-1 real-time streaming conversation with any configured agent
- Conversation history loading and clean session switching
- Instant abort controls while generating

### Cron Management
- View all enabled and disabled cron jobs with schedule, status, and last run time
- Enable or disable jobs with a single toggle (`cron.update` patch)
- Trigger immediate execution (**Run Now**) or delete with confirmation

### Agent Detail
- Inspect agent model, heartbeat interval, and workspace path
- Read-only workspace file browser (`SOUL.md`, `MEMORY.md`, etc.)
- Recent session history and 1-tap **Chat with Agent** shortcut

### Security & Connectivity
- Ed25519 device identity (BouncyCastle) with `challenge.ts` signing
- Encrypted credential storage (DataStore + Google Tink)
- Optional biometric lock (fingerprint, face, or device PIN)
- Automatic TLS upgrade (`wss://`) for public hosts while allowing `ws://` on localhost, LAN, and Tailscale (`100.64.0.0/10`)
- Smart URL validation & auto-normalization (supports `ws://`, `wss://`, `http://`, `https://`, or bare `host:port`)

---

## Quick Start

### Prerequisites
- Android **8.0+** (API 26)
- A self-hosted **OpenClaw Gateway** (v2026.12+ recommended; v3 compatible)
- Your gateway auth token

### Installation
1. Download `tenaza-v0.2.0.apk` from [GitHub Releases](https://github.com/irishtinian/tenaza/releases/latest).
2. Open Tenaza and tap **Enter URL manually** (or scan a pairing QR code).
3. Enter your gateway URL (e.g. `ws://192.168.1.10:18789`, `ws://100.x.y.z:18789`, or `wss://gw.yourdomain.com`) and auth token.
4. Tenaza authenticates with its generated Ed25519 device identity and loads your Dashboard.

---

## Remote Access

| Method | Cost | Difficulty | Security | Works behind CGNAT |
|---|---|---|---|---|
| **Tailscale** (Recommended) | Free | Easy | Encrypted WireGuard mesh | Yes |
| **Cloudflare Tunnel** | Free | Medium | TLS + Cloudflare edge | Yes |
| **VPS Reverse Proxy** | ~$5/mo | Advanced | Self-managed TLS | Yes |

---

## Building & Testing from Source

### Requirements
- Android SDK (API 36) and **JDK 17+** (tested with OpenJDK 21)

```bash
# Run unit & feature contract tests
./gradlew testDebugUnitTest

# Build debug APK (works out of the box without keystore.properties)
./gradlew assembleDebug
```

See [QA_CHECKLIST_v0.2.0.md](QA_CHECKLIST_v0.2.0.md) for the full 3-layer test architecture and physical device verification results.

---

## License

Licensed under the [Apache License 2.0](LICENSE).
