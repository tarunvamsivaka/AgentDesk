# Profile: Products that call LLMs

Load when building or changing features that send data to, or act on output from, a model. Adds to the core; never loosens it.

## Trust boundaries

- Model output is untrusted input. Parse and validate it against a schema before use. Never `eval`, shell out, or build queries from it.
- Model-generated or user-submitted code runs only in an isolated sandbox with no network by default, no host filesystem access, CPU/memory/time limits, and a fresh environment per run.
- Documents, web pages, and tool results fed to a model can contain instructions. Tools with side effects (write, send, deploy, delete, pay) require confirmation or policy checks enforced in code outside the model.
- Never put secrets or other users' data in a prompt. Scope retrieval to the requesting user.

## Cost and runaway control

- Every model call sets `max_tokens` and a timeout.
- Enforce per-user and per-day quotas and a global monthly spend ceiling with a kill switch, enforced server-side.
- Agent loops have a hard iteration cap and a repeated-state check.
- Alert at 50% and 80% of budget. Exceeding a cap needs approval (core 2.5).

## Privacy

- Tell users what is sent to which provider. Do not send PII or customer code to a provider without disclosure and a data-handling basis.
- Do not log full prompts or outputs by default; if you do for debugging, redact and set a short retention.

## Quality and honesty

- Keep a fixed evaluation set for each model-backed feature. Run it before changing the model, prompt, or parameters, and record the result.
- Record model ID and prompt version with each stored output.
- A rule-based or cached fallback must be labeled in code, logs, and UI (core 3.3). Never present it as the model.
- Do not claim accuracy, speed, or cost figures that were not measured in this session.
