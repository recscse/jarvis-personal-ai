# JARVIS repository instructions

At the start of every coding task, read `/AGENTS.md` and `/docs/AI_AGENT_START_HERE.md`. These are the canonical engineering and cross-session handoff instructions.

Also inspect:
- `README.md` for product scope and repository structure.
- `docs/IMPLEMENTATION_PLAN.md` for milestone acceptance criteria.
- The latest dated entry in `docs/ENGINEERING_LOG.md` for actual implementation status, verification and next task.
- `docs/LOCAL_MODEL_RUNTIME.md` when touching inference, model import, conversation or voice.

Do not rely on chat history or ask the owner to repeat known project context. Check Git status/branch, current PR and CI state before editing. Use the connected GitHub/Notion integration or Git CLI/`gh` for those systems; do not use TinyFish for routine repository, PR, CI or Notion work.

Preserve Android-first/local-first boundaries, deterministic authorization and verification. Treat model output as untrusted. Add tests for behavior changes, run the strongest available Gradle/Android checks, and distinguish local harness results from real Gradle/JUnit, APK and device verification. Update the implementation plan, engineering log and private Notion JARVIS project page when durable progress changes. Never merge, publish or deploy without explicit authorization.
