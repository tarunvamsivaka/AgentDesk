# AgentDesk End-User Guide & Operations Manual

**Welcome to AgentDesk!**  
AgentDesk is your adaptive, privacy-first, on-device AI copilot for Android. Unlike conventional cloud assistants that send your voice, text, documents, and contacts to remote data centers, AgentDesk runs **100% locally on your smartphone**. Your personal data never leaves your device.

This guide provides end-to-end instructions for setup, daily use, advanced features, security settings, and data ownership.

---

## Table of Contents
1. [Core Privacy Philosophy](#1-core-privacy-philosophy)
2. [Initial Setup & Onboarding](#2-initial-setup--onboarding)
3. [Conversational Copilot & Chat Interface](#3-conversational-copilot--chat-interface)
4. [Knowledge Capture & Library Ingestion](#4-knowledge-capture--library-ingestion)
5. [Hybrid Knowledge Search](#5-hybrid-knowledge-search)
6. [Human-in-the-Loop Confirmation Cards](#6-human-in-the-loop-confirmation-cards)
7. [Custom Rule Builder & Real-Time Test Preview](#7-custom-rule-builder--real-time-test-preview)
8. [Encrypted Vault Backup & Restore](#8-encrypted-vault-backup--restore)
9. [Audit Trail & Local Diagnostics Export](#9-audit-trail--local-diagnostics-export)
10. [Data Ownership & Complete Local Erasure](#10-data-ownership--complete-local-erasure)
11. [Troubleshooting & Frequently Asked Questions](#11-troubleshooting--frequently-asked-questions)

---

## 1. Core Privacy Philosophy

AgentDesk was engineered around a single fundamental premise: **your personal intelligence belongs exclusively to you**.

- **Zero Cloud Egress:** AgentDesk does not request or possess the Android `INTERNET` permission. The app has no ability to establish network sockets, query remote servers, send analytics, or sync to third-party clouds.
- **On-Device Artificial Intelligence:** Intent parsing, natural language processing, vector similarity embeddings, and task automation are executed entirely by local machine learning models running on your device's NPU, GPU, and CPU.
- **Transparent System Interfaces:** AgentDesk never silently sends an SMS message, dials a phone call, or modifies your calendar in the background. Sensitive actions always launch the native Android system dialogs, placing you in direct control.
- **Cryptographic Auditability:** Every action evaluated or rejected by the system is permanently recorded in a tamper-evident, append-only cryptographic audit chain on your device.

---

## 2. Initial Setup & Onboarding

When you launch AgentDesk for the first time, you are guided through a 3-step setup designed to calibrate the assistant to your device's hardware capabilities:

```mermaid
flowchart LR
    S1["Step 1: Privacy Consent"] --> S2["Step 2: Device Hardware Scan"]
    S2 --> S3["Step 3: Device Tier Calibration"]
    S3 --> S4["Main Workspace (ChatScreen)"]
```

### Step 1: Privacy Declaration & Consent
Review AgentDesk's core privacy principles. You will see a clear breakdown showing that cloud sync is disabled, no user tracking exists, and all data storage is local. Tap **Accept & Continue**.

### Step 2: Hardware Diagnostic Profiling
AgentDesk automatically profiles your device's hardware:
- Total and available RAM (Random Access Memory)
- Number of active CPU cores and SoC architecture
- Battery state and thermal headroom
- Presence of on-device neural accelerators (Android AICore, NNAPI, or LiteRT GPU delegate)

### Step 3: Hardware Tier Calibration
Based on the diagnostic scan, AgentDesk assigns your device to an optimized operational tier:
- **Emergency Tier (<2 GB RAM or Severe Thermals):** Ultra-lightweight deterministic regex engine; disables memory-heavy background indexing to protect battery life.
- **Lite Tier (2 GB – 4 GB RAM):** 4-bit quantized Small Language Model (SLM) with aggressive memory trimming.
- **Balanced Tier (4 GB – 8 GB RAM):** Standard quantized SLM + local vector embedding model for hybrid semantic search.
- **Full Tier (>8 GB RAM & AICore):** High-throughput neural processing with zero compromise in speed or context window.

Tap **Get Started** to open your main workspace.

### Setting Up App Lock (Biometrics & PIN)
To secure your assistant against unauthorized physical access:
1. Tap the **Settings** icon in the top navigation bar.
2. Scroll to the **Security & Privacy** section.
3. Toggle **App Lock** on.
4. If your device supports fingerprint or face authentication, AgentDesk binds to Android's hardware-backed biometric security (`StrongBox` / `TEE`).
5. Set a 4-to-8 digit PIN as a fallback. Your PIN is protected using **PBKDF2 with 100,000 hashing rounds** and a random salt.
   > [!NOTE]
   > AgentDesk protects against brute-force attacks: entering an incorrect PIN 5 times activates an exponential lockout (starting at 30 seconds and doubling with each subsequent failure up to ~32 minutes).

---

## 3. Conversational Copilot & Chat Interface

The **Chat Screen** is your primary interface for interacting with AgentDesk.

```
+-------------------------------------------------------------+
| [?] Help    AgentDesk Copilot              [Settings] [Lib] |
+-------------------------------------------------------------+
|                                                             |
|  [AgentDesk] Hello! How can I assist you on-device today?   |
|                                                             |
|                          [User] Schedule team sync at 3pm   |
|                                                             |
|  +-------------------------------------------------------+  |
|  | ACTION CONFIRMATION: Calendar Event                   |  |
|  | Title:   Team Sync                                    |  |
|  | Time:    Today, 3:00 PM                               |  |
|  | [Proceed - Opens Calendar]       [Cancel Action]      |  |
|  +-------------------------------------------------------+  |
|                                                             |
|  [Chip: Today's Tasks] [Chip: Device Health] [Chip: Notes]  |
|                                                             |
| [ Type your command or question...                ] [Send]  |
+-------------------------------------------------------------+
```

### Conversational Features
- **Natural Language Interaction:** Ask questions about your imported documents, request quick notes, set timers, draft messages, or manage alarms.
- **Quick Action Chips:** Tap suggestion chips at the bottom of the screen to quickly check device battery health, view recently indexed notes, or see upcoming reminders.
- **Dual-Path Execution:**
  - **Instant Fast-Path (<5 ms):** Common commands (e.g., *"set alarm at 7:00 AM"*, *"open Maps"*, *"set timer for 10 minutes"*) are parsed instantly via compiled regular expressions without waking the neural model.
  - **Neural SLM Path:** Ambiguous, multi-part, or conversational queries are routed to your on-device Small Language Model for semantic reasoning.
- **Resource-Aware Throttling:** If your device battery drops below 20% (while discharging) or your device becomes thermally hot, AgentDesk automatically switches to low-power clarification chips to conserve battery.

---

## 4. Knowledge Capture & Library Ingestion

AgentDesk enables you to build a personal, searchable on-device knowledge base from your files and daily notes.

### 4.1 Importing Files via Storage Access Framework
1. Tap the **Library** icon in the top app bar.
2. Tap the **Import Folder** button.
3. Android's native system file picker opens. Select any folder containing documents you wish to index.
4. **Supported Document Formats:**
   - **Markdown (`.md`)**
   - **Plain Text (`.txt`)**
   - **PDF Documents (`.pdf`)**
   - **Microsoft Word (`.docx`)**

### 4.2 Quarantine & Ingestion Hardening
To safeguard your device against malicious documents (such as indirect prompt injection or zip bombs):
- Files are copied into an isolated sandbox quarantine cache (`ingest_quarantine`).
- Documents are capped at **25 MB** per file.
- Header magic bytes are validated (`%PDF-`, `PK\x03\x04`, UTF-8).
- Word documents (`.docx`) are parsed with strict XML entity injection (XXE) and zip-bomb decompression caps.
- All extracted text is assigned `DataProvenance.UNTRUSTED_EXTERNAL`, preventing external text from commanding your device without your explicit permission.

### 4.3 Sharing via Android System Share Sheet
You can capture content from other applications (Chrome, Gmail, WhatsApp, Notes) directly into AgentDesk:
1. In any app, highlight text, an image, or a file, and tap **Share**.
2. Select **AgentDesk** from the Android Share Sheet.
3. Choose whether to **Save as Note**, **Add to Knowledge Library**, or **Ask Copilot**.

### 4.4 Quick Notes
In the Library tab, tap the **Add Note (+)** button to jot down quick thoughts, meeting minutes, or ideas. Tap any note card to expand and edit the text inline.

---

## 5. Hybrid Knowledge Search

AgentDesk features an on-device hybrid search engine combining two retrieval techniques:

```mermaid
flowchart TD
    UserQuery["User Search Query"] --> FastFTS["SQLite FTS4 Full-Text Search (Exact keywords, Porter Stemming)"]
    UserQuery --> VectorSearch["LiteRT Vector Embeddings (Semantic concepts & synonyms)"]
    FastFTS --> RRF["Reciprocal Rank Fusion (RRF Algorithm)"]
    VectorSearch --> RRF
    RRF --> RankedResults["Privacy-Preserving Search Results"]
```

1. **Full-Text Keyword Search (FTS4):** Matches exact keywords, prefixes, and word stems using SQLite's high-speed FTS4 engine.
2. **Semantic Vector Search:** Converts your query into a mathematical vector embedding locally on your device, matching concepts even when exact words differ (e.g., searching for *"vehicle maintenance"* finds notes containing *"car oil change"*).
3. **Reciprocal Rank Fusion (RRF):** Merges keyword and semantic results to surface the most relevant chunks with zero cloud latency.

---

## 6. Human-in-the-Loop Confirmation Cards

Safety is enforced through **non-model Confirmation Cards**. When an agent operation touches external communication channels, personal calendars, or hardware alarms, AgentDesk pauses and presents an interactive Material 3 dialog:

```
+----------------------------------------------------------+
|  CONFIRM ACTION: Draft SMS                               |
|                                                          |
|  AgentDesk prepared an SMS draft based on your request.  |
|                                                          |
|  Recipient:   [ +1 (555) 123-4567                      ] |
|  Message:     [ Running 10 mins late, see you soon!    ] |
|                                                          |
|  [PROCEED (Opens SMS App)]              [CANCEL]         |
+----------------------------------------------------------+
```

### Key Confirmation Features:
- **Native Compose Security:** The confirmation card is written 100% in native Kotlin Jetpack Compose. The on-device language model cannot inject HTML, web views, or deceptive click targets.
- **In-Place Parameter Editing:** You can tap on any parameter field (such as the recipient's phone number or message text) to edit it directly before approving.
- **Transparent System Intent Handoff:**
  - Tapping **Proceed** does **not** send the message silently in the background. Instead, it launches your default Android SMS app (e.g., Google Messages, Samsung Messages) with the recipient and text pre-filled.
  - You must physically tap the send button in your carrier's messaging app to transmit the message.
- **Zero-Footprint Cancellation:** Tapping **Cancel** or tapping outside the dialog immediately revokes the action, commits a `CANCELLED` event to your local audit trail, and deletes any pending task state.

---

## 7. Custom Rule Builder & Real-Time Test Preview

AgentDesk gives you full control over how your voice and text commands are interpreted through the **Custom Rule Builder** in **Settings**.

### 7.1 Creating a Custom Rule
1. Open **Settings** -> **Custom Rules**.
2. Tap **Add Rule**.
3. Enter your **Trigger Phrase** (e.g., *"workout log"* or *"emergency beacon"*).
4. Select the **Target Intent** (e.g., `note.create`, `system.set_alarm`, `maps.navigate`).

### 7.2 Interactive Real-Time Rule Test Preview
Before saving or when experimenting with phrases, use the built-in **Rule Test Preview Card**:

```
+----------------------------------------------------------+
| [Science Icon] Rule & Safety Test Preview                |
| Test command phrases in real-time against safety policies|
|                                                          |
| [Play Icon] Phrase: [ text Alice saying dinner tonight ] |
|                                                          |
| +------------------------------------------------------+ |
| | [Warning Icon] Policy Decision: CONFIRM              | |
| | Matched Intent: message.draft_sms                    | |
| | Risk Level: HIGH                                     | |
| | Evaluated Parameters:                                | |
| |   * contact: "Alice"                                 | |
| |   * message: "dinner tonight"                        | |
| +------------------------------------------------------+ |
+----------------------------------------------------------+
```

### Understanding Policy Badges:
- **Green ALLOW Badge:** The phrase matches a safe, read-only or local write intent (e.g., reading battery health, creating a quick note). It will execute automatically without interrupting you.
- **Amber CONFIRM Badge:** The phrase matches an externally visible or sensitive intent (e.g., drafting an SMS, placing a phone call, creating a calendar event). The app will display a mandatory Confirmation Card.
- **Red REJECT Badge:** The phrase attempts a forbidden intent (such as silent SMS sending, background call placement, or silent file deletion). The PolicyEngine permanently denies execution.

---

## 8. Encrypted Vault Backup & Restore

Because AgentDesk does not connect to the cloud, you maintain sole ownership of your backup files using hardware-encrypted offline vault archives (`.agentdesk`).

```mermaid
flowchart LR
    LocalData["Notes, Documents, Habits, Audit Logs"] --> PBKDF2["PBKDF2 Key Derivation (600,000 Rounds)"]
    Password["User Master Passphrase"] --> PBKDF2
    PBKDF2 --> DualEnc["Dual-Layer Encryption: AES-256-GCM + HMAC-SHA256"]
    DualEnc --> VaultFile[".agentdesk Vault Archive File"]
```

### 8.1 Exporting an Encrypted Vault Backup
1. Go to **Settings** -> **Backup & Vault**.
2. Tap **Export Encrypted Vault**.
3. Enter a strong master passphrase.
   > [!IMPORTANT]
   > AgentDesk does not hold master keys or recovery accounts. If you forget this passphrase, your vault file **cannot be decrypted by anyone**, including the developers.
4. Android's Storage Access Framework prompts you to select a destination:
   - Save to internal storage (e.g., `Downloads/`).
   - Save directly to a removable MicroSD card.
   - Save to an attached USB-C drive.
5. The resulting file has the `.agentdesk` extension and is protected by **PBKDF2 with 600,000 rounds** and **AES-256-GCM** encryption.

### 8.2 Restoring from a Vault Archive
1. On your new or formatted Android device, install AgentDesk.
2. Go to **Settings** -> **Backup & Vault** -> **Restore from Vault**.
3. Select your `.agentdesk` file using the system picker.
4. Enter the master passphrase. AgentDesk verifies the archive's cryptographic integrity and restores your notes, indexed chunks, rules, and preferences.

---

## 9. Audit Trail & Local Diagnostics Export

Transparency and verifiability are core pillars of AgentDesk. Every command evaluation and tool execution is recorded on-device.

### 9.1 Inspecting the Audit Trail
1. Open **Settings** -> **Audit Trail & Logs**.
2. Browse the chronological log of every action processed by the agent.
3. Each entry displays:
   - Timestamp and actor (`USER` or `SYSTEM`)
   - Intent name (e.g., `note.create`, `message.draft_sms`)
   - Policy verdict (`ACCEPTED`, `ACCEPTED_WITH_CONFIRMATION`, `DENIED`)
   - Action Hash ($H_A$) and Chained Receipt Digest ($R_i$)

### 9.2 Exporting Your Audit Trail
You can export your audit logs for personal verification or compliance:
1. In the Audit Trail screen, tap **Export Logs**.
2. Select your preferred format:
   - **JSON (`.json`):** Machine-readable structured log containing full sequence digests and policy decisions.
   - **Plain Text (`.txt`):** Human-readable chronological report.
3. **Automated PII Redaction:** All exported logs automatically pass through the internal `Redactor`. Phone numbers, credit cards, authentication tokens, and email addresses are replaced with clean placeholders (e.g., `[PHONE]`, `[CARD]`, `[TOKEN]`).

### 9.3 Exporting Local Device Diagnostics
If you experience performance issues:
1. Navigate to the **Health** screen.
2. Tap **Export Diagnostics Bundle**.
3. A sanitized JSON bundle is generated containing device hardware specs, thermal history, storage space, and error logs (with zero PII).

---

## 10. Data Ownership & Complete Local Erasure

You retain absolute authority over your data.

### Nuclear Data Wipe ("Delete All Local Data")
If you wish to decommission the app, return a borrowed phone, or purge your history:
1. Open **Settings**.
2. Scroll to the bottom and tap **Delete All Local Data**.
3. A confirmation prompt explains that this action is permanent and cannot be undone.
4. Confirm by tapping **Erase Everything**.
5. AgentDesk executes an **atomic multi-table database transaction**:
   - Drops all vector text chunks and semantic indices.
   - Deletes all notes and imported document records.
   - Purges all command history and conversation transcripts.
   - Erases all custom user rules and learned habits.
   - Deletes all cryptographic audit events and receipts.
   - Clears DataStore preferences and biometric master keys.
6. The app resets to its initial clean-install state.

---

## 11. Troubleshooting & Frequently Asked Questions

### Frequently Asked Questions

**Q: Does AgentDesk consume cellular data or Wi-Fi?**  
**A:** No. AgentDesk contains zero networking code and zero network permissions. It functions identically whether your phone is in Airplane Mode, connected to Wi-Fi, or in an area without cell reception.

**Q: Why does AgentDesk open my messaging app instead of sending texts directly?**  
**A:** To ensure absolute safety. By delegating communication to Android's native system dialogs (`smsto:`), you can always inspect the exact message and recipient before pressing send. No background software can secretly send messages on your behalf.

**Q: Can I backup my AgentDesk data to Google Drive?**  
**A:** AgentDesk deliberately excludes its database from automatic cloud backups to protect your privacy. To store a backup in Google Drive or external storage, export an **Encrypted Vault Backup (`.agentdesk`)** with a strong passphrase, and upload that encrypted file manually.

**Q: What happens if I revoke a permission (e.g., Contacts or Calendar)?**  
**A:** AgentDesk degrades gracefully. If Contacts access is denied, you can still type raw phone numbers directly into commands. If Calendar access is denied, the agent will offer to save meeting notes in your local Notes library instead.

**Q: How do I report a security vulnerability?**  
**A:** We take security seriously. Please consult `SECURITY.md` in the project repository or email our dedicated security response team. Reports receive an initial assessment within 48 hours.

---

*AgentDesk — Privacy-First Autonomous On-Device Copilot for Android.*
