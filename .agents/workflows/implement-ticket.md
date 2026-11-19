# Workflow: Implement Ticket

Executes an individual ticket with strict Test-Driven Development (TDD) and atomic commits.

## Steps

1. **Verify Pre-conditions**:
   - Ensure clean working tree on the appropriate phase branch.
   - Check if the ticket requires an approval gate (Section 1.3). If yes, obtain user approval first.

2. **Red Phase (Failing Test)**:
   - Write a unit or instrumentation test reproducing the defect or specifying the new feature.
   - Run the test and confirm failure:
     ```bash
     ./gradlew testDebugUnitTest --tests "<TestClass>.<testMethod>"
     ```

3. **Green Phase (Implementation)**:
   - Write minimal, surgical code to make the test pass.
   - Re-run test and confirm pass.

4. **Refactor & Verification**:
   - Clean up code following Kotlin standards and architecture invariants.
   - Run full module checks:
     ```bash
     ./gradlew --no-daemon lintDebug testDebugUnitTest
     ```

5. **Commit**:
   - Stage affected files and commit:
     ```bash
     git add <files>
     git commit -m "type(scope): summary"
     ```
   - Verify commit landed: `git log -1 --oneline`.
