# Working on JARVIS

## Standing instruction from the owner: "train"
Whenever the owner says **train** (e.g. "train it in X"), add the capability for BOTH:
- **Local AI** — the desktop's local Ollama model and on-device processing on the phone
  (work done on the device itself, no cloud needed), and
- **Cloud AI** — Gemini / OpenAI (chat, vision, image models).

"Training" here means teaching JARVIS the skill so every model can use it, not fine-tuning model weights:
1. Real tools that do the work (desktop: `ITool` registered in `ToolCallingAssistant`; phone: on-device code paths).
2. A skill guide in `src/Council.App/Skills/**/SKILL.md` with triggers, a decision table and exact tool-call examples
   (small local models need concrete examples).
3. A line in the system prompt if the model must know the tool exists.
4. Tests for the tools; Android changes are verified by the "Android companion build" GitHub Actions workflow.
Say plainly in the summary what was and wasn't possible (e.g. cloud APIs that are retired or unreachable).

## Layout
- Desktop (WPF, Windows only): `src/Council.Desktop` (main window `ShellWindow`), shared logic in `src/Council.App`.
- Phone (Android, Kotlin/Compose): `android/JarvisPhone`, fully independent of the laptop.
- Tests: `tests/Council.Dev.Tests` (some tests need Windows: PowerShell/DPAPI).
