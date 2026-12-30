# AgentDesk 2027 — Organized Engineering Sprint Backlog

- **Repository:** `C:\AgentDesk` (`main @ d47b30c0`, 12 modules, 930 passing tests)
- **Branching Standard:** `feat/<phase>-<short-slug>` off `main`; squash or fast-forward merge only after all CI gates pass.
- **Definition of Done (Every Ticket):**
  1. `.\gradlew.bat --no-daemon ktlintCheck` → exit `0`
  2. `.\gradlew.bat --no-daemon testDebugUnitTest lintDebug --continue --max-workers=2` → `0` test failures, `0` lint errors
  3. `aapt2 dump permissions` → `0` of 8 forbidden permissions (`INTERNET`, `ACCESS_NETWORK_STATE`, `READ_SMS`, `READ_CALL_LOG`, `CALL_PHONE`, `MANAGE_EXTERNAL_STORAGE`, `SYSTEM_ALERT_WINDOW`, `BIND_ACCESSIBILITY_SERVICE`)
  4. `python3 scripts/verify_16kb_elf.py` + `zipalign -c -P 16 -v 4` → 100% pass on `arm64-v8a` / `x86_64`

---

## Phase 0.0 · Stabilization & Release-Blocker Hotfix (DONE — `d47b30c0`)
- [x] **AD-000a:** Fix `MIGRATION_4_5` (`audit_event` 4 missing `NOT NULL` columns + index matching `5.json`)
- [x] **AD-000b:** Close 4 High security blockers (`Command.computeCommandHash` framing, fail-closed TOCTOU/replay in `CommandGateway` + `ChatViewModel` ordering, `AuditChainLock.mutex` fail-closed writes, non-nullable `policyEngine` in `ActionLoopOrchestrator`)
- [x] **AD-000c:** Fix `RetrievalBenchmarkTest.kt` missing `KnowledgeDao` overrides, remove nonexistent `p/android` Semgrep config, harden `release.yml` secrets + SDK setup
- [x] **AD-000d:** Reclaim 685 MiB local packfile bloat (`backup/pre-audit-stash` delete + `git gc`)

---

## Phase 0A & 0B · Platform Compliance & Runtime Hardening (January 2027)

| ID | Ticket | Target Module(s) | Pts | Acceptance Criteria / Verification |
| :--- | :--- | :--- | :---: | :--- |
| **AD-001** | Add `scripts/verify_16kb_elf.py` & audit all `.so` libs (`PT_LOAD` + `GNU_RELRO`) in CI | `scripts/`, `.github/workflows/ci.yml` | 3 | 100% of `lib/arm64-v8a/*.so` pass 16 KB `PT_LOAD` + `GNU_RELRO` ahead of Feb 1, 2027 deadline |
| **AD-002** | Expand CI `aapt2` gate to block all 8 forbidden permissions, fix Semgrep venv, fix API 29 emulator arch | `.github/workflows/ci.yml` | 2 | CI fails automatically if any forbidden permission or 4 KB `.so` enters a PR; all CI jobs green |
| **AD-003** | Set `android:largeHeap="false"` & audit `AgentDeskNotificationListenerService` zero-ML startup | `:app` | 2 | Manifest locks `largeHeap="false"` & `allowBackup="false"`; listener spawns zero ML/OCR init |
| **AD-004** | Realme 8 (`4 GB`) physical USB baseline benchmark (`cold start`, `idle RSS`, fast-path P95) | `scripts/verify_device_install.ps1` | 2 | Recorded baseline metrics from physical 4 GB phone documented in `PROGRESS_LEDGER.md` |
| **AD-005** | Define dual `LocalInferenceEngine` interface (`LiteRT-LM` + `MediaPipe` + `llama.cpp` adapter) | `:agent` | 5 | Clean Coroutine/Flow contract with GBNF/structured schema support & unit tests |
| **AD-006** | Implement isolated 16-token GPU Canary Probe & PowerVR/Mali fallback allowlist | `:core:device`, `:agent` | 5 | Watchdog-protected probe runs once; bad GPU falls back cleanly to CPU (`NEON`/`i8mm`) |
| **AD-007** | Build Golden Evaluation Harness (expand `golden_eval_dataset.json` to 120+ prompts) | `:agent` (`src/test`) | 5 | Covers English, Hinglish/Telugu-English, scam detection, and indirect prompt injection |

---

## Phase 1 · Tier A Consumer Launch — 4 GB First (Feb – Apr 2027)

| ID | Ticket | Target Module(s) | Pts | Acceptance Criteria / Verification |
| :--- | :--- | :--- | :---: | :--- |
| **AD-008** | First-launch Hardware Capability Probe wired into zero-jargon Onboarding | `:core:device`, `:app` | 3 | Auto-selects Fast/Standard/Enhanced/Max mode silently; 0 quantization terms shown |
| **AD-009** | Zero-Permission Scam & Phishing Text Guard (heuristic + URL/UPI/urgency red-flag explainer) | `:agent`, `:tools`, `:feature:chat` | 5 | Analyzes shared/pasted text & opt-in notifications in `< 10 ms` offline; 20+ unit tests |
| **AD-010** | Context-Aware "Recall & Copy" upgrade to `AssistantOverlayActivity` | `:app`, `:knowledge` | 5 | 1-tap PNR, order ID, phone, address, and recent snippet copy from any foreground app |
| **AD-011** | Register `ACTION_PROCESS_TEXT` offline clipboard actions (*Scam Check*, *Extract Tasks*, *Save*) | `:app`, `:feature:chat` | 3 | Highlighting text in any app launches offline action sheet with zero cloud egress |
| **AD-012** | Wire FunctionGemma 270M bursty GBNF dispatcher (3–8 domain-filtered tools per turn) | `:agent` | 8 | P95 burst `< 1.5 s`, `< 600 MB` active footprint, evicts cleanly on overlay dismiss |
| **AD-013** | Air-gapped keystore signing & signed `v3.0.0` public release (`arm64-v8a` APK + AAB) | `scripts/`, Play Console | 3 | Signed APK verified via `apksigner verify`; Play Console / Developer Verification active |

---

## Phase 2 · Tier B Private Knowledge & Android 18 Readiness (May – Jul 2027)

| ID | Ticket | Target Module(s) | Pts | Acceptance Criteria / Verification |
| :--- | :--- | :--- | :---: | :--- |
| **AD-014** | Android 18 (API 38) compliance: isolate `AgentDeskNotificationListenerService` to `:notif_listener` + IPC reply bridge | `:app`, `:tools` | 5 | Dedicated process survives Android 18 background memory limits; `NotificationReplyTool` verified |
| **AD-015** | Replace Mockito mocks of Kotlin sealed classes with hand-written fakes for Android 18 ART | All test modules | 3 | Clean instrumented test pass on Android 18 emulator |
| **AD-016** | Offline Bill & Expense SQL Ledger Agent (ML Kit OCR + Room SQL aggregation) | `:core:persistence`, `:knowledge`, `:tools` | 8 | Parses receipts/bills into encrypted Room table; deterministic SQL totals + 1-tap due reminder |
| **AD-017** | Idle-charging `WorkManager` Second Brain indexing + Batch-Approved File Organizer (SAF) | `:knowledge`, `:feature:library` | 5 | Runs only when charging + idle; single batch-approval UI before moving/renaming SAF files |
| **AD-018** | Offline Audio Memo & Lecture Extractor (strict sequential ASR → unload → SLM summary) | `:app`, `:agent` | 5 | Peak RAM never stacks ASR + SLM simultaneously; outputs Summary + To-Dos |
| **AD-019** | Resumable SHA-256 SAF model import + Play Asset Delivery optional pack integration | `:app`, `:feature:settings` | 5 | Core base AAB remains `< 120 MB` with `0` `INTERNET`; packs verify SHA-256 before load |

---

## Phase 3 · Skill Compiler, AppFunctions & Tier C Modules (Aug – Oct 2027)

| ID | Ticket | Target Module(s) | Pts | Acceptance Criteria / Verification |
| :--- | :--- | :--- | :---: | :--- |
| **AD-020** | NL-to-Macro Skill Compiler ("If This → Then Do That" → deterministic JSON rule graph) | `:agent`, `:core:persistence` | 8 | Compiles once via SLM; recurring triggers execute on pure Kotlin with `0 MB` AI RAM |
| **AD-021** | Expose opt-in note/reminder tools as `androidx.appfunctions:1.0.0+` Provider (Android 16+) | `:app`, `:tools` | 5 | Authorized system assistants invoke opt-in tools; encrypted vaults remain strictly private |
| **AD-022** | Optional Tier C (`12+ GB`) user-initiated `MediaProjection` visual Q&A & Multi-Doc Diff | `:agent`, `:feature:chat` | 8 | Explicit user capture only; side-by-side diff cites exact source pages |
| **AD-023** | Sandboxed network-isolated WebView Pocket Dev Companion (optional Tier C) | `:feature:chat` | 3 | Zero network access, strictly local diff/logcat/HTML preview |

---

## Phase 4 · Public Trust Artifacts & Sustainable Growth (Nov – Dec 2027)

| ID | Ticket | Target Module(s) | Pts | Acceptance Criteria / Verification |
| :--- | :--- | :--- | :---: | :--- |
| **AD-024** | Reproducible build verification + audited zero-`INTERNET` manifest badge | `docs/`, `.github/workflows/` | 3 | Independent clean-room build reproduces identical APK checksum |
| **AD-025** | Public Indirect Prompt-Injection Benchmark Suite & Signed Declarative Workflow Packs | `:agent`, `docs/` | 5 | 100% pass on prompt-injection suite; workflow packs strictly declarative (no arbitrary code) |
