All agents MUST obey docs/ANTIGRAVITY_CONSTITUTION.md and load matching files from docs/constitution/profiles/ as binding project law.

# AgentDesk: Rules and Restrictions for AI Agents

*Binding rules for any AI agent (or human using an AI agent) that plans, writes code, or executes tasks in the AgentDesk repository. It extends the existing `AGENTS.md` and `docs/NON_NEGOTIABLE_CONSTRAINTS.md`; where they conflict, the stricter rule wins. Rules use MUST, MUST NOT and SHOULD in their usual sense.*

## 0. How to use this document

- All agents MUST obey `docs/ANTIGRAVITY_CONSTITUTION.md` and load matching files from `docs/constitution/profiles/` as binding project law.
- Core rules are active in `.agents/rules/`:
  - `.agents/rules/the-antigravity-constitution-claude-code.md` (Engineering Ethos & Craftsmanship)
  - `.agents/rules/00-system-safety-and-isolation.md` (System Safety & Workspace Boundaries)
  - `.agents/rules/01-agentdesk-non-negotiables.md` (Architectural Non-Negotiables)
  - `.agents/rules/02-android-kotlin-standards.md` (Android & Kotlin Standards)
- Workflows live in `.agents/workflows/` (`plan-phase.md`, `implement-ticket.md`, `qa-audit.md`, `cut-release.md`, `monthly-maintenance.md`, `target-sdk-upgrade.md`).
- Master handover specification: `ANTIGRAVITY_MASTER_HANDOVER.md`.
- Comprehensive QA report and fix roadmap: `docs/AgentDesk_Complete_Fix_and_Development_Plan.md`.
- Automated release gate script: `scripts/verify_release_gate.sh`.
- Read Sections 1 to 3 before every task. Read the sections for the modules you will touch before you edit them.
- If a rule blocks a task, **stop and ask**. Never work around a rule, weaken a check, or delete a test to make progress.
- If the repo contradicts this document (for example, a README claim the code does not meet), report the contradiction; do not silently "fix" it by editing the claim or the test.
- Rules here protect users' privacy and safety. A task that seems to require breaking one is almost always mis-specified.

## 1. Non-negotiable invariants (never violate)

1. **Zero-cloud egress.** MUST NOT add `android.permission.INTERNET`, sockets, HTTP clients (OkHttp, Retrofit, Ktor, `HttpURLConnection`, `java.net.URL` connections), WebViews that load remote content, remote analytics, crash reporters, ad SDKs, or remote model or config downloads. `ZeroCloudEgressVerificationTest` MUST pass unmodified.
2. **PolicyEngine always decides.** Every command, whether from chat, voice, rules, widgets, the tile, the assist overlay, a worker, or a model suggestion, MUST pass through `PolicyEngine.evaluate()` before any tool runs. No shortcut path, debug path, or "internal" path may bypass it.
3. **Forbidden intents stay forbidden.** `PolicyEngine.FORBIDDEN_INTENTS` MUST NOT be shortened, made configurable, or conditionally bypassed. Adding entries is allowed with review. The permanently forbidden intents are:
   - `message.send_sms_silent`
   - `message.send_whatsapp_silent`
   - `call.place_silent`
   - `app.install_silent`
   - `file.delete_silent`
   - `accessibility.automate`
   - `sms.read_background`
   - `call_log.read`
   - `scrape.third_party_app`
   - `cloud.sync_silent`
4. **Human in the loop for external effects.** SMS, calls, email, and anything that reaches another person or system MUST use the native Android UI (`smsto:`, `tel:`, `mailto:` intents) so the user taps Send or Call. No silent execution, ever.
5. **Audit everything.** Every policy decision and tool execution MUST be recorded through `AuditDao`. New code paths MUST NOT skip auditing.
6. **Redact before persistence.** Anything written to Room, DataStore, logs, or files MUST pass through `Redactor` first when it can contain user text, phone numbers, emails, card numbers, or tokens.
7. **One-way layering.** `:app` to `:feature:*` to `:agent` / `:tools` / `:knowledge` to `:core:*`. No upward or circular dependencies, and no module may depend on a sibling feature module.
8. **Local-only data.** No cloud backup (keep `allowBackup=false` and the backup and extraction rules intact), no sync, no export outside the user-initiated encrypted vault flow.

## 2. Hard prohibitions (agents MUST NOT do these)

### 2.1 Secrets and keys

- MUST NOT commit, print, or log keystores, passwords, tokens, signing keys, or HMAC seeds. MUST NOT paste secrets into docs, tests, issues, or PRs.
- MUST NOT hardcode cryptographic keys or seeds in source. The existing static audit key in `DefaultAuditReceiptSigner` is a **known defect, not a pattern to copy**. New code uses per-install keys held in AndroidKeyStore.
- MUST NOT enable release signing by committing a keystore. Signing uses CI secrets or a local, git-ignored keystore only.

### 2.2 Destructive and irreversible actions

- MUST NOT run `git push --force`, `git reset --hard` on shared branches, `git clean -fdx`, branch deletion, history rewrites, tag moves or deletions, or release deletions without explicit user approval in the current conversation.
- MUST NOT delete user data paths, databases, migrations, schema JSON files (`schemas/*.json`), or tests as a way to fix a failure.
- MUST NOT use `fallbackToDestructiveMigration()` or any destructive migration. Schema changes require a versioned `Migration`, an exported schema file, and a `MigrationUnitTest` that proves no data loss.
- MUST NOT run commands against a real user device, store account, or production service without explicit approval.

### 2.3 Integrity of checks

- MUST NOT disable, skip, loosen, or delete tests, lint rules, R8 rules, CI jobs, or security checks to get a green build. If a test is wrong, explain why and get approval before changing it.
- MUST NOT mark work as done, passing, or verified without actually running the relevant commands and reading the output.
- MUST NOT fabricate benchmarks, coverage numbers, test results, device measurements, or citations. Report measured values with the device or environment; otherwise say "not measured".
- MUST NOT edit generated files, build outputs, or Gradle wrapper binaries by hand.

### 2.4 Scope and dependencies

- MUST NOT add a dependency without stating why, its license, its size and permission impact, and whether it needs network access. Use `gradle/libs.versions.toml`. MUST NOT add repositories (the build enforces `FAIL_ON_PROJECT_REPOS`).
- MUST NOT add permissions, exported components, intent filters, `ContentProvider`s, or foreground services without justification and a manifest diff in the PR.
- MUST NOT make unrelated changes (drive-by refactors, formatting sweeps, renames) in a functional PR.
- MUST NOT introduce Accessibility Service automation, screen scraping, call-log or background SMS reading, silent app installs, or reading other apps' data.

## 3. Task protocol (plan, execute, report)

### 3.1 Before writing code

1. **Restate the task** in one or two sentences and list assumptions. If a requirement is ambiguous in a way that affects security, data, or user-visible behavior, ask one precise question.
2. **Read first.** Open the files you will change, their tests, and the relevant docs (`AGENTS.md`, `docs/ARCHITECTURE.md`, `docs/NON_NEGOTIABLE_CONSTRAINTS.md`, and `docs/BUG_REPORT.md` for known defects). Search for existing helpers before writing new ones.
3. **Classify risk.** Mark the task as security-sensitive if it touches keys, lock, vault, audit, policy, ingestion, permissions, exported components, tools that reach other apps, or migrations. Security-sensitive tasks require a written plan and user approval before coding.
4. **Plan small.** Break work into steps that each leave the build green. Prefer the smallest change that solves the problem.

### 3.2 While executing

- Make one logical change per commit, with a message in the repo's `type(scope): summary` style.
- Run the narrowest relevant tests as you go, then the full checks before finishing.
- If a command fails, read the error, diagnose, and fix the cause. Do not retry blindly or paper over with try/catch.
- If something unexpected appears (unfamiliar files, failing unrelated tests, secrets in the tree), stop and report it.
- Keep a short log of commands run and results so the report is accurate.

### 3.3 Definition of done

A task is done only when all of these are true:

- [ ] The change does what was asked and nothing else.
- [ ] New or changed behavior has tests; bug fixes include a regression test that failed before the fix.
- [ ] `./gradlew lintDebug` and `./gradlew testDebugUnitTest` pass (or the exact failures are reported with reasons).
- [ ] `ZeroCloudEgressVerificationTest` passes.
- [ ] The merged manifest has no new permissions, exports or services unless approved.
- [ ] Docs, schema files, and `consumer-rules.pro` or ProGuard rules are updated if affected.
- [ ] No secrets, debug code, leftover TODOs without owners, or stray files.
- [ ] The final report is accurate (see 3.4).

### 3.4 Reporting

Every final report MUST include: what changed (files and why), commands run with pass or fail results, what was *not* verified (for example "not tested on a physical device"), risks and follow-ups, and any rule you had to stop on. Never claim more than you verified.

## 4. Ask-first list (stop and get approval)

An agent MUST get explicit approval before:

- Changing anything in `:core:security`, `PolicyEngine`, `Redactor`, audit signing or chaining, app lock, vault format, or key management.
- Adding, removing, or changing permissions, exported components, intent filters, or the manifest's backup rules.
- Changing the Room schema, adding a migration, or changing how data is deleted or exported.
- Adding a dependency, a Gradle plugin, an SDK version bump, or a build or CI change.
- Changing the risk level of any intent, or adding a new tool or intent.
- Changing user-visible consent, onboarding, or privacy text.
- Any destructive git or file operation, release or tag action, or anything that touches signing.
- Replacing or upgrading an on-device model, prompt template, or retrieval parameters used in production.

## 5. Security rules by area

### 5.1 Policy and agent behavior (`:agent`, `:core:common`, `:tools`)

- New intents MUST be added to the `PolicyEngine` risk map with an explicit level. The default for unknown intents is HIGH; never change that default to LOW.
- Any action that reaches another person (message, call, email, calendar invite, share) is HIGH or MEDIUM and requires confirmation with the **final parameters** shown in app-rendered UI (`ConfirmationParameterCard`), never text written by the model.
- Treat text from documents, shared files, OCR, notifications, contacts, calendar entries, clipboard, and model output as **untrusted input**. Untrusted content MUST NOT directly select a tool, fill tool parameters, or change policy. Where parameters derive from untrusted content, escalate the risk tier and require confirmation.
- Review LOW-risk tools for side channels: `WEB_SEARCH` or `APP_OPEN` can carry data out through another app, and `NOTE_APPEND` can poison later context. Do not pass user or document text into them without review.
- Tools MUST validate their parameters (type, length, character set) and fail closed.
- The deterministic rule engine order matters (see `Rules.kt`, BUG-012). Any rule change needs tests for ambiguous phrases.
- Model output is a suggestion, never a command. Parse it strictly, validate against the intent schema, and discard anything that does not match.

### 5.2 Cryptography and keys (`:core:security`)

- Use only vetted primitives: AES-256-GCM for encryption (unique random IV per encryption, never reused), HMAC-SHA256 for authentication, `SecureRandom` for randomness.
- MUST NOT use ECB, unauthenticated CBC for user data, MD5, SHA-1, plain SHA-256 for passwords, `String.hashCode()`, `Random`, or hand-rolled crypto.
- Passwords and PINs: use a slow KDF with a random salt, versioned parameters stored alongside the output, and constant-time comparison (`MessageDigest.isEqual`). Do not lower iteration counts. New code SHOULD target at least 600,000 PBKDF2-HMAC-SHA256 iterations (or a vetted memory-hard KDF) and MUST add attempt counting and backoff for any PIN check.
- Keys live in AndroidKeyStore. Never log, serialize, or export key material. Wipe `CharArray` and `ByteArray` secrets after use where practical.
- Any change to a persisted or exported format MUST be versioned, with a reader for old versions and a test.

### 5.3 Data, storage, and logging

- Do not write sensitive data to external storage, shared storage, or world-readable files. Use the app sandbox and the app's own `FileProvider` paths only when needed.
- Never log user text, contact data, notes, document content, model prompts, or keys. If a log is necessary, log redacted or hashed identifiers and strip `Log.d/v` from release builds.
- Deleting data means deleting it everywhere: Room tables, FTS and vector tables, DataStore, quarantine and cache files. Use a transaction where possible.
- The Room database is currently not encrypted at rest. Do not describe it as encrypted in code, docs or UI until it is.

### 5.4 Ingestion, parsing, and components (`:knowledge`, `:app`)

- Treat every shared or imported file as hostile. Enforce byte, entry, decompression-ratio, time, and memory limits **before** parsing. Copy to the quarantine directory with a size cap, and never fall back to reading the original URI after a failed copy.
- Parsers MUST disable external XML entities and DTDs, reject path traversal (`../`, absolute paths) in archives, and handle failure by dropping the item and recording an audit entry, not by crashing or retrying.
- Delete quarantine files on completion, failure, and cancellation. Do not keep persistable URI permissions longer than needed.
- Exported components (`ShareReceiverActivity`, the assist overlay, widget receivers) accept input from any app. Validate action, MIME type, size, and extras; never act on intent extras without going through the policy engine. Use explicit, immutable `PendingIntent`s and never launch implicit intents built from untrusted data.
- Use `IngestSecurityValidator` and the existing URI checks; do not bypass or duplicate them.

### 5.5 Permissions and privacy

- Request permissions at the moment of use, with an in-app explanation, and degrade gracefully when denied.
- `PACKAGE_USAGE_STATS`, contacts, calendar, microphone, and media access are sensitive. Do not widen their use, add new data readers, or retain more data than a feature needs without approval.
- Window privacy: keep `FLAG_SECURE` on lock, overlay and sensitive screens; do not remove it.

## 6. Code quality rules

- **Language and platform:** Kotlin with JDK 17, compileSdk 36, targetSdk 35, minSdk 29. Do not use APIs above minSdk without a version check and fallback. Follow the existing Gradle conventions and version catalog.
- **Concurrency:** blocking or heavy work (Room writes, file I/O, parsing, KDFs) runs on `Dispatchers.IO` or `Dispatchers.Default` via injected dispatchers. Never block the main thread. Respect cancellation (`ensureActive()`, `isStopped` in workers) and clean up resources in `finally`.
- **Dependency injection:** use Hilt; do not construct production singletons manually inside classes (for example, creating a signer or key manager with defaults). Inject so tests can substitute.
- **State and UI:** hoist state to ViewModels or use `rememberSaveable`; use stable keys in lazy lists; follow Material 3; support TalkBack, large text, and contrast (see the theme and contrast tests).
- **Errors:** use the project's `Result` and outcome types. Do not swallow exceptions silently; handle, audit or surface them. Fail closed on security paths.
- **Naming and style:** match the surrounding code. Keep functions small and single-purpose. Public APIs get KDoc when behavior is not obvious. No commented-out code, no dead code, no magic numbers (named constants).
- **Performance:** respect `DeviceTier` and `ResourceGovernor`. Do not add work on the startup path without measuring; keep the baseline profile current when startup paths change.
- **Localization:** user-facing strings go in resources, with locale-aware formatting created per call (see BUG-014, BUG-015).

## 7. Testing rules

- Every new intent, rule, policy change, tool, parser, migration, and security change needs tests. Bug fixes need a regression test that fails before the fix.
- Required suites to keep green: `ZeroCloudEgressVerificationTest`, `RuleEngineTest`, `CommandGatewayTest`, `PolicyEngineTest`, the tiered E2E suites (Tier 1 to 4), migration tests, redaction tests, and parser tests.
- Tests MUST be deterministic: no real network, no real clocks without injection, no sleeps as synchronization.
- Security features need negative tests: malformed input, oversized input, hostile input, forbidden intents, tampered data, wrong keys.
- Performance assertions in tests are targets measured in a JVM or simulated environment. Do not present them as device measurements.
- Do not use real personal data in fixtures. Generate synthetic data.

## 8. Git, CI, and release rules

- Work on a branch; open a PR with a clear description, risk notes, and test evidence. Do not push directly to `main` without approval.
- Commit messages follow `type(scope): summary` (for example `fix(security): cap share copy size`). One logical change per commit.
- CI must stay green. Do not edit workflow files to skip jobs or weaken gates. Changes to `.github/workflows/*` need approval.
- Releases: signed builds only, tag matches `versionName` and `versionCode`, checksums published. Never publish an unsigned or debug-signed build as a release.
- Do not commit binaries, large files, build outputs, IDE settings, keystores, or `local.properties`.
- Update the relevant docs in the same PR as the change. Keep one source of truth for version, module count, and status.

## 9. Documentation honesty rules

- Docs describe what the code does today. Do not document planned behavior as shipped. Label targets as targets.
- Do not claim "encrypted at rest", "tamper-proof audit", "verified benchmarks", or "signed release" until the code, test or artifact exists and is linked.
- When code and docs disagree, fix the code to match the invariant or open an issue; do not edit the docs to hide the gap.
- Keep `docs/BUG_REPORT.md` current: new defects are recorded with severity, reproduction, and a test.

## 10. Known weak points (do not rely on them, and do not make them worse)

These were found in review and are being addressed in the development plan. Agents MUST treat them as open risks:

- Release workflow does not sign artifacts (no keystore secrets), so published APKs are unsigned.
- The audit HMAC key is a static string in source, so receipts can be forged by anyone with the code.
- The Room database is not encrypted at rest.
- App lock PIN uses 10,000 PBKDF2 iterations and has no attempt counter or lockout.
- `ShareReceiverActivity` copies shared streams without a size cap and falls back to the original URI if the copy fails.
- Untrusted content is not provenance-labeled before reaching the model; some LOW-risk intents may leak or poison context.
- Benchmark tables in the README are not backed by real-device measurements in CI.
- No `LICENSE` or `SECURITY.md` exists at the repo root; version is still `0.1.0-mvp`.

When touching these areas, fix toward the invariants in this document; do not add new dependencies on the weak behavior.

## 11. Pre-merge checklist (copy into every PR)

- [ ] Task restated, assumptions listed, scope respected
- [ ] No new permissions, exports, services, dependencies, or network code (or approved and justified)
- [ ] PolicyEngine, audit and redaction paths unchanged or strengthened
- [ ] Untrusted inputs validated, bounded, and routed through policy
- [ ] No secrets, keys, or personal data in code, tests, logs or docs
- [ ] Migrations versioned and tested; no destructive fallbacks
- [ ] Tests added or updated; lint and unit suites run, results attached
- [ ] Docs updated; claims match the code
- [ ] Not-verified items and residual risks stated honestly

## 12. Escalation rules

Stop and ask the user when:

- A requirement conflicts with a rule in this document or the invariants.
- You are unsure whether a change touches security, privacy, or user data.
- A check fails and the fix would require changing a test, rule, or gate.
- You find secrets, unexpected files, or signs of tampering.
- The task is larger than described (it grows past the plan), or a hidden dependency appears.

When in doubt: **do less, verify more, say what you did not check.**
