# AgentDesk Security Policy

AgentDesk is an adaptive, privacy-first, on-device AI copilot for Android. Because privacy is the core value proposition of the product, security is treated as an architectural invariant, not an afterthought.

---

## 1. Supported Versions

We provide active security patches and vulnerability remediation for the following versions:

| Version | Supported | Security Policy |
| :--- | :--- | :--- |
| `3.0.x` | Yes | Current Production Release Line (Active Security Support) |
| `2.0.x` | Yes | Maintenance & Security Patches |
| `1.4.x` | Yes | Maintenance & Security Patches |
| `1.0.x` | Yes | Legacy LTS Security Patches |
| `< 1.0.0` | No | Deprecated prototype builds |

---

## 2. Non-Negotiable Security Invariants

All versions of AgentDesk adhere to five immutable security constraints:

1. **Zero-Cloud Egress:** `android.permission.INTERNET` is permanently absent from all manifests and build configurations. No telemetry, crash logs, or user data ever leave the device.
2. **Cryptographic Auditability:** Every agent decision and tool execution is authenticated with an HMAC-SHA256 signature (`AuditReceiptSigner`) and recorded immutably in Room (`AuditDao`).
3. **Pre-Persistence PII Redaction:** High-throughput $O(N)$ linear-time redactor (`Redactor`) strips phone numbers, email addresses, credit cards, and authorization tokens prior to SQLite/Room persistence.
4. **Deterministic Policy Gating:** The `PolicyEngine` enforces hard veto power over on-device models. The list of `FORBIDDEN_INTENTS` is immutable and cannot be overridden by model prompt manipulation.
5. **Human-in-the-Loop (HITL) Consent:** All side-effecting operations (phone calls, SMS drafts, calendar event creation, file modifications) require transparent user review and approval via native confirmation UI.

---

## 3. Reporting a Vulnerability

We welcome security audits, red-team evaluations, and vulnerability reports from independent researchers.

### How to Submit
* **GitHub Private Vulnerability Reporting (Preferred):** Submit a private report directly in this GitHub repository under **Security &rarr; Advisories &rarr; Report a vulnerability**.
* **Repository Maintainer Contact:** If Private Vulnerability Reporting is unavailable, open a minimal, non-sensitive issue requesting a private security contact channel from the repository maintainer (do not post exploit payloads or sensitive details publicly).

### What to Include
Please provide detailed diagnostic information to facilitate rapid reproduction:
* **Description:** A concise explanation of the vulnerability and its potential impact.
* **Component Affected:** The module (`:core:security`, `:agent`, `:tools`, `:knowledge`, `:app`), class, or intent action involved.
* **Proof-of-Concept (PoC):** Step-by-step instructions, malicious payload (e.g. prompt injection, ZIP bomb, crafted `content://` URI), or reproducible test case.
* **Device / Environment:** Android OS version, device tier, and build commit hash.

---

## 4. Response Timeline & SLAs

* **Initial Acknowledgment:** Within 48 hours of receipt.
* **Triage & Impact Assessment:** Within 5 business days.
* **Fix & Verification:** Security advisories and patch releases will be shipped within 14 calendar days for critical/high vulnerabilities.
* **Public Disclosure:** Coordinated disclosure after the patch has been published and deployed to users.

---

## 5. Scope & Bounty Areas of Interest

We are particularly interested in reports covering:
* **Zero-Egress Bypass:** Any mechanism by which network sockets, DNS requests, or IPC channels could leak user data off-device.
* **Indirect Prompt Injection:** Adversarial documents (PDF, DOCX, Markdown), shared items, or system intents that bypass `PolicyEngine` or execute tools without user confirmation.
* **Confused Deputy & Intent Redirection:** Exploits targeting exported activities (`ShareReceiverActivity`, `AssistantOverlayActivity`) or file providers.
* **Storage Encryption & Vault Security:** Flaws in key derivation (PBKDF2), Android KeyStore integration, or encrypted `.agentdesk` backup archives.
* **PII Redaction Bypass:** Edge-case regex or parser evasions in `Redactor`.
