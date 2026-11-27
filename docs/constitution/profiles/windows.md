# Profile: Windows (PowerShell / cmd)

Load when the agent runs commands on Windows. Adds to the core; never loosens it.

## Forbidden commands (core 2.2, made concrete)

Never run these, or equivalents, against anything outside `$PROJECT_ROOT`:

- Recursive or forced delete: `Remove-Item -Recurse -Force`, `rd /s /q`, `rmdir /s /q`, `del /f /s /q`, `erase /s`, `robocopy ... /MIR` or `/PURGE`
- Disk and system: `format`, `diskpart`, `cipher /w`, `reg add|delete` under `HKLM`, `setx /M`, `Set-ExecutionPolicy`, `bcdedit`
- Downloaded code execution: `iex` / `Invoke-Expression` on downloaded or generated strings, `irm ... | iex`, `iwr ... | iex`, `curl ... | sh`, `powershell -EncodedCommand`
- Privilege escalation: `runas`, `Start-Process -Verb RunAs`, `gsudo`, `sudo`
- Process killing you didn't start: `taskkill /f /im ...`, `Stop-Process -Force -Name ...`
- Git: `git push --force`, `git push --force-with-lease` to shared branches, `git reset --hard` on shared branches, `git clean -fdx`

## Safe deletion inside the root

Before any delete, resolve the path and confirm it starts with the repo root:

```powershell
$root = (git rev-parse --show-toplevel).Trim()
$target = (Resolve-Path -LiteralPath $path).Path
if (-not $target.StartsWith($root, [StringComparison]::OrdinalIgnoreCase)) { throw "Outside root: $target" }
```

Use `-LiteralPath` (no wildcard expansion). Prefer `git rm` for tracked files. Never delete a path built from an unset or empty variable.

## Allowed outside the root (managed by build tools only)

`%USERPROFILE%\.gradle`, `%USERPROFILE%\.npm`, `%USERPROFILE%\.cargo`, `%USERPROFILE%\.nuget`, `%LOCALAPPDATA%\pip\Cache`, `%LOCALAPPDATA%\npm-cache`. Read and write by the tool itself, not by hand-editing. Do not hand-delete these to "fix" a cache problem; use the tool's own cache command (`gradlew --stop`, `npm cache verify`, `cargo clean` in-project).

## Environment

- Do not change the machine or user `PATH`, `ExecutionPolicy`, or persistent environment variables. Use per-process (`$env:NAME=...`) settings.
- Line endings: keep `.gitattributes` with `* text=auto` and `docs/** text eol=lf` so the constitution hash is stable across machines.
- Keep paths short and quoted; use `-LiteralPath` for any path containing `[` or `]`.
- Temp files: `.agent-tmp/` in the project, gitignored.
- Harness setting: add the commands above to the Antigravity terminal deny list as well. Prose alone is not a control.
