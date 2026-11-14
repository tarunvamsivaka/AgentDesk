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
