# AgentDesk

[![AgentDesk CI](https://github.com/tarunvamsivaka/AgentDesk/actions/workflows/ci.yml/badge.svg)](https://github.com/tarunvamsivaka/AgentDesk/actions/workflows/ci.yml)
[![Release](https://img.shields.io/badge/Release-v3.0.0--rc2-blue.svg)](https://github.com/tarunvamsivaka/AgentDesk/releases)
[![Security Policy](https://img.shields.io/badge/Security-Policy%20(SECURITY.md)-red.svg)](SECURITY.md)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%2010%2B%20(API%2029%2B)-green.svg)](https://developer.android.com)
[![Zero-Cloud Egress](https://img.shields.io/badge/Network%20Permissions-0%20(Zero--Cloud%20Egress)-success.svg)](docs/NON_NEGOTIABLE_CONSTRAINTS.md)
[![Database Encryption](https://img.shields.io/badge/Database-SQLCipher%20AES--256-blue.svg)](docs/ARCHITECTURE.md)
[![Audit Receipts](https://img.shields.io/badge/Audit%20Receipts-AndroidKeyStore%20HMAC-blueviolet.svg)](docs/ARCHITECTURE.md)

> **Lean, offline, software-first consumer assistant for Android (v3.0.0-rc2).**
> AgentDesk runs 100% on-device on 4 GB+ smartphones with instant OS actions (`CommandGateway`), fast-path messaging (`RemoteInput` / deep-link with mandatory confirmation), hybrid local document search (`HybridRetriever`), and 4-tier RAM-adaptive budgets — with zero `BIND_ACCESSIBILITY_SERVICE`, zero `SYSTEM_ALERT_WINDOW`, and mathematical zero cloud egress.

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
        A4[AgentDeskAppWidgetProvider - Home Widget]
        A5[ShareReceiverActivity - System Shares]
        A6[ShortcutHelper - Dynamic Launcher Shortcuts]
    end

    subgraph Feature_Layer["Feature Layer (:feature:*)"]
        F1[:feature:chat - ChatScreen & ViewModel]
        F2[:feature:library - Document & Knowledge UI]
        F3[:feature:health - Device Metrics & Diagnostics]
        F4[:feature:settings - AppLock, Vault & Rules Builder]
        F5[:feature:onboarding - First-Run Consent & Permissions]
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

## 14-Module Architecture Breakdown

AgentDesk enforces a strict one-way dependency graph: `:app` &rarr; `:feature:*` &rarr; `:agent` / `:tools` / `:knowledge` &rarr; `:core:*`.

| Module | Architectural Layer | Key Responsibilities & Capabilities |
| :--- | :--- | :--- |
| **`:app`** | Application Shell | App bootstrap, Hilt dependency container, `onTrimMemory` native ML eviction, gated system overlays (`AssistantOverlayActivity` with `FLAG_SECURE` and `LockScreen`), gated share routing (`ShareReceiverActivity`), opt-in `AgentDeskNotificationListenerService`, opt-in `AgentDeskCallScreeningService`, guaranteed offline voice (`OfflineVoiceController`), Quick Settings Tile (`AgentDeskTileService`), AppWidget, and dynamic launcher shortcuts. |
| **`:feature:chat`** | Feature UI | Conversational UI, active inference tier chip (`Tier 0: Rules`, `Tier 1: Gemini Nano`, `Tier 2: Local SLM`), multi-step task DAG progress indicators, interactive confirmation approval cards, and offline voice dictation integration. |
| **`:feature:library`** | Feature UI | Document import center, index synchronization status, semantic document viewer, and local knowledge search. |
| **`:feature:health`** | Feature UI | Real-time device health dashboard (battery thermals, memory pressure, internal storage stats, and battery optimization state). |
| **`:feature:settings`** | Feature UI | App lock PIN (6–8 digits with monotonic lockout)/Biometric configuration, user-defined custom prompt rules builder with live regex preview, hardware audit receipt viewer, and 64 KB streaming AEAD vault export/import. |
| **`:feature:onboarding`** | Feature UI | First-run privacy consent wizard, transparent permission onboarding, and zero-egress architecture verification display. |
| **`:agent`** | Orchestration | `RuleEngine` regex fast-path hydrated from Room `CustomRuleDao`, `PolicyEngine` security boundary (including `TIER_3_INTENTS` HITL confirmation for `REPLY_NOTIFICATION`), Tier 1 Google AICore via **ML Kit GenAI Prompt API (`1.0.0-alpha1`)** with token cache validation (>=600 tokens), Tier 2 local SLM via **MediaPipe Tasks GenAI (`0.10.35`)** for sideloaded `.task`/`.bin` models with cached SHA-256 & 120s idle eviction, `SkillSandbox` with signed audit chaining, and multi-step `TaskDao` execution DAG. |
| **`:tools`** | Execution | Production Android system tool suite (`AlarmTimerTool`, `CalendarEventTool`, `CommunicationTool`, `QuickNoteTool`, `SystemSettingsTool`, `AppLaunchTool`, `ContactResolver`), `NotificationReplyTool` (`RemoteInput` + `NotificationReplyRegistry` LRU/TTL), `MessageSearchTool`, offline OCR (`DocumentScannerTool` via **ML Kit Text Recognition `16.0.1`** + `PdfRenderer` with 2048px downsampling), and offline voice (`VoiceAudioTool` via offline `TextToSpeech` + `SpeechRecognizer.createOnDeviceSpeechRecognizer`). |
| **`:knowledge`** | Document Retrieval | Local multi-format text extractors (`PdfTextExtractor` with font `/ToUnicode` CMap decoding and multi-column ordering, `DocxTextExtractor`, `MarkdownTextExtractor`), `NotificationMessageIngestor` (zero-ML-load Room ingestion), 384-dim dense embeddings via **Google LiteRT (`1.0.1`)** with real WordPiece `vocab.txt` tokenization (`INT32`/`INT64`, honest `HEURISTIC_FALLBACK` when absent), paged cursor retrieval (`HybridRetriever`), and `IndexWorker`. |
| **`:core:security`** | Core Foundation | Hardware-backed Android KeyStore AES-256-GCM master key (`KeyStoreManager`), hardened PBKDF2 app lock with 6–8 digit PIN and monotonic lockout (`AppLockManager`), multi-stage linear PII scrubber (`Redactor`), and 64 KB streaming AEAD vault v2 (`VaultBackupManager`). |
| **`:core:device`** | Core Foundation | Hardware capability profiling (`DeviceProfiler`), dynamic tier evaluation (`DeviceTier`), and thermal/memory governor (`ResourceGovernor`). |
| **`:core:persistence`** | Core Foundation | Room `2.6.1` database (`v15`, 29 entities) encrypted at rest with 16 KB ELF-aligned SQLCipher (`net.zetetic:sqlcipher-android:4.6.1`, fail-closed on Android), continuous migrations (`v1 -> v15`), `CapturedMessageDao`, `CustomRuleDao`, FTS4 full-text search, paged vector chunk tables, and fail-closed hardware-signed audit log persistence (`AuditDao`, `DefaultAuditKeyProvider`, `AndroidKeyStoreAuditReceiptSigner`). |
| **`:core:settings`** | Core Foundation | Proto/Preferences DataStore (`ConsentRepository`, `SuperAgentPreferencesRepository` opt-in messaging/call toggles), user consent state, custom rule configurations, and theme preferences. |
| **`:core:common`** | Core Foundation | Cross-cutting data contracts, domain models, risk levels (`RiskLevel`), tool definitions, and common extension functions. |

---

## Verified Targets & Hardware Benchmark Protocol

No unmeasured physical-device latency numbers are claimed in this document. JVM unit-test assertions and pending physical-device benchmark targets (see [Device Benchmark Protocol](docs/DEVICE_BENCHMARK_PROTOCOL.md)):

| Metric | Target / Assertion | Verification Status |
| :--- | :--- | :--- |
| **Zero-Cloud Egress & Privacy Permissions** | `0` `INTERNET`, `ACCESS_NETWORK_STATE`, `READ_SMS`, `READ_CALL_LOG`, `CALL_PHONE`, `BIND_ACCESSIBILITY_SERVICE` | **Verified** (`aapt2 dump permissions` on split `arm64-v8a` release APK) |
| **16 KB Page-Size & Lean Binary Footprint** | `6/6` `arm64-v8a` `.so` libs `PT_LOAD p_align >= 0x4000`; `~55.38 MB` split APK / `~79.32 MB` AAB | **Verified** (`-PenableAbiSplits=true`, `SQLCipher 4.6.1`, `bundleRelease`) |
| **JVM Unit & E2E Test Suite (14 Modules)** | `915` tests across `116` XML suites (`0` failures, `0` errors, `0` skipped) | **Verified** (`./gradlew testDebugUnitTest`) |
| **Deterministic Rule Engine (P99)** | `< 5.0 ms` (`RuleEngineStressTest`) | **Verified (JVM)** |
| **Redactor Scrub (10k / 50k chars)** | `< 200 ms` / `< 500 ms` (`RedactorStressTest`) | **Verified (JVM)** |
| **Hybrid RRF Search (5,000 chunks)** | `< 50 ms` (`HybridRetrieverTest`) | **Verified (JVM)** |
| **On-Device SLM / LiteRT / AICore Latency** | Measured on-device with sideloaded `.tflite` / `.task` / `.bin` in `filesDir/models/` | *Pending physical device benchmark via `DEVICE_BENCHMARK_PROTOCOL.md`* |
| **Cold App Startup & Frame Rendering (P95)** | `< 500 ms` startup / `< 16.6 ms` frame (`BaselineProfileTest`) | *Pending physical device benchmark via `DEVICE_BENCHMARK_PROTOCOL.md`* |

---

## Native Android OS Integration (v2.0.0)

AgentDesk integrates directly into native Android system surfaces:

* **Assistant Overlay Bottom-Sheet (`AssistantOverlayActivity`):** Handles `android.intent.action.ASSIST`. Intercepts power-button hold or navigation-corner swipes with synchronous `FLAG_SECURE` window protection and full-screen `LockScreen` authentication.
* **100% Guaranteed Offline Speech Recognition (`OfflineVoiceController`):** On Android 12+ (API 31+), instantiates `SpeechRecognizer.createOnDeviceSpeechRecognizer(context)` to guarantee offline recognition without network fallback, wiping audio buffers immediately after transcription.
* **Share Target Authentication Gating (`ShareReceiverActivity`):** Sanitizes and quarantines incoming shared content (25 MB cap) and defers execution to `MainActivity` when locked.
* **Quick Settings Tile (`AgentDeskTileService`):** Provides a 1-tap quick tile in the notification shade to launch the assistant or query quick actions without opening the full launcher app.
* **Dynamic Launcher Shortcuts (`ShortcutHelper`):** Exposes native app shortcuts on the home screen icon: *"Quick Note"*, *"Voice Command"*, and *"Search Library"*.
* **Interactive AppWidget (`AgentDeskAppWidgetProvider`):** Home screen widget featuring a quick-prompt action bar, live pinned note counters, and pending task confirmation alerts.
* **Hardware-Bound Biometric Security (`KeyStoreManager` & `AppLockManager`):** Hardware-isolated AES-256-GCM cipher binding with StrongBox/TEE protection and 6–8 digit PIN fallback with monotonic exponential lockout.
* **Streaming Encrypted Vault Backup v2 (`VaultBackupManager`):** Export full database state in 64 KB AES-256-GCM AEAD blocks with 600,000 PBKDF2 iterations.
* **Direct Calendar Fast-Path (`CalendarEventTool`):** High-speed direct calendar event creation via `ContentResolver` when `WRITE_CALENDAR` is granted, with graceful system intent fallback.

---

## Security Hardening & Zero-Debt Architecture (v2.0.0)

Version 2.0.0 (`versionCode = 15`, `AgentDeskDatabase` v14) hardens on-device execution and persistence:

* **Fail-Closed SQLCipher & Audit Keys:** Guaranteed 256-bit AES database encryption (`PersistenceModule`) and fail-closed `AndroidKeyStore` HMAC key provisioning (`DefaultAuditKeyProvider`) on Android devices.
* **Side-Channel Resistant Receipts:** Constant-time `MessageDigest.isEqual` validation across all cryptographic HMAC-SHA256 audit digests.
* **Immutable Policy Engine Gating:** Mandatory re-evaluation of all user-confirmed intents before execution against the immutable `FORBIDDEN_INTENTS` set.
* **Overlay Biometric Lock:** `AssistantOverlayActivity` enforces dynamic `AppLockManager` challenge before displaying queries or actions.
* **Sideloaded On-Device AI Models:** Zero model weights are bundled in the APK/AAB. Users sideload `.tflite` (LiteRT embeddings) or `.task`/`.bin` (MediaPipe GenAI SLM) into `filesDir/models/` with SHA-256 and license verification; when absent, AgentDesk reports `HEURISTIC_FALLBACK` or Tier 0 deterministic rules honestly.
* **Verified Test Suite:** `897` passing JVM unit tests across `109` test suites in all 14 modules.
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

# Run complete unit and tiered E2E test suites across all 14 modules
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

Official AgentDesk release builds are signed using APK Signature Scheme v2/v3 with an air-gapped, offline PKCS#12 release keystore (see [Release Signing Architecture](docs/RELEASE_SIGNING.md)).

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

Detailed architectural and verification specifications:
* [Offline Model & Super-Agent Setup Guide](docs/MODEL_SETUP.md)
* [Security Policy & Responsible Disclosure](SECURITY.md)
* [Threat Model & Capability Architecture](docs/THREAT_MODEL.md)
* [Release Signing & Key Management](docs/RELEASE_SIGNING.md)
* [Progress Ledger & Strategic Milestone Spine](docs/PROGRESS_LEDGER.md)
* [Architecture Deep Dive](docs/ARCHITECTURE.md)
* [Non-Negotiable Constraints & Security Boundaries](docs/NON_NEGOTIABLE_CONSTRAINTS.md)
* [Scaling Strategy & 50,000 Chunk Retrieval](docs/SCALING_STRATEGY.md)
* [Android Production Checklist](docs/ANDROID_PRODUCTION_CHECKLIST.md)
* [Device Benchmark Protocol & Hardware Profiling](docs/DEVICE_BENCHMARK_PROTOCOL.md)
* [Full-Scale Development Plan](docs/FULL_SCALE_DEVELOPMENT_PLAN.md)
* [QA Test Matrix & Tiered E2E Suites](docs/QA_TEST_MATRIX.md)
* [Google Play Data Safety Declarations](docs/DATA_SAFETY.md)
* [Production Privacy Policy (GDPR / DPDP / CCPA)](docs/PRIVACY_POLICY.md)
* [Android Permissions Justification](docs/PERMISSIONS_JUSTIFICATION.md)
* [Production Release & Operations Runbook](docs/RELEASE_RUNBOOK.md)
* [Reproducible Builds & Deterministic Verification](docs/REPRODUCIBLE_BUILDS.md)
* [Security Assessment Report & Cryptographic Proofs](docs/SECURITY_ASSESSMENT.md)
* [End-User Guide & Feature Manual](docs/USER_GUIDE.md)
