---
trigger: always_on
description: System Safety, Isolation & Non-Interference Rules for AgentDesk.
---

# SECTION 1: SYSTEM SAFETY, ISOLATION & NON-INTERFERENCE RULES

**Read and obey these rules before running any command or tool call. Violating any rule in Section 1 is a hard failure.**

## 1.1 Workspace Boundary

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

## 1.2 Process & Application Non-Interference

1. **Do not touch other applications.** Never run `killall`, `pkill`, `taskkill /f`, `Stop-Process -Force`, or stop any service that was not started by this agent for AgentDesk.
2. **Isolate builds, temp files, and ADB.**
   - Run Gradle only through the wrapper (`./gradlew` or `gradlew.bat`) with `--project-dir "$PROJECT_ROOT"`. Use `--no-daemon` for verification runs. Never run `./gradlew --stop` while other Android projects may be open.
   - Put all temporary scripts, logs, and build scratch files in `$PROJECT_ROOT/.agentdesk-tmp/`. Add that folder to `.gitignore`.
   - For instrumentation tests, target exactly one emulator serial (`adb -s <emulator-serial> ...`). Never use a physical device for destructive ADB commands.
   - ADB commands that change app state (`uninstall`, `shell pm clear`) may only name `com.agentdesk.app` or `com.agentdesk.app.debug`. `adb reboot` is banned on every device.
3. **Respect resources.** Never start unbounded parallel Gradle or emulator instances.

## 1.3 Mandatory Approval Gates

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
