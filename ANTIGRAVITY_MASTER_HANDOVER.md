# ANTIGRAVITY MASTER HANDOVER PROMPT & CONSTITUTION: AGENTDESK

> **How to use this file:** Open your `AgentDesk` repository in **Google Antigravity IDE** (or Antigravity CLI). Save this file at the repo root as `ANTIGRAVITY_MASTER_HANDOVER.md`, then give the agent this instruction:
>
> `Read ANTIGRAVITY_MASTER_HANDOVER.md and execute Section 5 under strict compliance with Section 1. Stop at every approval gate marked [GATE].`

`$PROJECT_ROOT` in this document means the absolute path of the AgentDesk repository root (the folder containing `.git/`, `AGENTS.md`, and `app/`).

---

## SECTION 1: SYSTEM SAFETY, ISOLATION & NON-INTERFERENCE RULES

**Read and obey these rules before running any command or tool call. Violating any rule in Section 1 is a hard failure.**

### 1.1 Workspace Boundary

1. **Project-root jail.** Read, create, modify, and manage files only inside `$PROJECT_ROOT`.
2. **No external modifications.** Never delete, overwrite, move, rename, or modify anything outside `$PROJECT_ROOT`. This includes:
   - User folders (`Desktop`, `Documents`, `Downloads`, `Pictures`, other project folders)
   - OS and system locations (`/etc`, `/usr`, `/var`, `/opt`, `/System`, `C:\Windows`, `C:\Program Files`, the Windows Registry)
   - Other applications' settings, browser profiles, databases, IDE settings, SSH keys (`~/.ssh`), and global Git config (`~/.gitconfig`)
   - Global Antigravity skill folders (`~/.gemini/antigravity/skills/`, `~/.agents/skills/`) and the user-level CLI settings file (`~/.gemini/antigravity-cli/settings.json`). The user edits the settings file; the agent never does.
   - Project skills go **only** in `$PROJECT_ROOT/.agents/skills/`, unless the user approves a global install under Section 1.3.
3. **Banned destructive commands**, in any shell (bash, Git Bash, PowerShell, or cmd):
   - Unix: `rm -rf /`, `rm -rf ~`, `rm -rf ..`, `rm -rf *`, `rm -rf` on any path not created in this session
   - Windows: `rd /s /q`, `rmdir /s /q`, `del /s /q`, `Remove-Item -Recurse -Force` on any path outside `$PROJECT_ROOT`, `format`, `diskpart`, `reg delete`
   - Privilege elevation: `sudo`, `su`, `runas`, or any elevated PowerShell
   - `git push --force`, `git reset --hard` on any shared branch, `git clean -fdx` without explicit user approval
   - Global package removal or system-wide environment changes (`PATH`, `JAVA_HOME`, `ANDROID_HOME`, persistent user or machine environment variables). Session-only `export` is allowed for the current command.
   - Piping a remote script straight into `bash`, `sh`, or `iex`. Inspect the pinned file first.
4. **Safe in-repo deletion.** Inside `$PROJECT_ROOT`, never delete untracked files, keystores (`*.jks`, `*.keystore`), `.env` files, or documentation archives. Remove obsolete tracked code only with `git rm <exact-path>`, and list every removed file in the phase summary.

### 1.2 Process & Application Non-Interference

1. **Do not touch other applications.** Never run `killall`, `pkill`, `taskkill /f`, `Stop-Process -Force`, or stop any service that was not started by this agent for AgentDesk.
2. **Isolate builds, temp files, and ADB.**
   - Run Gradle only through the wrapper (`./gradlew` or `gradlew.bat`) with `--project-dir "$PROJECT_ROOT"`. Use `--no-daemon` for verification runs. Never run `./gradlew --stop` while other Android projects may be open.
   - Put all temporary scripts, logs, and build scratch files in `$PROJECT_ROOT/.agentdesk-tmp/`. Add that folder to `.gitignore`.
   - For instrumentation tests, target exactly one emulator serial (`adb -s <emulator-serial> ...`). Never use a physical device for destructive ADB commands.
   - ADB commands that change app state (`uninstall`, `shell pm clear`) may only name `com.agentdesk.app` or `com.agentdesk.app.debug`. `adb reboot` is banned on every device.
3. **Respect resources.** Never start unbounded parallel Gradle or emulator instances.

### 1.3 Mandatory Approval Gates

The agent must stop and wait for explicit written approval from the user **before** doing any of the following. Tickets in Section 4 are tagged `[GATE: ...]` where a gate applies.

- Creating or changing release signing material: `signingConfigs`, keystore paths, or `keystore.properties`
- Creating or changing `.github/workflows/release.yml`
- Adding any new `<uses-permission>` to `AndroidManifest.xml`. Removing permissions does not need approval.
- Changing `PolicyEngine.FORBIDDEN_INTENTS`
- Changing any cryptographic parameter: KDF type or iteration count, key sizes, cipher modes, key wrapping, or how keys are generated or stored
- Creating or pushing Git tags, publishing GitHub Releases, or uploading to Google Play or F-Droid
- Installing global plugins or system-level CLI tools, including any skill install whose scope is not project-local
- Running any dynamic Frida or other instrumentation script. Static and MASVS analysis are the default.
- Deleting any file not named in the current ticket
- Changing the F-Droid (FOSS) flavor's dependency set

---

## SECTION 2: AGENTDESK ARCHITECTURAL NON-NEGOTIABLES

1. **Zero cloud egress.** `android.permission.INTERNET` and `android.permission.ACCESS_NETWORK_STATE` must never appear in the merged release manifest.
2. **No stubs posing as production.** Never mark an AI provider, embedding model, database encryption layer, or tool complete if it relies on hardcoded keywords (`"John"`, `"Mom"`), `String.hashCode()`, or unencrypted SQLite. Label every fallback tier honestly in code and in the UI.
3. **No hardcoded secrets in production.** No HMAC keys, passphrases, or salts in `src/main`. Test signers such as `DefaultAuditReceiptSigner` belong only in `src/test` or `testFixtures`.
4. **Universal AppLock enforcement.** Every exported component must enforce `AppLockManager` when AppLock is enabled. At minimum that means `MainActivity`, `AssistantOverlayActivity`, and `ShareReceiverActivity`. Run a manifest audit in Phase 1 to find any other exported component and bring it under the same rule.
5. **Truth in documentation.** Do not write version numbers or SHA-256 checksums into `docs/PROGRESS_LEDGER.md`, `README.md`, or release notes until `./scripts/verify_release_gate.sh` exits `0` on the actual compiled binary.
6. **Large models are never bundled.** On-device LLM, embedding, and speech model files are sideloaded by the user through a Storage Access Framework picker and verified by SHA-256 before use. They never go into the APK or AAB. The base-module size limit in Phase 4 applies only to code and assets that ship inside the bundle.
7. **Honest tier labeling.** The UI shows the execution tier that actually ran (`Tier 0`, `Tier 1`, or `Tier 2`). A tier that is unavailable on the device is shown as unavailable, never silently replaced.

---

## SECTION 3: STEP 0, WORKSPACE BOOTSTRAP

Complete all of Step 0 before changing application code.

### 3.1 Prerequisites (confirm, do not install)

- Android SDK with `apksigner` and `aapt2` on `PATH` (both come from the build-tools directory). On Windows, run the gate script from **Git Bash** or **WSL**, and confirm that `apksigner` resolves there (it is `apksigner.bat` on Windows).
- `unzip`, `grep`, `find`, and `sha256sum` available in the shell. On Windows these come with Git Bash.
- JDK version that matches the Gradle wrapper.

If any prerequisite is missing, stop and report it. Do not install system tools.

### 3.2 Target Directory Layout

```text
AgentDesk/
├── AGENTS.md
├── ANTIGRAVITY_MASTER_HANDOVER.md
├── .gitignore                       # must include the entries in 3.3
├── docs/
│   ├── AgentDesk_Complete_Fix_and_Development_Plan.md   # must already exist; if not, stop and ask
│   └── PROGRESS_LEDGER.md           # create if missing, with no version or checksum entries yet
├── scripts/
│   └── verify_release_gate.sh
├── .agentdesk-tmp/                  # git-ignored scratch space
└── .agents/
    ├── rules/
    │   ├── 00-system-safety-and-isolation.md
    │   ├── 01-agentdesk-non-negotiables.md
    │   └── 02-android-kotlin-standards.md
    ├── workflows/
    │   ├── plan-phase.md
    │   ├── implement-ticket.md
    │   ├── qa-audit.md
    │   ├── cut-release.md
    │   ├── monthly-maintenance.md
    │   └── target-sdk-upgrade.md
    └── skills/                      # flat: <slug>/SKILL.md only
```

### 3.3 Required `.gitignore` Entries

Add these if they are not already present. Never commit secrets or keystores.

```text
.agentdesk-tmp/
*.jks
*.keystore
keystore.properties
.env
.env.*
SHA256SUMS.txt
```

### 3.4 Create `AGENTS.md` and `.agents/rules/`

1. Copy Section 1 verbatim into `.agents/rules/00-system-safety-and-isolation.md`.
2. Copy Section 2 verbatim into `.agents/rules/01-agentdesk-non-negotiables.md`.
3. Create `.agents/rules/02-android-kotlin-standards.md` with these requirements:
   - Kotlin 2.0.0, Jetpack Compose Material 3 Adaptive, Hilt for dependency injection, Coroutines with `StateFlow`, and `collectAsStateWithLifecycle()` in the UI layer
   - Room with explicit migrations only. `fallbackToDestructiveMigration()` is banned in production builds.
   - Strict test-driven development: write a failing unit or instrumentation test that reproduces each bug before writing the fix
   - One feature branch per phase (`phase-1/security-and-signing`, and so on), with one commit per ticket. Run `./gradlew --no-daemon lintDebug testDebugUnitTest` after every ticket.
4. Create root `AGENTS.md` pointing to `.agents/rules/`, `docs/AgentDesk_Complete_Fix_and_Development_Plan.md`, and `scripts/verify_release_gate.sh`.

### 3.5 Skill Architecture

The skill lists below are **candidates**. Before installing any of them, confirm the repository owner and name on GitHub, check the license, and read the skill files. Star counts, version numbers, and install totals change quickly, so they are not recorded here.

**Composition rules**

- Pick **one** primary SDLC spine: `addyosmani/agent-skills` **or** `obra/superpowers`. Running both creates duplicate test-driven-development and review triggers.
- Layer 1 (SDLC and general engineering) is installed globally, which requires approval under Section 1.3.
- Layer 2 (AgentDesk-specific) is installed **project-locally** in `$PROJECT_ROOT/.agents/skills/<slug>/SKILL.md`.
- Limit: **at most 19 project-local skills** for AgentDesk. The global spine is counted separately, and the count in the table below is the project-local total.
- Flatten nested community repositories. Copy only the needed skill folder into `.agents/skills/<slug>/`. Never keep the source repository's nested path.
- If using `obra/superpowers`, set `export SUPERPOWERS_DISABLE_TELEMETRY=1` for the current session only. Do not write it into a shell profile.

#### Layer 1: SDLC Spine and Discovery (global, approval required)

| Role | Candidate repository | Notable skills |
| :--- | :--- | :--- |
| Primary SDLC spine (choose A or B) | [`addyosmani/agent-skills`](https://github.com/addyosmani/agent-skills) (Option A) | `spec-driven-development`, `planning-and-task-breakdown`, `test-driven-development`, `source-driven-development`, `api-and-interface-design`, `security-and-hardening`, `ci-cd-and-automation`, `shipping-and-launch` |
| Primary SDLC spine (choose A or B) | [`obra/superpowers`](https://github.com/obra/superpowers) (Option B) | `brainstorming`, `writing-plans`, `using-git-worktrees`, `test-driven-development`, `systematic-debugging`, `verification-before-completion` |
| Alignment and architecture hygiene | [`mattpocock/skills`](https://github.com/mattpocock/skills) | `grill-with-docs`, `improve-codebase-architecture`, `diagnosing-bugs`, `to-tickets` |
| Skill discovery | [`vercel-labs/skills`](https://github.com/vercel-labs/skills) | `find-skills` and the `npx skills` installer |

#### Layer 2A: Android and On-Device AI (project-local, 19 skills)

| Domain | Skills | Source | Problem solved |
| :--- | :--- | :--- | :--- |
| On-device AI and LiteRT (5) | `ml-kit-genai-prompt-api`, `litert-runtime`, `litert-lm`, `appfunctions`, `on-device-verification` | [`android/skills`](https://github.com/android/skills); [`google-ai-edge/litert-samples`](https://github.com/google-ai-edge/litert-samples) | Replaces the stubbed providers (QA-07, QA-08), checks real GPU/NPU residency, and supports Android 16 AppFunctions |
| Security and Play compliance (4) | `android-intent-security`, `android-permissions-security`, `play-policy-insights`, `android-pentesting` (static and MASVS mode only) | [`android/skills`](https://github.com/android/skills); [`DragonJAR/Android-Pentesting-Skill`](https://github.com/DragonJAR/Android-Pentesting-Skill) | Closes AppLock bypasses (QA-03), fixes permission and API 35 issues (QA-11), runs static MASVS checks |
| Kotlin, Compose, and performance (4) | `kotlin-concurrency-and-flow`, `compose-state-and-effects`, `edge-to-edge`, `jetpack-compose-performance` | [`chrisbanes/skills`](https://github.com/chrisbanes/skills); [`android/skills`](https://github.com/android/skills); [`skydoves/compose-performance-skills`](https://github.com/skydoves/compose-performance-skills) | Hardens coroutine and state handling in `AppLockManager` and `SettingsViewModel`, reduces recomposition |
| Testing and QA (4) | `testing-setup`, `compose-ui-testing-patterns`, `testing-coroutines-with-runtest`, `writing-espresso-tests` | [`android/skills`](https://github.com/android/skills); [`chrisbanes/skills`](https://github.com/chrisbanes/skills); [`skydoves/android-testing-skills`](https://github.com/skydoves/android-testing-skills) | Deterministic unit, Flow, Compose, and Espresso tests for AppLock, SQLCipher, and Vault v2 |
| Build, R8, and platform (2) | `r8-analyzer`, `gradle-run` | [`android/skills`](https://github.com/android/skills); [`chrisbanes/skills`](https://github.com/chrisbanes/skills) | R8 and APK size (QA-15), compact Gradle runs. `camerax` and `glance-canonical-layouts` are added in Phase 4. |

Skill count: 5 + 4 + 4 + 4 + 2 = **19**. The `android-cli` tool is a command-line utility, not a skill, so it is not part of this count.

#### Layer 2B: Other Stacks (only in those projects, not in AgentDesk)

| Stack | Candidate repository | Examples |
| :--- | :--- | :--- |
| Frontend and Next.js | [`vercel-labs/agent-skills`](https://github.com/vercel-labs/agent-skills) | `react-best-practices`, `web-design-guidelines` |
| UI polish and documents | [`anthropics/skills`](https://github.com/anthropics/skills) | `frontend-design`, `webapp-testing`, `skill-creator`, `docx`, `pdf`, `pptx`, `xlsx` |
| React Native and Expo | [`expo/skills`](https://github.com/expo/skills) | `expo-dev-client`, `expo-module` |
| Postgres and auth | [`supabase/agent-skills`](https://github.com/supabase/agent-skills) | `supabase-postgres-best-practices` |
| Containers | [`docker/skills`](https://github.com/docker/skills) | `docker-build-strategies`, `docker-compose-patterns`, `docker-destructive-guardrails` |
| Edge and payments | [`cloudflare/skills`](https://github.com/cloudflare/skills), [`stripe/ai`](https://github.com/stripe/ai) | `cloudflare`, `stripe-best-practices` (sandbox first, restricted keys only) |

#### Install commands

Run each command only after its gate is approved where Section 1.3 requires it. Before running a command, check its help output for the scope flag. If the CLI installs globally by default, stop and ask for approval. The command syntax below must be confirmed against the installed CLI version.

```bash
# === LAYER 1 [GATE: global install] — choose ONE spine ===
# Option A
agy plugin install https://github.com/addyosmani/agent-skills.git
# Option B (optional telemetry off for this session only)
# export SUPERPOWERS_DISABLE_TELEMETRY=1
# agy plugin install https://github.com/obra/superpowers.git

# Discovery and hygiene skills: confirm project scope first
npx skills add mattpocock/skills --skill grill-with-docs --skill improve-codebase-architecture --agent antigravity

# === LAYER 2A — run inside $PROJECT_ROOT ===
for skill in \
  ml-kit-genai-prompt-api litert-runtime litert-lm appfunctions \
  android-intent-security android-permissions-security play-policy-insights \
  r8-analyzer testing-setup edge-to-edge jetpack-compose-performance; do
  android skills add "$skill" --project=.
done

# Community skills not covered by the command above. Copy each folder into a flat slug folder, then review it before committing:
#   google-ai-edge/litert-samples       skills/on-device-verification   -> .agents/skills/on-device-verification/
#   chrisbanes/skills                   kotlin-concurrency-and-flow, compose-state-and-effects,
#                                       compose-ui-testing-patterns, gradle-run  -> .agents/skills/<slug>/
#   skydoves/android-testing-skills     testing-coroutines-with-runtest, writing-espresso-tests -> .agents/skills/<slug>/
#   DragonJAR/Android-Pentesting-Skill  android-pentesting (static and MASVS mode only; no Frida)
```

### 3.6 MCP Servers and Tool Permissions (user configures once, in the IDE)

- **MCP servers** (IDE: `...` > **MCP Servers** > **Manage MCP Servers**; see the [Antigravity MCP documentation](https://antigravity.google/docs/mcp/)):
  1. **GitHub MCP**: issues, pull requests, CI status, and releases. The access token is stored in the IDE credential store, never in the repository.
  2. **Android documentation MCP**: current Android, Compose, Room, SQLCipher, ML Kit GenAI, and LiteRT docs.
- **Tool permissions** (CLI settings, edited by the user only; see the [Antigravity CLI best practices](https://antigravity.google/docs/cli/best-practices/)): keep `toolPermission: "request-review"` enabled for destructive commands, Git push and tag operations, manifest permission changes, and signing configuration edits.

---

## SECTION 4: RELEASE GATE SCRIPT

Create `scripts/verify_release_gate.sh` and make it executable. The script:

- runs from the repository root no matter where it is called from
- checks prerequisites and signing environment variables first, without printing their values
- inspects every `classes*.dex` file, not only `classes.dex`
- does not pipe into `grep -q`, which can cause false passes under `pipefail` when the upstream command receives SIGPIPE

```bash
#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
PROJECT_ROOT="$(pwd)"
TMP_DIR="$PROJECT_ROOT/.agentdesk-tmp/gate"
APK="app/build/outputs/apk/release/app-release.apk"
GATE_PHASE="${AGENTDESK_GATE_PHASE:-1}"   # set to 2 from Phase 2 onward

fail() { echo "FAIL: $*" >&2; exit 1; }

for tool in apksigner aapt2 unzip sha256sum; do
  command -v "$tool" >/dev/null 2>&1 || fail "missing tool '$tool' (add Android SDK build-tools to PATH)"
done

for var in AGENTDESK_KEYSTORE_PATH AGENTDESK_KEYSTORE_PASSWORD AGENTDESK_KEY_ALIAS AGENTDESK_KEY_PASSWORD; do
  [ -n "${!var:-}" ] || fail "$var is not set. Release signing reads credentials from environment variables only."
done

mkdir -p "$TMP_DIR"

echo "[1/6] Lint and unit tests"
./gradlew --no-daemon --project-dir "$PROJECT_ROOT" lintDebug testDebugUnitTest

echo "[2/6] Signed release build"
./gradlew --no-daemon --project-dir "$PROJECT_ROOT" assembleRelease
[ -f "$APK" ] || fail "release APK not found at $APK"

echo "[3/6] APK signature"
apksigner verify --verbose "$APK"

echo "[4/6] Permissions"
aapt2 dump permissions "$APK" > "$TMP_DIR/permissions.txt"
if grep -Eq 'android\.permission\.(INTERNET|ACCESS_NETWORK_STATE|USE_FINGERPRINT|PACKAGE_USAGE_STATS)' "$TMP_DIR/permissions.txt"; then
  cat "$TMP_DIR/permissions.txt"
  fail "forbidden or deprecated permission present in release APK"
fi

echo "[5/6] Packaging hygiene and DEX secret scan"
unzip -o -q "$APK" -d "$TMP_DIR/apk"

[ -z "$(find "$TMP_DIR/apk" -name 'DebugProbesKt.bin' -print -quit)" ] \
  || fail "DebugProbesKt.bin leaked into release APK"

if [ "$GATE_PHASE" -ge 2 ]; then
  [ -n "$(find "$TMP_DIR/apk/lib" -name 'libsqlcipher.so' -print -quit 2>/dev/null)" ] \
    || fail "libsqlcipher.so missing (required from Phase 2)"
fi

DEX_FILES=("$TMP_DIR"/apk/classes*.dex)
[ -e "${DEX_FILES[0]}" ] || fail "no DEX files found in APK"
if grep -aq 'AGENTDESK_AUDIT_CHAIN_HMAC_KEY' "${DEX_FILES[@]}"; then
  fail "hardcoded audit HMAC key string found in release DEX"
fi

echo "[6/6] Checksum"
sha256sum "$APK" > SHA256SUMS.txt
echo "ALL RELEASE GATES PASSED"
cat SHA256SUMS.txt
```

---

## SECTION 5: PHASED PLAN

Execute the phases **in order**. At the end of every phase, stop, report verbatim gate and test output, and wait for user approval before starting the next phase or tagging anything.

Each ticket below is one commit on the phase branch (for example `phase-1/security-and-signing`). Use TDD: write the failing test first.

### Phase 1: `v1.0.1-rc1` (weeks 1–2): Security, Signing, and Manifest Hardening

- **QA-01 Release signing `[GATE: signing config, release.yml]`.** Configure `signingConfigs.release` to read `AGENTDESK_KEYSTORE_PATH`, `AGENTDESK_KEYSTORE_PASSWORD`, `AGENTDESK_KEY_ALIAS`, and `AGENTDESK_KEY_PASSWORD` from the environment. The keystore stays outside the repository and is never committed. Wire `scripts/verify_release_gate.sh` into `.github/workflows/release.yml` after approval.
- **QA-06 Version sync.** Set `versionCode = 2` and `versionName = "1.0.1-rc1"`. Before changing these values, read the current values and report them, because the plan assumes they are still the defaults.
- **QA-03 AppLock on exported components.** Gate `AssistantOverlayActivity` behind `AppLockManager.lockState`: show `LockScreen` with `FLAG_SECURE` while locked, and block voice input and `CommandGateway` until unlocked. Inject `AppLockManager` into `ShareReceiverActivity` and defer ingestion until `MainActivity` unlocks the app. Run the manifest audit from Section 2 rule 4. Add instrumentation regression tests on one emulator serial.
- **QA-04 Six-digit PIN and persistent lockout `[GATE: PIN storage if it changes]`.**
  - Raise the minimum PIN length to 6 digits in `PinDialog` (inside `SettingsScreen`) and in `AppLockManager.enableLock()`.
  - Before changing anything, check how the PIN is stored today. If it is stored in plaintext or without a salt, report it as a finding and stop for approval before changing the scheme.
  - Persist `failed_attempts` and the lockout deadline in storage that survives process death. Apply 5 failures, then 30-second lockouts, doubling each time, capped at 15 minutes.
  - **Reboot handling:** `SystemClock.elapsedRealtime()` resets to zero on reboot, so a stored elapsed-time deadline can become unreachable or can be bypassed. Store the boot ID (`/proc/sys/kernel/random/boot_id`) alongside the deadline. If the boot ID has changed, recompute the remaining lockout from the current boot's elapsed time.
  - Add unit tests for the backoff schedule, process restart, and reboot.
- **QA-05 Remove the hardcoded audit HMAC key `[GATE: crypto]`.** Move `DefaultAuditReceiptSigner` and the key string `AGENTDESK_AUDIT_CHAIN_HMAC_KEY_V1_2026_SECURE` into `src/test` or `testFixtures`. Bind `AndroidKeyStoreAuditReceiptSigner` unconditionally in `AuditModule`. "Fail closed" means audit receipts are not written unsigned, and the user sees a clear error. Remove unused `AES/CBC` references as part of QA-15.
- **QA-11 and QA-15 Manifest and packaging hygiene.** Use `tools:node="remove"` for `ACCESS_NETWORK_STATE` and `USE_FINGERPRINT`. Remove `PACKAGE_USAGE_STATS`. Fix the API 35 `FOREGROUND_SERVICE` declarations. Replace `material-icons-extended` with explicit vector icons. Remove unused `AES/CBC` references. Exclude `DebugProbesKt.bin` in `packaging.resources.excludes`.
- **Phase 1 exit gate:** `./scripts/verify_release_gate.sh` exits `0`, and the AppLock bypass instrumentation tests pass on one emulator serial.

### Phase 2: `v1.1.0` (weeks 3–5): SQLCipher Encryption, Rule Persistence, and Vault v2

- **QA-02 SQLCipher `[GATE: crypto]`.** Add `net.zetetic:sqlcipher-android`. Build `DatabaseKeyProvider`: a 32-byte CSPRNG passphrase, wrapped with `KeyStoreManager` using AES-256-GCM. Pass a `SupportOpenHelperFactory` into `PersistenceModule.provideDatabase()`. Run a one-time `sqlcipher_export` migration from the existing plaintext `agentdesk.db`, then remove the plaintext file only after the migrated copy is verified. Set `AGENTDESK_GATE_PHASE=2` so the gate checks for `libsqlcipher.so`. Add a test that the database file does not begin with the plaintext SQLite header `SQLite format 3`.
- **QA-09 Persistent custom rules.** Add `CustomRuleEntity` and `CustomRuleDao`. Confirm the current Room database version in the database class before writing the migration. The plan assumes version 9, so `MIGRATION_9_10` is correct only if that is true; otherwise renumber and report. Hydrate `RuleEngine` in `AgentDeskApplication.onCreate()`. Add a live rule-test preview in `SettingsScreen`. Test that rules survive process kill.
- **QA-10 Vault v2 `[GATE: KDF parameters]`.** Upgrade `VaultBackupManager` to format `AGENTDESK_VAULT_V2`:
  - PBKDF2-HMAC-SHA256 with 600,000 iterations
  - 64 KB chunked AES-256-GCM streaming, with no 50 MB in-memory buffer
  - Import of existing v1 `AGDK` backups
  - Transactional export and restore of `notes`, `custom_rule`, `knowledge_source`, `document`, `text_chunk`, `conversation_thread`, `conversation_message`, `consent_record`, and `audit_event`
- **QA-14 Redactor hardening.** Add detectors for JWTs, PEM private keys, AWS, GCP, and GitHub keys, SSN, PAN, and Aadhaar numbers, and Luhn-validated card numbers. Add boundary checks so timestamps and UUIDs are not flagged.
- **Phase 2 exit gate:** the raw `agentdesk.db` contains no plaintext, a full vault export, wipe, and restore passes, and custom rules survive process kill.

### Phase 3: `v1.2.0` (weeks 6–9): On-Device AI, Semantic Retrieval, and Production Parsers

- **QA-07 Real on-device model tiers.**
  - Tier 1: implement a real `AiCorePromptApiEngine` on ML Kit GenAI (Gemini Nano). Verify device support at runtime and report it honestly when the device does not support it.
  - Tier 2: replace the keyword stubs in `OnnxLocalSlmProvider` with a real local model. Prefer LiteRT-LM. Confirm the current status of MediaPipe LLM Inference before choosing it. A `llama.cpp` JNI backend with GGUF models is the fallback.
  - Models are sideloaded through a Storage Access Framework picker and verified with SHA-256 (Section 2 rule 6).
  - Verify GPU or NPU residency with the `on-device-verification` skill.
  - Show the active tier in the UI (`Tier 0`, `Tier 1`, or `Tier 2`).
  - Review each model's license before the sideloader accepts it.
- **QA-08 Real embeddings and scalable search.** Replace `String.hashCode()` in `LiteRtEmbeddingGenerator` with an int8-quantized MiniLM or BGE model and a WordPiece tokenizer. Replace the O(N) full-table scan in `HybridRetriever` with either paged int8 scanning or an on-device vector index (HNSW or `sqlite-vec`), fused with FTS5 using reciprocal rank fusion, k = 60. Confirm that `sqlite-vec` works with SQLCipher before adopting it.
- **QA-12 Production PDF and OCR.** Replace the regex-based `PdfTextExtractor` with PdfBox-Android. Add bundled, offline ML Kit Text Recognition for scanned PDFs and shared images.
- **Phase 3 exit gate:** semantic synonym retrieval reaches Recall@3 ≥ 0.85; hybrid query latency is under 50 ms at 5,000 chunks; PDF CMap and OCR tests pass.

### Phase 4: `v2.0.0` (weeks 10–12): Full Ecosystem, Offline Voice, and Store Launch

- **QA-13 Guaranteed offline voice `[GATE: RECORD_AUDIO if not already declared]`.** Replace `SpeechRecognizer` in `OfflineVoiceController` with whisper.cpp or Sherpa-ONNX, using local `AudioRecord`. The Whisper model is sideloaded, not bundled.
- **Ecosystem modules.**
  - `SkillSandbox` and `SkillRegistry`: Ed25519 manifest signatures, verified in code, with `PolicyEngine` gating. Check which Ed25519 operations the Android Keystore supports on the minimum target API, and fall back to a verified library where it does not. `[GATE: PolicyEngine]`
  - `AmbientTriggerEngine`: time, battery, and calendar heuristics without `PACKAGE_USAGE_STATS`. Calendar access needs `READ_CALENDAR` `[GATE: new permission]`.
  - `TaskManagementTool`, `FileOrganizationTool`, `VoiceAudioTool`, and a privacy-safe `LocalDiagnosticsBundle` that is exported only by the user.
  - `DocumentScannerTool`: CameraX and offline OCR. `CAMERA` is a new permission `[GATE: new permission]`.
  - A Help and Trust Guide inside the app.
- **Maintenance and launch.**
  - Add `.agents/workflows/monthly-maintenance.md` and `.agents/workflows/target-sdk-upgrade.md`.
  - Package signed APK, `SHA256SUMS.txt`, and release notes for GitHub Releases `[GATE: publishing]`.
  - Build the Google Play signed AAB `[GATE: upload]`.
  - Build an F-Droid FOSS flavor. The FOSS flavor must exclude Google Play Services, ML Kit, and AICore dependencies. Check each library's license against F-Droid's inclusion policy. `[GATE: flavor dependency set]`
- **Phase 4 exit gate:** 100% airplane-mode end-to-end QA pass on a Pixel device and a mid-tier device; zero Play Console policy warnings; base AAB under 25 MB, measured without sideloaded models.

---

## SECTION 6: IMMEDIATE START COMMAND FOR ANTIGRAVITY

Execute in this exact order:

1. **Confirm safety compliance.** Print `$PROJECT_ROOT`. Confirm that all file writes, project-local skill installs, temporary files, and commands stay inside `$PROJECT_ROOT`, with no changes to external files or running applications.
2. **Complete Step 0 (Section 3).** Create `AGENTS.md`, `.agents/rules/*`, `.agents/workflows/*`, the `.gitignore` entries, and `scripts/verify_release_gate.sh`. Confirm the prerequisites in Section 3.1. List every Layer 1 and Layer 2A skill you have loaded, and any that are missing.
3. **Start Phase 1 on branch `phase-1/security-and-signing`.** Implement QA-06, QA-03, QA-04, QA-05, QA-11, and QA-15 using strict TDD. Also implement QA-01 up to the gate: stop before touching `signingConfigs` or `release.yml`, and wait for approval.
4. **Pause at the Phase 1 gate.** Run `./scripts/verify_release_gate.sh`, report the verbatim output and the contents of `SHA256SUMS.txt`, and wait for approval before tagging `v1.0.1-rc1` or starting Phase 2.
