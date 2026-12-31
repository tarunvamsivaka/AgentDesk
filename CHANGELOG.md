## [3.0.0] - 2026-12-31

### Full-Scale Offline Assistant, Adaptive Tools Hub, Room v16 & Release Hardening
- *(sprint-1-tools)* Wire 10 offline Wave 1–3 tools end-to-end across `:tools` and `:agent` (`ScamGuardTool`, `ReceiptLedgerTool`, `SmartOrganizerTool`, `StudyDigestTool`, `AudioMemoTool`, `MessageCommitmentTool`, `MultiDocDiffTool`, `VisualQaTool`, `PocketDevTool`, `ScreenshotMemoryTool`) with prefix-anchored `< 5 ms` `RuleEngine` intent matchers, `PolicyEngine` `RiskLevel.LOW` rules, and `CommandGateway` routing
- *(sprint-2-ui)* Add Material 3 Adaptive **Offline Tools Hub** (`ToolsHubScreen`, `ToolsHubViewModel`) with 10 interactive tool cards and sample prefills, 4-tab navigation (`Chat`, `Tools`, `Library`, `Settings`), 4 offline chat quick-action chips (`Scam check`, `Parse receipt`, `Study flashcards`, `Format JSON`), and a `FLAG_SECURE` offline Share Action Chooser sheet in `ShareReceiverActivity` (`ShareTextActionClassifier`)
- *(sprint-3-persistence-isolation)* Bump encrypted SQLCipher `AgentDeskDatabase` to `v16` (`ExpenseEntryEntity`/`ExpenseEntryDao`, `CommitmentEntity`/`CommitmentDao`, `CompiledSkillEntity`/`CompiledSkillDao`, idempotent `MIGRATION_15_16` with 9 indexes, `16.json` schema, and `clearAllUserData()` coverage); isolate `AgentDeskNotificationListenerService` into `android:process=":notif_listener"` (`AD-014`) with `isIsolatedBackgroundProcess()` startup guard and `onTrimMemory()` cleanup
- *(sprint-4-release-gate)* Add `Sprint4FullScaleE2ETest`, calibrate emulator jitter headroom in `RetrievalBenchmarkTest` while preserving `< 40 ms` real-hardware SLA, verify lean `53.64 MB` `arm64-v8a` split release APK (`6/6` native libraries 16 KB ELF aligned), upgrade Node 20 GitHub Actions pins (`actions/checkout@v7.0.1`, `gradle/actions/setup-gradle@v5.0.2`, `actions/upload-artifact@v7.0.2`), update `SECURITY.md` disclosure policy, and bump `versionCode = 18`, `versionName = "3.0.0"`

## [3.0.0-rc2] - 2026-12-16

### Consumer v1.0 Remediation, Security Hardening & UX Overhaul
- *(p0-core)* Remove `AgentDeskAccessibilityService`, `AccessibilityUiAutomationActuator`, and `ActionOverlayController` (`0` `BIND_ACCESSIBILITY_SERVICE`, `0` `SYSTEM_ALERT_WINDOW`); route standard OS intents through `CommandGateway` for 4 GB+ devices; wire `FastPathMessageRouter` + `DirectMessagePolicyGate` + `PolicyEngine.evaluate()` across `ChatViewModel` and `ActionLoopOrchestrator`; remove `MlKitPromptApiProvider` echo stub; populate production quantized vectors in `IndexWorker` and optimize `:knowledge` retrieval stress tests
- *(p1-security)* Enforce fail-closed `AndroidKeyStore` initialization in `KeyStoreManager` and `DefaultDatabasePassphraseProvider`; add `<untrusted_screen_context>` prompt-injection delimiters, goal PII redaction, and banking/UPI/authenticator package blocking; add `AppLockState.LOADING`, lockout check before biometrics, `600,000` PBKDF2 rounds, and key buffer wiping in `AppLockManager` + `VaultManager`; fail closed on unavailable offline voice in `OfflineVoiceController`; complete `clearAllUserData()` / `deleteAllLocalData()` wipe, `importVault()` forbidden-intent rejection, quarantine cleanup, pre-chunk `Redactor` PEM scrubbing, and single `goAsync()` in `AgentDeskAppWidgetProvider`
- *(ux-polish)* Overhaul `ChatScreen`, `HealthScreen`, `OnboardingScreen`, and `SettingsScreen` for everyday consumer UX; adopt `collectAsStateWithLifecycle()` across all 5 feature modules; enforce `RamCapabilityProfile.maxModelSizeMb` and `canRunLlm()` in `OnnxLocalSlmProvider`; fix lint/compiler warnings and sync repository docs; bump `versionCode = 17`, `versionName = "3.0.0-rc2"` (`915` passing unit tests across `116` suites)

## [3.0.0-rc1] - 2026-12-08

### ⚡ Action-First Mobile Agent & 4-Tier RAM Engine
- *(prune)* Remove premature skill/plugin subsystem (`SkillSandbox`, `SkillRegistry`, `Ed25519Verifier`, `SkillManifest`, `MeetingSummarizerSkill`) and speculative background habit worker (`AmbientHabitWorker`, `HabitPredictionEngine`, `UsageStatsProvider`); move `EvaluationHarness` to `agent/src/test`
- *(ram-engine)* Add 4-tier `RamCapabilityTier` / `RamCapabilityProfile` (`TIER_4GB_LITE`, `TIER_6GB_MODEST`, `TIER_8GB_EXPANDED`, `TIER_12GB_PLUS_SUPER`) wired through `DeviceProfiler`, `ResourceGovernor` (sequential SLM eviction before LiteRT on `< 10 GB`), `OnnxLocalSlmProvider` (dynamic `idleUnloadMs`), and `HealthScreen`
- *(action-core)* Add `AgentAction`, `AgentStepState`, `AgentTaskTrace`, `ActionTraceBus`, `ActionIntentDetector`, strict `ActionPlanParser` (markdown fence stripping, trailing-comma repair, `nodeId` validation), and `FastPathMessageRouter` (`RemoteInput` -> deep-link -> `REQUIRES_UI_AUTOMATION`)
- *(ui-actuator)* Add opt-in `AgentDeskAccessibilityService`, `AccessibilityTreeSerializer` (skips `isPassword == true`, `Redactor` scrub, 60-node cap), `ActionOverlayController` (`TYPE_ACCESSIBILITY_OVERLAY` pill with **STOP** / **Approve** / **Reject**, `0` `SYSTEM_ALERT_WINDOW`), and `ActionLoopOrchestrator` (1-shot self-correction, screen-diff stuck guard, sensitive system package block)
- *(release)* Bump `versionCode = 16`, `versionName = "3.0.0-rc1"`, harden R8 rules, and sync `MODEL_SETUP.md` + `verify_device_install.ps1`; `0` `INTERNET`, `0` `ACCESS_NETWORK_STATE`, `0` `READ_SMS`, `0` `READ_CALL_LOG`, `0` `CALL_PHONE`, `0` `SYSTEM_ALERT_WINDOW`

### 🧭 Super-Agent Layer & Runtime Hardening (Sprints 1–3)
- *(knowledge)* Load real companion WordPiece `vocab.txt` in `LiteRtEmbeddingGenerator`, inspect `INT32`/`INT64` input tensors, synchronize `Interpreter` calls, and fall back honestly to `HEURISTIC_FALLBACK` when `vocab.txt` is missing
- *(persistence)* Upgrade `net.zetetic:sqlcipher-android` to `4.6.1` achieving **6/6** 16 KB ELF page-size alignment (`PT_LOAD p_align >= 0x4000`) across `lib/arm64-v8a/*.so`; bump `AgentDeskDatabase` to `v15` (29 entities, `CapturedMessageEntity`/`CapturedMessageDao`, `MIGRATION_14_15`, `15.json`)
- *(agent)* Cache verified model SHA-256 by `(canonicalPath, lastModified, length)`, synchronize `MediaPipeLlmRuntime`, add 120s idle-unload timer + `onTrimMemory` native eviction, route `SkillSandbox.audit()` through `AuditReceiptSigner`, and add `ChatViewModel` `SecurityException` recovery
- *(super-agent)* Add opt-in `AgentDeskNotificationListenerService` (`NotificationMessageIngestor` + in-memory `NotificationReplyRegistry` LRU/TTL), `PolicyEngine`-gated `NotificationReplyTool` (`RemoteInput` + HITL `commandHash`), `MessageSearchTool`, `AgentDeskCallScreeningService` (`VISIBILITY_PRIVATE` local caller context), and Settings opt-in toggles
- *(packaging & docs)* Add `-PenableAbiSplits=true` lean per-ABI APKs (`app-arm64-v8a-release-unsigned.apk` ~55.38 MB, universal `.aab` ~79.32 MB), `docs/MODEL_SETUP.md`, and `scripts/verify_device_install.ps1`; **976** passing JVM unit tests across **123** suites with **0** `INTERNET`/`ACCESS_NETWORK_STATE`/`READ_SMS`/`READ_CALL_LOG`/`CALL_PHONE`/`BIND_ACCESSIBILITY_SERVICE` permissions

## [2.0.0] - 2026-12-06

### 🤖 Real On-Device AI & Multimodal Runtimes
- *(agent)* Integrate **ML Kit GenAI Prompt API (`1.0.0-alpha1`)** behind `AiCoreClient` in `AiCorePromptApiEngine` and **MediaPipe Tasks GenAI (`0.10.35`)** behind `LocalLlmRuntime` in `OnnxLocalSlmProvider`; remove all substring-heuristic intent stubs
- *(knowledge)* Integrate **Google LiteRT (`1.0.1`)** behind `LiteRtInterpreterRunner` in `LiteRtEmbeddingGenerator` with honest `HEURISTIC_FALLBACK` reporting when no `.tflite` model is sideloaded
- *(tools)* Wire offline **ML Kit Text Recognition v2 (`16.0.1`)** + `PdfRenderer` (`MlKitDocumentScanProcessor`) and offline `TextToSpeech` / `SpeechRecognizer` (`AndroidVoiceAudioEngine`) into `ToolsModule`, eliminating all `NoOp*` production DI bindings
- *(skills)* Wire `documentSummaryProvider` in `SkillSandbox.readDocumentSummary()` with PII redaction

### 🛡️ Security, Persistence & CI Hardening
- *(persistence)* Enforce fail-closed SQLCipher loading in `PersistenceModule` and fail-closed `AndroidKeyStore` audit key provisioning in `DefaultAuditKeyProvider` when running on Android
- *(security)* Upgrade `DefaultAuditKeyProvider` fallback key persistence to 100,000 PBKDF2-HMAC-SHA256 iterations (V2) with transparent V1 auto-upgrade
- *(manifest)* Strip transitive `android.permission.INTERNET` and `ACCESS_NETWORK_STATE` via `tools:node="remove"` and enforce via `aapt2 dump permissions` in `.github/workflows/ci.yml`
- *(ci)* Expand `instrumented-android-tests` to `:knowledge`, `:core:persistence`, and `:app`; guard `semgrep ci` vs local `semgrep scan`

### 🏗️ Architecture, Build & Testing
- *(di)* Centralize `@IoDispatcher` in `:core:common` (`DispatcherModule`) and inject into `HybridRetriever`, `AppLockManager`, and `ShareReceiverActivity`
- *(widget)* Guard `AgentDeskAppWidgetProvider` async Room queries with `goAsync()` lifecycle management
- *(agent)* Eliminate `runBlocking` in `CascadingOnDeviceLlmManager.close()` via non-blocking supervisor cleanup scope
- *(build)* Align `versionName` (`2.0.0`), `versionCode` (`15`), Room `v14` (28 entities), R8 release APK/AAB builds, and CycloneDX SBOM; **897** passing JVM unit tests across **109** suites

## [1.4.0] - 2026-11-24

### 🚀 Features & Enhancements

- *(security)* Implement deterministic `commandHash` TOCTOU protection across `CommandGateway` and `ConfirmationRecordEntity`
- *(security)* Enforce unified sequential HMAC-SHA256 audit chaining across `PolicyEngine`, `CommandGateway`, and `ChatViewModel`
- *(security)* Implement bounded stream quarantine (`IngestSecurityValidator.MAX_INGEST_BYTES`) in `ShareReceiverActivity`
- *(database)* Schema v14 with complete Room migration bridges `MIGRATION_8_14` through `MIGRATION_13_14`
- *(architecture)* Clean decoupled Hilt DI injection in `CommandGateway` with `@VisibleForTesting` constructors

### 🐛 Bug Fixes

- *(ui)* Resolve Jetpack Compose nested scroll measurement crash by applying bounded height to `AuditScreen` inside `SettingsScreen`
- *(ui)* Replace per-row `SimpleDateFormat` with static immutable `DateTimeFormatter` in `AuditScreen`
- *(agent)* Resolve intent regex shadowing by prioritizing `EMAIL_DRAFT`/`SMS_DRAFT` and anchoring `WEB_SEARCH` to allow `"open google maps"` to resolve cleanly to `APP_OPEN`
- *(tools)* Fix `SET_ALARM` parameter extraction and add fallback parsing in `AlarmTimerTool`

### 🧪 Testing & CI

- *(testing)* 100% pass rate across 1,133 automated unit, integration, and stress tests (0 failures)
- *(ci)* Enforce strict CI job dependency gating in `.github/workflows/ci.yml`
- *(release)* Add base64 keystore decoding and `apksigner` verification in `.github/workflows/release.yml`

## [1.3.0] - 2026-11-14

### 🚀 Features

- *(security)* Enforce SQLCipher fail-closed Room encryption and Keystore HMAC signing
- *(overlay)* Guard AssistantOverlayActivity with AppLock challenge and WCAG M3 palette

### 🐛 Bug Fixes

- *(agent)* Enforce PolicyEngine re-evaluation and resolve RuleEngine regex shadowing

### 🧪 Testing

- *(coverage)* Add unit test suites for settings, onboarding, and core modules

### ⚙️ Miscellaneous Tasks

- *(governance)* Add Apache 2.0 LICENSE, network_security_config, and manifest zero-cloud lock
## [1.2.0] - 2026-10-21

### 🚀 Features

- *(release)* Add release automation workflow and production repository showcase
- *(os-integration)* Add AssistantOverlayActivity, TileService, ShortcutHelper, AppWidgetProvider, and OfflineVoiceController
- *(perf)* Bundle production ART baseline profile and validation test
- *(hardware-integration)* Add biometric cipher binding, scanned pdf metadata fallback, and direct calendar resolver fast-path

### 🐛 Bug Fixes

- *(ci)* Resolve lint remoteview layout and tile service deprecation
## [1.0.1] - 2026-10-21

### 🐛 Bug Fixes

- Post-v1.0 audit fixes for redactor window, command DAG splitter, entity equality, and Android parity
## [1.0.0] - 2026-10-21

### 🚀 Features

- *(device)* Add reactive observeThermalStatus and observeBatteryState flow streams (Phase 6)
- *(phase-1)* Stabilize codebase, resolve bug report defects, and bootstrap CI automation
- *(phase-2)* Expand system tool suite, add PDF/MD parsers, and harden ingestion security
- *(phase-3)* Implement universal SLM provider strategy and multi-step TaskDao DAG orchestration
- *(phase-4)* Add Room v7 quantized RRF retrieval, encrypted vault backup, and v1.0 release readiness

### 🧪 Testing

- *(agent)* Tune regex fast-path latency assertions for virtualized CI runners

### ⚙️ Miscellaneous Tasks

- Grant executable permissions to gradlew and add chmod fallback in CI workflow
## [0.5.0-full-phases] - 2026-10-06

### 🚀 Features

- *(ui,chat)* Complete Phase 2 & 3 - adaptive layout and conversation persistence
- *(knowledge)* Complete Phase 4 - FastVectorMath, SemanticWindowChunker, and HybridRetriever with RRF
- *(agent)* Complete Phase 5 - PromptPrefixCatalog, OnDeviceLlmManager, and 4-tier fallback pyramid
## [0.2.0-security-hardened] - 2026-10-05

### 🚀 Features

- *(security)* Implement hardware keystore strongbox and pbkdf2 app lock (M4)
- *(persistence)* Implement sequential hmac-sha256 audit receipt signer and migrations (M4)
- *(knowledge)* Add docx sax text extractor and bounded traversal (M2)

### 🐛 Bug Fixes

- *(concurrency)* Wrap room, statfs, and battery ipc in withcontext io dispatcher (BUG-019, BUG-020, BUG-026)
- *(ui)* Preserve compose state with remembersaveable and handle permissions (BUG-017, BUG-021, BUG-022)

### 📚 Documentation

- Fix clone URL
- Bug report pre-QA
- Add production readiness checklist and scaling strategy roadmap (M1)

### ⚙️ Miscellaneous Tasks

- *(build)* Configure 16kb page alignment, release signing, and gitignore
## [0.1-skeleton] - 2026-09-13

### 💼 Other

- AgentDesk MVP skeleton + 7 amendments, build green, 27 tests passing
