# AgentDesk 2027 — Product Requirements Document (PRD)

- **Product:** AgentDesk (`com.agentdesk.app`)
- **Baseline:** `main @ d47b30c0` (`v3.0.0-rc2` + Phase 0.0 hardening, 12 active Gradle modules, 930 passing unit tests, 0 lint errors, `0` forbidden permissions)
- **Target Release Window:** Q1–Q4 2027 (Phases 0–4)
- **Status:** Active Execution (Phase 0A)

---

## 1. Product Vision & Positioning

AgentDesk is a **verifiably offline, software-first mobile agent hub** for everyday Android users—not a developer console and not a cloud chatbot wrapper. All computation, storage, search, and decision-making stay strictly on the user's smartphone with **zero `INTERNET` permission** in the core APK.

Rather than demanding flagship processors or multi-gigabyte model downloads before a user can do anything useful, AgentDesk lets deterministic Kotlin software perform ~80% of everyday work instantaneously (< 50 ms) and wakes tiny, grammar-constrained local models (`270M–4B`) only in 1–3 second bursts when natural language ambiguity actually requires semantic reasoning.

### Non-Goals (Hard Scope Boundaries)
- **No cloud AI fallback or telemetry:** Zero `INTERNET` or `ACCESS_NETWORK_STATE` permissions in the core APK.
- **No autonomous Accessibility screen-scraping bot in Play builds:** Zero `BIND_ACCESSIBILITY_SERVICE` in the Play Store build (prevents Play suspension and 40–67% indirect prompt-injection attack rates).
- **No developer jargon on primary screens:** Never expose `INT4`, `Q4_K_M`, `n_ctx`, `TIER_4GB_LITE`, or manual Hugging Face URLs to everyday users.
- **No silent irreversible side effects:** Every outbound message, file move, or destructive action requires explicit user confirmation.

---

## 2. Target User Personas

| Persona | Typical Hardware | Primary Pain Point | Day-0 Value Delivered |
| :--- | :--- | :--- | :--- |
| **Everyday Budget User** | 4 GB RAM (e.g., Realme 8, Android 10–14) | Slow cloud apps, spotty network, scam SMS/notifications, hunting for PNRs/bills across apps | Instant offline actions, Scam Text Guard, Recall & Copy overlay, Notification Triage — **0 MB model download required** |
| **Student & Young Professional** | 6–8 GB RAM (Mid-range Android 13–16) | Messy Downloads/Screenshots, scattered PDF notes, manual expense tracking | Overnight Second Brain RAG, Offline Bill & Expense SQL Ledger, Batch File Organizer, Lecture Action Extractor |
| **Privacy-First Power User** | 12–24 GB RAM (Flagship Android 15–18) | Wants deep multi-document analysis and reusable automations without cloud exposure | NL-to-Macro Skill Compiler, On-Screen Visual Q&A (`MediaProjection`), Multi-Doc Diff, AppFunctions Provider |

---

## 3. Tiered Feature Requirements (20-Feature Master Matrix)

### Tier A — Fast Mode (4 GB RAM, Phase 1: Feb–Apr 2027)
1. **Natural-Language OS Command Bar (`AssistantOverlayActivity`):** Summon from any screen to set alarms, timers, calendar events, launch apps, or draft messages; deterministic fast-path (< 50 ms) with optional bursty 270M FunctionGemma fallback (< 1.5 s).
2. **Instant Notification & Message Triage:** Opt-in `NotificationListenerService` captures notifications locally, tags OTPs/deliveries/bills/urgent messages, suppresses noise, and supports 1-tap `RemoteInput` replies with mandatory confirmation (zero `READ_SMS`).
3. **Context-Aware "Recall & Copy" Overlay:** Pulls saved PNRs, addresses, phone numbers, and recent captured snippets from encrypted Room/FTS5 straight into the overlay for 1-tap copy without switching apps.
4. **Offline Voice Capture → Structured Action:** Speaks multi-part commands offline (Android 12+ on-device recognizer or optional `sherpa-onnx` pack) into structured reminders, notes, and unsent message drafts.
5. **Privacy-Safe Local Clipboard & `ACTION_PROCESS_TEXT` Actions:** Highlight text in any app → *Scam Check*, *Extract Dates/Tasks*, *Save to Vault*, or *Clean/Shorten* offline.
6. **Compiled Macro & Habit Routines ("If This → Then Do That"):** Converts plain-English routines once into deterministic JSON workflows stored in Room; repeat executions use **0 MB AI RAM**.
7. **Zero-Permission Scam & Phishing Text Guard:** Inspects pasted text, shared messages, and opt-in notification previews locally for urgency, fake UPI/KYC lures, and spoofed links, explaining red flags in plain English.

### Tier B — Standard / Enhanced Mode (6–8 GB RAM, Phase 2: May–Jul 2027)
8. **Private "Second Brain" Document & Screenshot RAG:** Indexes shared PDFs, DOCX, notes, and screenshots overnight while charging (`WorkManager`) into FTS5 + `INT8` quantized vectors for cited offline Q&A.
9. **Batch-Approved Smart File & Download Organizer:** Scans user-granted SAF folders asynchronously while charging, classifies receipts/tickets/notes/IDs, and presents a 1-tap batch approval screen before moving or renaming files.
10. **Offline Expense & Bill SQL Ledger Agent:** Extracts vendor, amount, category, and due date from shared receipts/bills (ML Kit OCR) and payment notifications into an encrypted Room ledger; computes totals via deterministic SQL (zero LLM math hallucinations).
11. **Multi-Turn Research & Study Digest Worker:** Queues 3–5 local PDFs/articles for overnight charging extraction of key points, deadlines, and flashcards delivered as a morning brief.
12. **On-Device Semantic Photo & Screen Memory:** Indexes opt-in screenshot folders incrementally via ML Kit OCR + tags so users search by concept (*"electricity bill"*, *"train ticket"*).
13. **Offline Audio Memo & Lecture Action Extractor:** Strict sequential pipeline (ASR → unload → SLM summary) outputting Summary, Key Decisions/Concepts, and To-Do items.
14. **Personal Message Commitment & Smart Drafting Hub:** Surfaces unanswered commitments from opt-in notification/shared history and drafts local replies with explicit user handoff.

### Tier C — Max Mode (12–24 GB RAM, Phase 3: Aug–Oct 2027)
15. **User-Initiated "Ask About What's On Screen" Visual Agent:** Explicit `MediaProjection` or share-screenshot capture analyzed locally for translation, bill breakdown, or table-to-CSV extraction.
16. **Permission-Gated Cross-App Action Chaining:** Chains 2–4 app steps using Android Intents, Shortcuts, and AppFunctions (`androidx.appfunctions:1.0.0+` provider) with mandatory Critical Point confirmations.
17. **Local Skill Compiler:** Abstracts repeated multi-step workflows into reusable, zero-LLM parameterized templates that invoke the SLM only on failure.
18. **Multi-Document Cross-Verification & Diff Agent:** Side-by-side comparison of two contracts, syllabi, or invoices with exact page citations.
19. **Local Device-Side MCP Host & Sandbox:** Permission-scoped local tool host for user-approved on-device extensions with zero cloud telemetry.
20. **Sandboxed WebView Pocket Dev Companion:** Offline logcat/diff analysis and static HTML/JS preview inside a network-isolated WebView.

---

## 4. Onboarding & User Experience Contract

1. **60-Second Zero-Download Onboarding:**
   - Screen 1: *100% Private & Offline* (OS-verifiable zero `INTERNET` guarantee).
   - Screen 2: *Automatic Hardware Capability Probe* runs silently in the background and selects **Fast**, **Standard**, **Enhanced**, or **Max** mode without technical jargon.
   - Screen 3: *Ready Immediately* — alarms, reminders, file search, Scam Guard, and Recall & Copy work on Day 0. Optional permissions (Notification Access, Call Screening) are requested only when the user enables those helpers.
2. **Consumer Language Rules:**
   - Top status chip reads `"Offline • Ready"` or `"Offline • Smart"`, never `"Tier 0"` or `"INT4"`.
   - Hardware metrics live under **Settings → Device & Performance → Technical details** (collapsed by default).

---

## 5. Release Quality & Success Metrics

| Metric | Tier A Target (4 GB) | Tier B / C Target (8–16 GB) | Verification Gate |
| :--- | :--- | :--- | :--- |
| **Core Compressed Base AAB** | `< 120 MB` (`arm64-v8a` APK `~55–75 MB`) | `< 150 MB` (models externalized) | Gradle size diff / Play Bundle Explorer |
| **Deterministic Fast-Path P95** | `< 50 ms` | `< 50 ms` | Macrobenchmark / JVM latency suite |
| **Bursty Local AI Router P95** | `< 1.5 s` (`270M` GBNF) | `1.0 – 2.5 s` (`1B–4B`) | 120-prompt Golden Eval Harness |
| **Idle Resident Memory (RSS)** | `< 80 MB` (strict stage unload) | `< 80 MB` | `dumpsys meminfo` on 4 GB Realme 8 |
| **Native Binary Compliance** | 100% 16 KB `PT_LOAD` + `GNU_RELRO` | 100% across `arm64-v8a` & `x86_64` | `zipalign -c -P 16` + `scripts/verify_16kb_elf.py` |
| **Zero-Cloud Privacy Gate** | `0` of 8 forbidden permissions | `0` of 8 forbidden permissions | CI `aapt2 dump permissions` gate |
