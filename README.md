# AgentDesk

[![AgentDesk CI](https://github.com/tarunvamsivaka/AgentDesk/actions/workflows/ci.yml/badge.svg)](https://github.com/tarunvamsivaka/AgentDesk/actions/workflows/ci.yml)
[![Release](https://img.shields.io/badge/Release-v3.0.0-blue.svg)](https://github.com/tarunvamsivaka/AgentDesk/releases)
[![Security Policy](https://img.shields.io/badge/Security-Policy%20(SECURITY.md)-red.svg)](SECURITY.md)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%2010%2B%20(API%2029%2B)-green.svg)](https://developer.android.com)
[![Zero-Cloud Egress](https://img.shields.io/badge/Network%20Permissions-0%20(Zero--Cloud%20Egress)-success.svg)](docs/security/NON_NEGOTIABLE_CONSTRAINTS.md)
[![Database Encryption](https://img.shields.io/badge/Database-SQLCipher%20AES--256-blue.svg)](docs/guide/ARCHITECTURE.md)
[![Audit Receipts](https://img.shields.io/badge/Audit%20Receipts-AndroidKeyStore%20HMAC-blueviolet.svg)](docs/guide/ARCHITECTURE.md)

> **Lean, offline, software-first consumer assistant for Android (v3.0.0).**
> AgentDesk runs 100% on-device on 4 GB+ smartphones with an Adaptive Offline Tools Hub (10 built-in Wave 1–3 tools), instant OS actions (`CommandGateway`), fast-path messaging (`RemoteInput` / deep-link with mandatory confirmation), hybrid local document search (`HybridRetriever`), `:notif_listener` process isolation, and 4-tier RAM-adaptive budgets — with zero `BIND_ACCESSIBILITY_SERVICE`, zero `SYSTEM_ALERT_WINDOW`, and mathematical zero cloud egress.

---

## Architectural Invariants

Every subsystem and feature in AgentDesk is bound by seven non-negotiable architectural guarantees:

1. **Zero-Cloud Egress:** Exactly `0` network permissions (`android.permission.INTERNET`). Verified continuously in CI via `ZeroCloudEgressVerificationTest`. No cloud telemetry, no remote inference fallbacks, and no network sockets.
2. **SQLCipher Database Encryption at Rest:** The entire Room database (`agentdesk.db`) is encrypted using 256-bit AES SQLCipher (`net.zetetic:sqlcipher-android`) with CSPRNG passphrases wrapped in `AndroidKeyStore`.
3. **Cryptographic Auditability:** Every agent decision and tool execution is signed with an HMAC-SHA256 audit digest via `AndroidKeyStoreAuditReceiptSigner` using non-exportable hardware-backed keys, recorded immutably to `AuditDao`.
4. **Pre-Persistence PII Redaction:** Multi-stage linear-time scrubbing (`Redactor`) validates credit cards via Luhn checksum, isolates PEM private keys, scrubs cloud tokens, strips national IDs, and normalizes phone numbers prior to storage.
5. **Multi-Tier Local Inference & Transparency:** Queries execute through deterministic rules (Tier 0), Google AICore Prompt API / Gemini Nano (Tier 1), or embedded quantized SLMs (Tier 2), displaying active inference transparency chips in the UI.
6. **Streaming AEAD Encrypted Vault Backup:** Backup archives use Vault v2 format with 600,000 PBKDF2-HMAC-SHA256 iterations and 64 KB chunked AES-256-GCM AEAD streaming with monotonic chunk nonces.
7. **Policy & Consent Gating:** High-risk actions (`RiskLevel.HIGH` / `RiskLevel.MEDIUM`) are strictly intercepted by `PolicyEngine`, requiring explicit Human-in-the-Loop (HITL) approval via `ConfirmationParameterCard`.

---

## System Architecture

```mermaid
graph TD
    subgraph UI_Surface["OS Surface & UI Layer (:app)"]
        A1[MainActivity]
        A2[AssistantOverlayActivity - android.intent.action.ASSIST]
        A3[AgentDeskTileService - Quick Settings]
        A4[ShareReceiverActivity - System Shares]
        A5[ShortcutHelper - Dynamic Launcher Shortcuts]
    end

    subgraph Feature_Layer["Feature Layer (:feature:*)"]
        F1[:feature:chat - ChatScreen & ViewModel]
        F2[:feature:library - Document & Knowledge UI]
        F3[:feature:settings - AppLock, Vault & Rules Builder]
    end

    subgraph Domain_Layer["Orchestration & Intelligence"]
        D1[:agent - RuleEngine, PolicyEngine, CommandGateway, Task DAG, AiCorePromptApiEngine]
        D2[:tools - Alarm, Calendar, Dial, SMS, QuickNote, Settings]
        D3[:knowledge - HybridRetriever, LiteRtEmbeddingGenerator, Chunker, PdfTextExtractor]
    end

    subgraph Core_Layer["Core Foundations (:core:*)"]
        C1[:core:security - KeyStoreManager, AppLockManager, Redactor, VaultBackupManager]
        C2[:core:device - DeviceProfiler, ResourceGovernor]
        C3[:core:persistence - AgentDeskDatabase, Room DAOs, SQLCipher, FTS4]
        C4[:core:settings - DataStore Preferences & ConsentRepository]
        C5[:core:common - Domain Models, Result, RiskLevel, Enums]
    end

    UI_Surface --> Feature_Layer
    Feature_Layer --> Domain_Layer
    Domain_Layer --> Core_Layer
```

---

## 12-Module Architecture Breakdown

AgentDesk enforces a strict one-way dependency graph: `:app` &rarr; `:feature:*` &rarr; `:agent` / `:tools` / `:knowledge` &rarr; `:core:*`.

| Module | Architectural Layer | Key Responsibilities & Capabilities |
| :--- | :--- | :--- |
| **`:app`** | Application Shell | App bootstrap, Hilt dependency container, 4-tab adaptive navigation (`Chat`, `Tools`, `Library`, `Settings`), Material 3 Adaptive **Offline Tools Hub** (`ToolsHubScreen`, `ToolsHubViewModel`), `onTrimMemory` native ML eviction, gated system overlays (`AssistantOverlayActivity` with `FLAG_SECURE` and `LockScreen`), `FLAG_SECURE` Share Action Chooser (`ShareReceiverActivity` + `ShareTextActionClassifier`), process-isolated `AgentDeskNotificationListenerService` (`:notif_listener`), guaranteed offline voice (`OfflineVoiceController`), Quick Settings Tile (`AgentDeskTileService`), and dynamic launcher shortcuts. |
| **`:feature:chat`** | Feature UI | Conversational UI, 4 offline quick-action chips (`Scam check`, `Parse receipt`, `Study flashcards`, `Format JSON`), active inference tier chip (`Tier 0: Rules`, `Tier 1: Gemini Nano`, `Tier 2: Local SLM`), multi-step task DAG progress indicators, interactive confirmation approval cards, and offline voice dictation integration. |
| **`:feature:library`** | Feature UI | Document import center, index synchronization status, semantic document viewer, and local knowledge search. |
| **`:feature:settings`** | Feature UI | App lock PIN (6–8 digits with monotonic lockout)/Biometric configuration, user-defined custom prompt rules builder with live regex preview, hardware audit receipt viewer, and 64 KB streaming AEAD vault export/import. |
| **`:agent`** | Orchestration | `RuleEngine` regex fast-path (including 10 prefix-anchored Wave 1–3 offline tool intents) hydrated from Room `CustomRuleDao`, `PolicyEngine` security boundary (including `TIER_3_INTENTS` HITL confirmation for `REPLY_NOTIFICATION`), Tier 1 Google AICore via **ML Kit GenAI Prompt API (`1.0.0-alpha1`)** with token cache validation (>=600 tokens), Tier 2 local SLM via **MediaPipe Tasks GenAI (`0.10.35`)** for sideloaded `.task`/`.bin` models with cached SHA-256 & 120s idle eviction, and multi-step `TaskDao` execution DAG. |
| **`:tools`** | Execution | Production Android system tool suite (`AlarmTimerTool`, `CalendarEventTool`, `CommunicationTool`, `QuickNoteTool`, `SystemSettingsTool`, `AppLaunchTool`, `ContactResolver`), 10 offline Wave 1–3 tools (`ScamGuardTool`, `ReceiptLedgerTool`, `SmartOrganizerTool`, `StudyDigestTool`, `AudioMemoTool`, `MessageCommitmentTool`, `MultiDocDiffTool`, `VisualQaTool`, `PocketDevTool`, `ScreenshotMemoryTool`), `NotificationReplyTool` (`RemoteInput` + `NotificationReplyRegistry` LRU/TTL), `MessageSearchTool`, offline OCR (`DocumentScannerTool` via **ML Kit Text Recognition `16.0.1`** + `PdfRenderer` with 2048px downsampling), and offline voice (`VoiceAudioTool`). |
| **`:knowledge`** | Document Retrieval | Local multi-format text extractors (`PdfTextExtractor` with font `/ToUnicode` CMap decoding and multi-column ordering, `DocxTextExtractor`, `MarkdownTextExtractor`), `NotificationMessageIngestor` (zero-ML-load Room ingestion), 384-dim dense embeddings via **Google LiteRT (`1.4.1`)** with real WordPiece `vocab.txt` tokenization (`INT32`/`INT64`, honest `HEURISTIC_FALLBACK` when absent), paged cursor retrieval (`HybridRetriever`), and `IndexWorker`. |
| **`:core:security`** | Core Foundation | Hardware-backed Android KeyStore AES-256-GCM master key (`KeyStoreManager`), hardened PBKDF2 app lock with 6–8 digit PIN and monotonic lockout (`AppLockManager`), multi-stage linear PII scrubber (`Redactor`), and 64 KB streaming AEAD vault v2 (`VaultBackupManager`). |
| **`:core:device`** | Core Foundation | Hardware capability profiling (`DeviceProfiler`), dynamic tier evaluation (`DeviceTier`), and thermal/memory governor (`ResourceGovernor`). |
| **`:core:persistence`** | Core Foundation | Room `2.6.1` database (`v17`) encrypted at rest with 16 KB ELF-aligned SQLCipher (`net.zetetic:sqlcipher-android:4.6.1`, fail-closed on Android), continuous migrations (`v1 -> v17` including `MIGRATION_15_16` for `ExpenseEntryDao` and `CommitmentDao`, and `MIGRATION_16_17` dead-schema cleanup), `CapturedMessageDao`, `CustomRuleDao`, FTS4 full-text search, paged vector chunk tables, and fail-closed hardware-signed audit log persistence (`AuditDao`, `DefaultAuditKeyProvider`, `AndroidKeyStoreAuditReceiptSigner`). |
| **`:core:settings`** | Core Foundation | Proto/Preferences DataStore (`ConsentRepository`, `SuperAgentPreferencesRepository` opt-in messaging/call toggles), user consent state, custom rule configurations, and theme preferences. |
| **`:core:common`** | Core Foundation | Cross-cutting data contracts, domain models, risk levels (`RiskLevel`), tool definitions, and common extension functions. |

---

## Verified Targets & Hardware Benchmark Protocol

No unmeasured physical-device latency numbers are claimed in this document. JVM unit-test assertions and pending physical-device benchmark targets (see [Device Benchmark Protocol](docs/release/DEVICE_BENCHMARK_PROTOCOL.md)):

| Metric | Target / Assertion | Verification Status |
| :--- | :--- | :--- |
| **Zero-Cloud Egress & Privacy Permissions** | `0` `INTERNET`, `ACCESS_NETWORK_STATE`, `READ_SMS`, `READ_CALL_LOG`, `CALL_PHONE`, `BIND_ACCESSIBILITY_SERVICE` | **Verified** (`aapt2 dump permissions` on split `arm64-v8a` release APK) |
| **16 KB Page-Size & Lean Binary Footprint** | `6/6` `arm64-v8a` `.so` libs `PT_LOAD p_align >= 0x4000`; `53.64 MB` split release APK | **Verified** (`-PenableAbiSplits=true`, `SQLCipher 4.6.1`, `zipalign -c -P 16`) |
| **CI Unit, E2E & Instrumented Suites (12 Modules)** | All 5/5 GitHub Actions CI jobs green (Security/Lint/Semgrep, 12-module Unit/E2E, API 29 & API 35 Instrumented, Artifact Assembly) | **Verified** (`./gradlew testDebugUnitTest`, CI green on `main`) |
| **Deterministic Rule Engine (P99)** | `< 5.0 ms` (`RuleEngineStressTest`) | **Verified (JVM)** |
| **Redactor Scrub (10k / 50k chars)** | `< 200 ms` / `< 500 ms` (`RedactorStressTest`) | **Verified (JVM)** |
| **Hybrid RRF Search (5,000 chunks)** | `< 50 ms` (`HybridRetrieverTest`) | **Verified (JVM)** |
| **On-Device SLM / LiteRT / AICore Latency** | Measured on-device with sideloaded `.tflite` / `.task` / `.bin` in `filesDir/models/` | *Pending physical device benchmark via `DEVICE_BENCHMARK_PROTOCOL.md`* |
| **Cold App Startup & Frame Rendering (P95)** | `< 500 ms` startup / `< 16.6 ms` frame (`BaselineProfileTest`) | *Pending physical device benchmark via `DEVICE_BENCHMARK_PROTOCOL.md`* |

---

## Native Android OS Integration (`v3.0.0`)

AgentDesk integrates directly into native Android system surfaces:

* **Assistant Overlay Bottom-Sheet (`AssistantOverlayActivity`):** Handles `android.intent.action.ASSIST`. Intercepts power-button hold or navigation-corner swipes with synchronous `FLAG_SECURE` window protection and full-screen `LockScreen` authentication.
* **100% Guaranteed Offline Speech Recognition (`OfflineVoiceController`):** On Android 12+ (API 31+), instantiates `SpeechRecognizer.createOnDeviceSpeechRecognizer(context)` to guarantee offline recognition without network fallback, wiping audio buffers immediately after transcription.
* **Share Action Chooser & Quarantine (`ShareReceiverActivity`):** Presents a `FLAG_SECURE` offline action chooser sheet (`ShareTextActionClassifier`) for unlocked plain-text shares while sanitizing/quarantining incoming file streams (25 MB cap) and deferring execution to `MainActivity` when locked.
* **Isolated Notification Listener (`AgentDeskNotificationListenerService`):** Runs in `android:process=":notif_listener"` (`AD-014`) with `isIsolatedBackgroundProcess()` startup guarding and `onTrimMemory()` cleanup so background notification ingestion never loads main-process ML runtimes.
* **Quick Settings Tile (`AgentDeskTileService`):** Provides a 1-tap quick tile in the notification shade to launch the assistant or query quick actions without opening the full launcher app.
* **Dynamic Launcher Shortcuts (`ShortcutHelper`):** Exposes native app shortcuts on the home screen icon: *"Quick Note"*, *"Voice Command"*, and *"Search Library"*.
* **Hardware-Bound Biometric Security (`KeyStoreManager` & `AppLockManager`):** Hardware-isolated AES-256-GCM cipher binding with StrongBox/TEE protection and 6–8 digit PIN fallback with monotonic exponential lockout.
* **Streaming Encrypted Vault Backup v2 (`VaultBackupManager`):** Export encrypted notes and custom rules in 64 KB AES-256-GCM AEAD blocks with 600,000 PBKDF2 iterations.
* **Direct Calendar Fast-Path (`CalendarEventTool`):** High-speed direct calendar event creation via `ContentResolver` when `WRITE_CALENDAR` is granted, with graceful system intent fallback.

> *Note:* `AgentDeskAppWidgetProvider` and `AgentDeskCallScreeningService` (along with `:feature:health` and `:feature:onboarding`) were pruned in the 12-module rebuild (`cec9535c`).

---

## Security Hardening & Zero-Debt Architecture (`v3.0.0`, supersedes `v3.0.0-rc2`)

Current release `v3.0.0` (`versionCode = 18`, `AgentDeskDatabase` v16) builds on the `v3.0.0-rc2` hardening foundation:

* **Fail-Closed SQLCipher & Audit Keys:** Guaranteed 256-bit AES database encryption (`PersistenceModule`, SQLCipher `4.6.1`) and fail-closed `AndroidKeyStore` HMAC key provisioning (`DefaultAuditKeyProvider`) on Android devices (host JVM tests use unencrypted SQLite).
* **Side-Channel Resistant Receipts:** Constant-time `MessageDigest.isEqual` validation across all cryptographic HMAC-SHA256 audit digests.
* **Immutable Policy Engine Gating:** Mandatory re-evaluation of all user-confirmed intents before execution against the immutable `FORBIDDEN_INTENTS` set.
* **Overlay Biometric Lock:** `AssistantOverlayActivity` enforces dynamic `AppLockManager` challenge before displaying queries or actions.
* **Sideloaded On-Device AI Models:** Zero model weights are bundled in the APK/AAB. Users sideload `.tflite` (LiteRT embeddings) or `.task`/`.bin` (MediaPipe GenAI SLM) into `filesDir/models/` with SHA-256 and license verification; when absent, AgentDesk reports `HEURISTIC_FALLBACK` or Tier 0 deterministic rules honestly.
* **Continuous Verification:** All 5/5 GitHub Actions CI gates pass across all 12 modules (`ktlintCheck`, `lintDebug`, `semgrep`, unit & tiered E2E suites, API 29 & API 35 instrumented suites, and 16 KB ELF + zero-cloud egress verification).
* **Changelog:** Detailed version history is maintained in [CHANGELOG.md](CHANGELOG.md).

---

## Quickstart & Developer Guide

### 1. Requirements
* Android Studio Ladybug (2024.2.1+) or newer
* JDK 17 (Eclipse Temurin or Android Studio bundled OpenJDK)
* Android SDK 36 (API 36 platform & build-tools)
* Physical or virtual Android device running Android 10 (API 29) or higher

### 2. Clone & Build
```bash
# Clone the repository
git clone https://github.com/tarunvamsivaka/AgentDesk.git
cd AgentDesk

# Grant execution permissions (macOS / Linux)
chmod +x gradlew

# Build debug APK
./gradlew assembleDebug

# Build release APK (R8 minified)
./gradlew assembleRelease
```

### 3. Run Automated Quality & Security Gate
```bash
# Verify Zero-Cloud Egress Invariant
./gradlew :core:security:testDebugUnitTest --tests "com.agentdesk.core.security.ZeroCloudEgressVerificationTest"

# Run Android Lint static analysis
./gradlew lintDebug

# Run complete unit and tiered E2E test suites across all 12 modules
./gradlew testDebugUnitTest
```

### 4. Install & Launch Assistant Overlays
```bash
# Install debug APK on connected device
./gradlew installDebug

# Launch Main Activity
adb shell am start -n com.agentdesk.app.debug/com.agentdesk.app.MainActivity

# Test Native Assistant Overlay invocation
adb shell am start -a android.intent.action.ASSIST
```

---

## Release Signing & Integrity Verification

Official AgentDesk release builds are signed using APK Signature Scheme v2/v3 with an air-gapped, offline PKCS#12 release keystore (see [Release Signing Architecture](docs/release/RELEASE_SIGNING.md)).

### Official Release Certificate Fingerprints
Populate these fingerprints from your air-gapped PKCS#12 release keystore after generating it outside the repository with `scripts/generate_release_keystore.bat` (or `.sh`) and verifying the signed APK:
* **SHA-256:** `<PENDING_AIRGAPPED_KEYSTORE_GENERATION>`
* **SHA-1:** `<PENDING_AIRGAPPED_KEYSTORE_GENERATION>`

### Binary Verification Command
Verify any distributed release APK against the official signing certificate:
```bash
apksigner verify --verbose --print-certs app-release.apk
```
Ensure the printed `Signer #1 certificate SHA-256 digest` matches the fingerprint above and `Verified using v2/v3 scheme` reports `true`.

---

## Documentation Index

* [Project Folder Map](PROJECT_MAP.md) — Plain-English guide to every folder and screen

### Guides & Architecture (`docs/guide/`)
* [End-User Guide & Feature Manual](docs/guide/USER_GUIDE.md)
* [Offline Model & Super-Agent Setup Guide](docs/guide/MODEL_SETUP.md)
* [Architecture Deep Dive](docs/guide/ARCHITECTURE.md)
* [Scaling Strategy & 50,000 Chunk Retrieval](docs/guide/SCALING_STRATEGY.md)
* [Full-Scale Development Plan](docs/guide/FULL_SCALE_DEVELOPMENT_PLAN.md)
* [Progress Ledger & Strategic Milestone Spine](docs/guide/PROGRESS_LEDGER.md)

### Privacy, Security & Compliance (`docs/security/`)
* [Security Policy & Responsible Disclosure](SECURITY.md)
* [Production Privacy Policy (GDPR / DPDP / CCPA)](docs/security/PRIVACY_POLICY.md)
* [Google Play Data Safety Declarations](docs/security/DATA_SAFETY.md)
* [Android Permissions Justification](docs/security/PERMISSIONS_JUSTIFICATION.md)
* [Non-Negotiable Constraints & Security Boundaries](docs/security/NON_NEGOTIABLE_CONSTRAINTS.md)
* [Threat Model & Capability Architecture](docs/security/THREAT_MODEL.md)
* [Security Assessment Report & Cryptographic Proofs](docs/security/SECURITY_ASSESSMENT.md)

### Releases, Signing & QA (`docs/release/`)
* [Production Release & Operations Runbook](docs/release/RELEASE_RUNBOOK.md)
* [Release Signing & Key Management](docs/release/RELEASE_SIGNING.md)
* [Reproducible Builds & Deterministic Verification](docs/release/REPRODUCIBLE_BUILDS.md)
* [Android Production Checklist](docs/release/ANDROID_PRODUCTION_CHECKLIST.md)
* [Device Benchmark Protocol & Hardware Profiling](docs/release/DEVICE_BENCHMARK_PROTOCOL.md)
* [QA Test Matrix & Tiered E2E Suites](docs/release/QA_TEST_MATRIX.md)
