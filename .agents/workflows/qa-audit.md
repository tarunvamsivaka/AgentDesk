# Workflow: QA Audit

Runs automated release gate verification, static analysis, manifest security checks, and manual test matrix validation.

## Steps

1. **Verify Release Gate Script**:
   - Run the binary release gate script:
     ```bash
     ./scripts/verify_release_gate.sh
     ```
   - Confirm all 6 steps pass:
     - [1/6] Lint and unit tests
     - [2/6] Signed release build
     - [3/6] APK signature
     - [4/6] Permissions (no INTERNET, ACCESS_NETWORK_STATE, USE_FINGERPRINT, PACKAGE_USAGE_STATS)
     - [5/6] Packaging hygiene and DEX secret scan (no DebugProbesKt.bin, no HMAC key)
     - [6/6] Checksum generation

2. **Constitution Integrity Check**:
   - Run:
     ```powershell
     powershell -ExecutionPolicy Bypass -File tools/verify-constitution.ps1
     ```
   - Ensure exit code 0 ("Constitution intact.").

3. **MASVS & Exported Components Audit**:
   - Verify all exported activities enforce `AppLockManager` and `FLAG_SECURE`.
   - Ensure zero cloud egress: no network permissions, sockets, or HTTP clients.

4. **Document Results**:
   - Update `docs/QA_TEST_MATRIX.md` and `docs/PROGRESS_LEDGER.md` with exact observed outputs.
