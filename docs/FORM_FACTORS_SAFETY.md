# AgentDesk Multi-Device Form Factors & Safety Architecture

> **Status:** Final Architectural Specification (Phase 5)  
> **Scope:** Tablets, Foldables, Desktop Modes, Wear OS Companion, and Android Auto  
> **Safety Invariant:** Contextual capability throttling and mandatory multi-modal confirmation gates

---

## 1. Overview & Core Safety Principles

As AgentDesk expands beyond standard handheld smartphones into tablets, foldables, external desktop docks, smartwatches, and automotive displays, the interaction surface changes dramatically. 

A tool invocation that is safe while seated at a desk can be catastrophic while operating a motor vehicle at 100 km/h. Therefore, **form factor and environmental context directly modulate the `PolicyEngine` risk tiering and confirmation requirements**.

```
┌────────────────────────────────────────────────────────────────────────┐
│                        Form Factor Hierarchy                           │
├───────────────────┬────────────────────────────────────────────────────┤
│ Form Factor       │ Risk Modulation Policy                             │
├───────────────────┼────────────────────────────────────────────────────┤
│ Tablets & Docks   │ Full capability, multi-pane UI, clipboard boundary │
│ Foldables         │ Posture-aware layout, folding-state continuity     │
│ Wear OS Watch     │ Read-only complications, strict PIN, no Tier 3     │
│ Android Auto      │ Strict velocity gating, mandatory 2-step audio     │
└───────────────────┴────────────────────────────────────────────────────┘
```

---

## 2. Android Auto & In-Vehicle Safety Architecture

Vehicle integration presents the highest safety risk due to driver cognitive distraction.

### 2.1 The Automotive Velocity Gate Invariant

```
                         [ Voice / Assistant Command ]
                                      │
                                      ▼
                        ┌───────────────────────────┐
                        │ Vehicle Speed Sensor Check│
                        └─────────────┬─────────────┘
                                      │
                   ┌──────────────────┴──────────────────┐
                   ▼                                     ▼
           Speed > 0 km/h (Moving)               Speed == 0 km/h (Parked)
    ┌───────────────────────────────┐     ┌───────────────────────────────────┐
    │ - TIER 3 ACTIONS LOCKED       │     │ - Standard PolicyEngine evaluation│
    │   (SMS, Dial, Email, Calendar)│     │ - Screen touch confirmation       │
    │ - Only local informational    │     │   allowed                         │
    │   queries permitted           │     └───────────────────────────────────┘
    │ - Two-step spoken voice       │
    │   confirmation REQUIRED       │
    └───────────────────────────────┘
```

### 2.2 Rules for In-Vehicle Execution

1. **Velocity Gating (`CarPropertyManager.PERF_VEHICLE_SPEED`)**:
   - When vehicle speed $> 0\text{ km/h}$, all direct messaging, external calling, and note editing are restricted.
   - Any external action (e.g. dialing emergency contact or drafting SMS) is held in pending state until explicitly approved via an un-interruptible 2-step spoken audio challenge.
2. **Mandatory Spoken Two-Step Confirmation**:
   - The model is **never** permitted to generate spoken confirmation acceptance tokens.
   - The system executes a fixed, deterministic spoken prompt:  
     *“You asked to send a message to Alice saying: ‘Running 10 minutes late’. Say ‘Confirm’ to open your messaging app, or say ‘Cancel’.”*
   - Only exact speech recognition tokens matching the acoustic model's high-confidence threshold are accepted.
3. **No Screen Touch Traps**:
   - Touch targets must adhere to automotive driver distraction guidelines (min 76x76dp touch targets, max 2 actions per screen, zero pagination beyond 4 items).
4. **Forbidden Intents Remain Forbidden**:
   - `message.send_sms_silent`, `call.place_silent`, and other forbidden intents remain permanently blocked, regardless of vehicle state.

---

## 3. Wear OS Companion Architecture

The Wear OS companion app operates as an ambient peripheral display and voice capture endpoint.

### 3.1 Constraints & Invariants

```
┌────────────────────────────────────────────────────────┐
│               Wear OS Device Sandbox                   │
│                                                        │
│  [ Read-Only Complications ]                           │
│  - Daily briefing summary                              │
│  - Next calendar appointment                           │
│  - Pending task count                                  │
│                                                        │
│  [ Local Audio Capture ]                               │
│  - Ephemeral voice capture buffer                      │
│  - Relayed securely over Bluetooth to handheld host    │
│  - No local LLM execution on resource-constrained MCU  │
│                                                        │
│  [ Security Gate ]                                     │
│  - Wrist-detection required (lock on removal)          │
│  - No Tier 3 tool execution without handheld confirm   │
└────────────────────────────────────────────────────────┘
```

1. **Host-Dependent Processing**: Wear OS watches typically lack the RAM and NPU required for 3B–7B parameter models. Audio is streamed over encrypted Bluetooth LE to the paired host phone running the on-device SLM.
2. **Wrist Detection & Hardware Lock**: If the smartwatch is removed from the user's wrist (optical sensor disconnect), the local app immediately enters lock mode requiring the user's PIN before displaying notes or knowledge cards.
3. **Restricted Tool Tier**: Smartwatches cannot directly initiate external communications (`smsto:`, `tel:`, `mailto:`) autonomously. Any tool proposed from a watch voice command generates a notification on the paired phone requiring phone unlock.

---

## 4. Foldables & Multi-Posture Devices

Foldable form factors (clamshell and book-style) transition dynamically between states:

### 4.1 Posture States & UI Adaptation

| Device Posture | Typical Angle | UI Layout Strategy | Agent Interaction Behavior |
| :--- | :--- | :--- | :--- |
| **Closed / Cover Screen** | $0^\circ$ | Single compact column (similar to compact phone) | Quick voice capture, glanceable cards, quick confirm. |
| **Tabletop / Flex Mode** | $75^\circ - 115^\circ$ | Top half: ambient briefing / video. Bottom half: touch controls & keyboard. | Hands-free ambient briefing; bottom half displays `ConfirmationParameterCard`. |
| **Fully Unfolded** | $180^\circ$ | Dual-pane split-screen: Left pane: chat & history. Right pane: active note, knowledge graph, citations. | Full multitasking; drag-and-drop of document snippets into knowledge repository. |

### 4.2 Security Boundaries on Multi-Window & Drag-and-Drop

1. **Clipboard & Drag Isolation**: Untrusted content dragged from third-party browser or social apps into AgentDesk must pass through the `DataProvenance.UNTRUSTED_EXTERNAL` pipeline.
2. **Window Security (`FLAG_SECURE`)**: When the foldable is half-folded or mirrored to an external screen, sensitive screens (PIN lock, vault keys) maintain `FLAG_SECURE` so external HDMI or wireless displays render black pixels.

---

## 5. Tablets & Desktop DeX Mode

Large screens and keyboard docks transform AgentDesk into a knowledge workspace workstation.

### 5.1 Architecture & Ergonomics

1. **Dual-Pane / Master-Detail Navigation**:
   - Master list (left column 360dp): Sessions, documents, tasks, and audit log.
   - Detail area (right expanding column): Conversation thread, source citations, and parameter cards.
2. **Hardware Keyboard Shortcuts**:
   - Comprehensive accessible shortcuts: `Ctrl+Enter` (send message), `Esc` (dismiss confirmation card), `Ctrl+F` (search knowledge), `Ctrl+N` (new note).
3. **Multi-Window Sandboxing**:
   - When running in Samsung DeX or Android Desktop Mode, app state is decoupled from window resizing events without dropping coroutine execution or in-flight model inference.
4. **Local File System Access Restrictions**:
   - Even on desktop mode, file system interactions remain strictly sandboxed via Android Storage Access Framework (`ACTION_OPEN_DOCUMENT`). Direct raw POSIX access to root storage is denied.

---

## 6. Form Factor Verification Matrix

| Form Factor | Test Suite / Verification Mechanism | Pass Criteria |
| :--- | :--- | :--- |
| **Tablets** | Compose Multiplatform Preview & Foldable Emulator (10", 12") | 0 horizontal overflow, responsive two-pane layout at $\ge 840\text{dp}$. |
| **Foldables** | Jetpack WindowManager FoldingFeature Test | Smooth posture transitions between Closed, Tabletop, and Unfolded without activity restart. |
| **Wear OS** | Wear OS Emulator (API 34) | Complications update within 15s; wrist removal locks screen immediately. |
| **Android Auto** | Desktop Head Unit (DHU) Automotive Test Harness | Velocity $> 0\text{ km/h}$ locks visual confirmation touch targets; 2-step audio mandatory. |
