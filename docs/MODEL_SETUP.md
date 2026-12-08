# Offline Model & Super-Agent Setup Guide

AgentDesk ships with **zero bundled model weights** and **zero cloud egress** (`0` `INTERNET` and `0` `ACCESS_NETWORK_STATE` permissions). All neural models are sideloaded locally by you into the app's private storage (`context.filesDir/models/`).

> **Zero-Weight Repository Policy:** Never commit `.tflite`, `.task`, `.bin`, `.gguf`, or `.onnx` weights to Git.

---

## 1. Dense Embeddings (Google LiteRT)

`LiteRtEmbeddingGenerator` (`:knowledge`) executes quantized `.tflite` embedding models via `AndroidLiteRtInterpreterRunner` (`com.google.ai.edge.litert:litert:1.0.1`), supporting both `INT32` and `INT64` input tensors (`input_ids`, `attention_mask`, optional `token_type_ids`) and 2D/3D attention-masked mean pooling.

### Required Files in `filesDir/models/`
1. **Model file** (first match in priority order):
   - `bge-small-en-v1.5-int8.tflite`
   - `bge-small-en-v1.5.tflite`
   - `embedding.tflite`
   - `model.tflite`
   - `model.bin`
   - Any other `*.tflite` or `*.bin` file in `filesDir/models/`
2. **Mandatory companion WordPiece `vocab.txt`** (checked in priority order):
   - `<modelNameWithoutExtension>.vocab.txt` (e.g., `bge-small-en-v1.5-int8.vocab.txt`)
   - `<modelName>.vocab.txt`
   - `vocab.txt`

### Honest Engine Reporting
- **Model + valid `vocab.txt` present:** `activeEngine` reports `"LITERT_INTERPRETER"` (384-dim L2-normalized vectors).
- **Missing model or missing `vocab.txt`:** `LiteRtEmbeddingGenerator` refuses to feed uncalibrated token IDs to the interpreter and falls back cleanly to `HashEmbeddingGenerator`, reporting `activeEngine = "HEURISTIC_FALLBACK"` (128-dim L2-normalized vectors).

### Pushing Embedding Models via ADB (Development / Testing)
```powershell
adb shell "run-as com.agentdesk.app.debug mkdir -p files/models"
adb push bge-small-en-v1.5-int8.tflite /data/local/tmp/
adb push vocab.txt /data/local/tmp/
adb shell "run-as com.agentdesk.app.debug cp /data/local/tmp/bge-small-en-v1.5-int8.tflite files/models/"
adb shell "run-as com.agentdesk.app.debug cp /data/local/tmp/vocab.txt files/models/"
adb shell "rm -f /data/local/tmp/bge-small-en-v1.5-int8.tflite /data/local/tmp/vocab.txt"
```
*(For release builds without `run-as`, import models via Android's Storage Access Framework picker in the app.)*

---

## 2. Local SLM (MediaPipe Tasks GenAI)

`OnnxLocalSlmProvider` (`:agent`) executes **Tier 2** local Small Language Models via `MediaPipeLlmRuntime` (`com.google.mediapipe:tasks-genai:0.10.35`) when Google AICore / Gemini Nano (**Tier 1**) is unavailable on your device.

### Supported Formats & Sideloading (SAF)
- **Supported extensions:** `.task` and `.bin` (e.g., quantized Gemma 1B / Gemma 2B INT4 MediaPipe bundles).
- **Mandatory verification before staging (`loadModelViaSaf`):**
  1. Path-traversal and 4 GB size-cap validation.
  2. **License check:** Either a companion `<model>.license` / `LICENSE` containing recognized open/permissive terms (`apache`, `mit`, `bsd`, `llama`, `gemma`, `openrail`, `permissive`, etc.) or explicit user license acceptance in the UI.
  3. **SHA-256 integrity check:** Companion `<model>.sha256` file or user-supplied 64-char hex digest. Verified results are cached in memory by `(canonicalPath, lastModified, length)` so multi-GB models are not re-hashed on every prompt.

### v3.0 4-Tier RAM Model & Capability Matrix (`RamCapabilityTier`)
`DeviceProfiler` and `ResourceGovernor` classify devices into 4 physical RAM tiers, dynamically tuning model budgets, context windows, UI step limits, SLM idle-unload TTL, and concurrent embedding eviction:

| Physical RAM | `RamCapabilityTier` | Recommended Model | Max Context | Max Steps | Idle Unload | UI Automation | Concurrent Embedding | Offline OCR |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **<= 4.5 GB** (`4 GB`) | `TIER_4GB_LITE` | `0.5B INT4` (`<= 450 MB`) | 1,024 | 2 | 30s (`30_000 ms`) | Fast-Path only (`false`) | `false` (evicts SLM) | `false` |
| **4.5–6.5 GB** (`6 GB`) | `TIER_6GB_MODEST` | `1B–1.5B INT4` (`<= 1.1 GB`) | 2,048 | 4 | 60s (`60_000 ms`) | Single-app UI (max 4 steps) | `false` (evicts SLM) | `true` |
| **6.5–10 GB** (`8 GB`) | `TIER_8GB_EXPANDED` | `2B–3B INT4` (`<= 2.2 GB`) or AICore | 4,096 | 8 | 120s (`120_000 ms`) | Cross-app UI + LiteRT RAG (max 8 steps) | `false` (evicts SLM) | `true` |
| **>= 10 GB** (`12/16/24 GB`) | `TIER_12GB_PLUS_SUPER` | `3B–8B INT4` | 8,192+ | 15 | 180s (`180_000 ms`) | Cross-app UI (max 15 steps) | `true` (SLM + LiteRT) | `true` |

### Automatic Memory Eviction
- **Dynamic Idle TTL:** `OnnxLocalSlmProvider` reads `RamCapabilityProfile.idleUnloadMs` (30s / 60s / 120s / 180s) and automatically unloads `LlmInference` after inactivity.
- **Sequential Embedding Eviction:** On `< 10 GB` devices (`allowConcurrentEmbedding = false`), `ResourceGovernor.prepareForEmbedding()` evicts any loaded SLM before LiteRT indexing starts.
- **OS Memory Pressure:** `AgentDeskApplication.onTrimMemory()` immediately releases `OnnxLocalSlmProvider`, closes `LiteRtEmbeddingGenerator`, and clears the ephemeral `NotificationReplyRegistry`.

---

## 3. Super-Agent Setup on Your Phone (Opt-In)

All cross-app messaging and call-context features are **disabled by default** and operate strictly offline with `Redactor` PII scrubbing and `DataProvenance.UNTRUSTED_EXTERNAL` tagging.

1. **Enable Opt-In Messaging Capture:**
   - Open **Settings → Cross-App Message & Call Context (Opt-In)**.
   - Toggle **Capture opt-in messaging notifications** ON.
   - Select the specific apps you want AgentDesk to read locally:
     - **WhatsApp** (`com.whatsapp`)
     - **WhatsApp Business** (`com.whatsapp.w4b`)
     - **Telegram** (`org.telegram.messenger`)
     - **Signal** (`org.thoughtcrime.securesms`)
     - **Google Messages** (`com.google.android.apps.messaging`)
   - Tap **Notification Access** to grant AgentDesk *Notification Listener* permission in Android System Settings.
2. **Verify `RemoteInput` HITL Replies:**
   - Incoming replyable notifications register an **in-memory-only** `ReplyHandle` in `NotificationReplyRegistry` (max 50 threads, 30-min TTL, never persisted to Room).
   - Ask AgentDesk: *"What did Alice say on WhatsApp?"* (`Intents.MESSAGE_SEARCH`).
   - Ask AgentDesk: *"Reply to Alice saying On my way"* (`Intents.REPLY_NOTIFICATION`).
   - `PolicyEngine` (`RiskLevel.HIGH`, `TIER_3_INTENTS`) will present a `ConfirmationParameterCard` bound by a TOCTOU `commandHash` over `threadKey`, `senderName`, and `replyBody` before dispatching `RemoteInput`.
3. **Enable Offline Call Screening Context:**
   - Toggle **Offline caller context (Call Screening)** ON in Settings.
   - Tap **Call Screening Role** and select **AgentDesk**.
   - Incoming calls are never blocked (`respondToCall` returns immediately); if local contacts + captured messages/notes match, AgentDesk posts a `VISIBILITY_PRIVATE` notification opening `AssistantOverlayActivity` (still protected by `AppLockManager` and `FLAG_SECURE`).
4. **1-Tap Purge:**
   - Tap **Purge Captured Messages** in Settings (or **Delete all local data**) at any time to wipe `captured_messages` from SQLCipher Room storage.

---

## 4. Cross-App UI Automation (Accessibility Service — v3.0)

On devices with **6 GB+ RAM** (`TIER_6GB_MODEST` and above), AgentDesk v3.0 can execute multi-step cross-app tasks via an opt-in `AgentDeskAccessibilityService` (disabled by default):

1. **Enable Accessibility Service:**
   - Open **Settings → Cross-App Message & Call Context (Opt-In) → Cross-App UI Automation (Accessibility)**.
   - Verify your device shows `Eligible (6 GB+ required)` and tap **Open Accessibility Settings**.
   - Enable **AgentDesk Action Agent** in Android Accessibility Settings.
2. **Privacy & Password Protection:**
   - `AccessibilityTreeSerializer` **strictly skips all `isPassword == true` nodes**, prunes invisible/decorative containers, caps snapshots at 60 nodes, and scrubs text through `Redactor`.
   - Sensitive system screens (`com.android.packageinstaller`, `com.google.android.packageinstaller`, credential/biometric dialogs, and Accessibility/Security Settings sub-screens) are hard-blocked.
3. **Floating `TYPE_ACCESSIBILITY_OVERLAY` Action Pill:**
   - Requires **0** `SYSTEM_ALERT_WINDOW` permissions (rendered via `WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY`).
   - **Running:** Displays your active RAM badge (`6GB` / `8GB` / `12GB+`), step counter (`Step 2/4 • ...`), and a high-contrast red **STOP** button to abort immediately.
   - **Safety Gate (`AWAITING_CONFIRMATION`):** Before any irreversible action (`SendDirectMessage`, `ReplyNotification`, or tapping `Send`, `Pay`, `Purchase`, `Delete`, `Transfer`, `Confirm`), the pill expands over WhatsApp/SMS with **Approve** and **Reject** buttons so nothing is ever sent without your explicit tap.
