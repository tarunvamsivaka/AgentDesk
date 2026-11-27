# Workflow: Plan Phase

Decomposes an upcoming milestone phase into atomic tickets, establishes acceptance criteria, and configures verification gates.

## Steps

1. **Review Requirements**:
   - Inspect `ANTIGRAVITY_MASTER_HANDOVER.md` (Section 5) and `docs/AgentDesk_Complete_Fix_and_Development_Plan.md`.
   - Identify ticket dependencies, required approval gates (`[GATE: ...]`), and affected modules.

2. **Branch Setup**:
   - Create and checkout the dedicated phase branch:
     ```bash
     git checkout -b phase-<N>/<phase-slug>
     ```

3. **Task Decomposition**:
   - Break phase deliverables into atomic tickets (each sized for ~100-250 LOC).
   - Ensure each ticket defines:
     - Failing test reproducing defect or verifying requirement.
     - Files to modify/create.
     - Verification command.
     - Required approval gate (if touching keys, crypto, permissions, signing).

4. **Approval Check**:
   - If any ticket requires approval under Handover Section 1.3, present plan and wait for confirmation before proceeding.
