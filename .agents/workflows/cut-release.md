# Workflow: Cut Release

Governs release versioning, release gate execution, artifact signing, checksum verification, and release tagging.

## Mandatory Approval Gates
- Modifying signing keystores or `keystore.properties` requires explicit approval `[GATE: signing config]`.
- Modifying `.github/workflows/release.yml` requires explicit approval `[GATE: release.yml]`.
- Creating or pushing Git tags or publishing GitHub Releases requires explicit approval `[GATE: publishing]`.

## Steps

1. **Pre-flight Check**:
   - Ensure all phase tickets are merged and all unit/instrumentation tests pass.
   - Confirm version bump in `build.gradle.kts` / version catalogs.

2. **Run Release Gate**:
   - Execute:
     ```bash
     ./scripts/verify_release_gate.sh
     ```
   - Must exit with code 0 ("ALL RELEASE GATES PASSED").

3. **Verify Checksum**:
   - Inspect `SHA256SUMS.txt`.
   - Update `docs/PROGRESS_LEDGER.md` with the verified hash only after passing the release gate.

4. **Tag & Publish (Human Approval Gate)**:
   - Request approval to tag release:
     ```bash
     git tag -a v<version> -m "Release v<version>"
     ```
   - Once approved, push tag and trigger release workflow.
