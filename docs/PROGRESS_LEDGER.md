# AgentDesk Strategic Progress Ledger (State Spine)

> **Persistent Execution Memory & Milestone Tracking**  
> Managed under the `loop-engineering` autonomous agent control standard.
> Baseline: static security audit of `app-release-unsigned.apk` (v0.1.0-mvp).

---

## 1. Milestone Tracking Matrix

| Phase | Milestone | Focus Areas | Timeline | Status |
| :--- | :--- | :--- | :--- | :--- |
| **Phase 0** | **Stabilize & Sign** | Keystore scaffolding, CI SBOM & apksigner, R8 log strip, `SECURITY.md`, threat model | Weeks 0–2 | **IN PROGRESS** (Week 1 Complete) |
| **Phase 1** | **Harden** | SQLCipher DB encryption, 600k PBKDF2 vault, provenance tagging, red-team injection corpus | Months 1–3 | Scheduled |
| **Phase 2** | **Beta** | Fast capture, offline SLM fallback, local diagnostics bundle, TalkBack accessibility | Months 3–6 | Scheduled |
| **Phase 3** | **Public Launch (v1.0)** | Play Store Data Safety, external security audit, reproducible builds, compliance | Months 6–9 | Scheduled |
| **Phase 4** | **Intelligence & Ecosystem** | Hybrid vector+lexical RRF retrieval, multimodal, sandboxed plugin/skill architecture | Months 9–15 | Scheduled |
| **Phase 5** | **Scale & Sustain** | Optional E2E encrypted sync, multi-device form factors, open-core sustainability | Months 15+ | Scheduled |

---

## 2. Phase 0 Detailed Task Breakdown (Stabilize & Sign)

- [x] **Task 0.1: Release Keystore Scaffolding & Documentation**
  - [x] Create generation scripts (`scripts/generate_release_keystore.bat`, `scripts/generate_release_keystore.sh`).
  - [x] Document key parameters (RSA 4096-bit, PKCS12, 25-yr validity) and air-gapped backup protocols in `docs/RELEASE_SIGNING.md`.
  - [x] Document signing certificate SHA-256 fingerprint in `README.md`.
- [x] **Task 0.2: R8 ProGuard Log Stripping & Diagnostic Hygiene**
  - [x] Add `-assumenosideeffects` rules in `app/proguard-rules.pro` for `android.util.Log` (v, d, i) and `Throwable.printStackTrace()`.
  - [x] Ensure release APK eliminates runtime debug logging without affecting error handling.
- [x] **Task 0.3: Artifact Packaging Exclusions**
  - [x] Add packaging exclusions in `app/build.gradle.kts` for `DebugProbesKt.bin` and VCS metadata.
  - [x] Verify release artifacts do not bundle internal debugging binaries.
- [x] **Task 0.4: CI/CD Pipeline Automation (Gatekeeping)**
  - [x] Update `.github/workflows/ci.yml` with manifest export / permissions audit gate.
  - [x] Update `.github/workflows/release.yml` with `apksigner verify` check and automated dependency SBOM generation.
- [x] **Task 0.5: Security Policy & Responsible Disclosure**
  - [x] Author `SECURITY.md` defining supported versions, non-negotiable invariants, vulnerability reporting process, and 48-hour SLA.
- [x] **Task 0.6: Agent Threat Model & Capability Architecture**
  - [x] Author `docs/THREAT_MODEL.md` documenting hostile sources, 3 capability tiers (Read-Only, Local-Write, Externally Visible), provenance tagging, and non-model confirmation UI.

---

## 3. Next Milestone: Phase 1 (Harden - Months 1–3)

- [ ] **Task 1.1: Data Protection & Local Storage Encryption**
  - [ ] Implement SQLCipher database encryption with master key wrapped by AndroidKeyStore.
  - [ ] Verified safe migration from plaintext SQLite to encrypted Room database.
  - [ ] Upgrade vault export PBKDF2 iterations to 600k+ with versioned headers.
  - [ ] Audit and eliminate CBC cipher usages in favor of AES-256-GCM.
  - [ ] Enforce `FLAG_SECURE` on lock screen and sensitive confirmation cards.
- [ ] **Task 1.2: Agent Safety & Provenance Tagging Implementation**
  - [ ] Implement `DataProvenance` tags across `KnowledgeChunk` and prompt ingestion.
  - [ ] Build standalone red-team test suite with 30+ indirect prompt injection payloads.
- [ ] **Task 1.3: Input & Component Hardening**
  - [ ] Hardened `ShareReceiverActivity` and `LibraryImportController` against canonical path traversal and oversized streams.
  - [ ] Enforce 25 MB stream caps and magic-byte header verification.

---

## 4. Verification Checkpoint & Evidence

| Verification Gate | Command | Expected Result | Verified Status |
| :--- | :--- | :--- | :--- |
| Zero-Cloud Egress | `./gradlew :core:security:testDebugUnitTest --tests "com.agentdesk.core.security.ZeroCloudEgressVerificationTest"` | BUILD SUCCESSFUL, 0 failures | **PASS** |
| Release Assembly | `./gradlew assembleRelease` | Release APK compiled with R8 rules | Verified |
| ProGuard Log Strip | `app/proguard-rules.pro` inspection | `-assumenosideeffects` present | **PASS** |
| Packaging Exclusions | `app/build.gradle.kts` | `DebugProbesKt.bin` excluded | **PASS** |
