# JARVIS Council

A Windows-first, .NET 8 personal AI assistant with pluggable cloud/local models, persistent memory, specialist skills, safe workspace and Office tools, public web research, and an explicitly controlled autonomous software-development workflow. A native Android companion can submit commands to the laptop over a private Tailscale network.

## Quick start

Requirements:
- Windows 10/11
- .NET 8 SDK
- Git
- An AI provider: Gemini, OpenAI, local Ollama, or a configured OmniRoute gateway

Clone the repository, open PowerShell in the repository root, then:

```powershell
dotnet restore .\JARVIS.Council.sln
dotnet build .\JARVIS.Council.sln
dotnet test .\JARVIS.Council.sln
dotnet run --project .\src\Council.App\Council.App.csproj

# Optional: inspect local readiness without starting the assistant
dotnet run --project .\src\Council.App\Council.App.csproj -- --doctor
```

The normal startup is the interactive JARVIS assistant. `--doctor` checks the configured AI provider, Ollama models, local vision/OCR, Dhan credential presence, Abaqus launcher, voice runtimes and phone-bridge configuration. It never displays secrets or starts feeds, GUI actions or solver jobs. If no provider key is configured, it starts in mock mode so the local application and tools can still be exercised.

## Windows desktop app (first usable build)

For a first-time local setup, use the one-command installer. It checks for .NET 8 and Ollama, starts the local Ollama service, downloads the small Qwen brain model if needed, saves local-first settings for your Windows user, then builds and launches the desktop app:

```powershell
Set-ExecutionPolicy -Scope Process Bypass
.\scripts\Setup-JarvisDesktop.ps1
```

The core model download is approximately 2 GB. To install the optional vision, engineering OCR, multilingual speech-recognition and speech-synthesis models as well, run:

```powershell
.\scripts\Setup-JarvisDesktop.ps1 -FullLocalStack
```

Use `-NoLaunch` to install/configure without opening the desktop, or `-SkipModelDownload` when the core model is already installed. The optional full stack requires several additional GB of downloads. The installer does not configure a paid cloud provider or start the optional background development worker.

### Install as a desktop app (recommended)

JARVIS opens as a ChatGPT/Claude-style desktop chat app: a sidebar of saved chats (search, pin, rename, delete), a centered conversation with Markdown replies and copyable code blocks, and a rounded composer with voice input, file picker and slash commands. To install it with Start Menu and Desktop shortcuts so you never need a console:

```powershell
Set-ExecutionPolicy -Scope Process Bypass
.\scripts\Install-JarvisApp.ps1                 # add -StartWithWindows to launch at sign-in
```

Re-run it after `git pull` to update the installed app. Keyboard shortcuts: **Enter** send, **Shift+Enter** new line, **Ctrl+N** new chat, **Ctrl+F** search chats, **Ctrl+B** toggle sidebar, **Esc** stop, **Up** (empty composer) edit last prompt. Chats are saved per thread under `%LOCALAPPDATA%\JARVIS\Chats`, encrypted with Windows DPAPI. Starting a new chat resets only the active context; long-term memory, `/remember` facts and learned practices are kept. Closing the window keeps JARVIS in the tray; the Command Center dashboard is available from the sidebar or tray menu.

ChatGPT/Claude-style extras on the desktop:
- **Customize JARVIS** (click your name at the bottom of the sidebar, or the commands menu): custom instructions — what to call you, what JARVIS should know about you, and how it should respond. Applied to every chat; stored encrypted with DPAPI in `%LOCALAPPDATA%\JARVIS\personalization.dat`.
- **Edit & resend**: hover a message you sent and choose Edit — the conversation is rewound to that point and the edited message is sent again.
- **Temporary chat** (top-bar icon on an empty chat): not saved to history or disk; the ⋮ menu can still save it to history or export it.
- **Export as Markdown** from the ⋮ chat menu or a chat's right-click menu in the sidebar.
- **Attachments, no limit on count**: click **+**, drag & drop files or folders onto the window, or paste with **Ctrl+V** (screenshots too). JARVIS reads text and code, PDFs, Word, PowerPoint and Excel locally, and describes images with your vision model (`JARVIS_VISION_PROVIDER`). Files stay available for follow-up questions in the same chat; up to about 600,000 characters of file text go with each message (newest files first).
- **Create image**: click **Create image** in the composer, type `/image <description>`, or just say "draw…" / "create an image of…". Say "make it…" to edit the last picture, or attach a photo to edit it. Uses `GEMINI_API_KEY` (default model `gemini-3.1-flash-image`) or `OPENAI_API_KEY` (`gpt-image-2`); override with `JARVIS_IMAGE_PROVIDER=gemini|openai` and `JARVIS_IMAGE_MODEL`. Images are saved to `Pictures\JARVIS` and can be opened, copied, shown in the folder or edited again. For image creation without the cloud, run a local OpenAI-style image server (for example LocalAI or stable-diffusion.cpp) and set `JARVIS_IMAGE_PROVIDER=local`, `JARVIS_LOCAL_IMAGE_URL=http://localhost:8080/v1` (optional `JARVIS_LOCAL_IMAGE_KEY`; default model `stablediffusion`).
- **Media studio** (the `media_studio` tool, used by every model — local Ollama, Gemini and OpenAI): attach or name a file and ask in plain words.
  - Images: info, resize (pixels or percent), convert (PNG/JPG/WebP/GIF/BMP/TIFF), compress (optionally under a target KB), crop (aspect ratio or area), rotate, flip, brightness/contrast/saturation, grayscale, blur and sharpen, and creating images (`image_generate`).
  - PDFs: images → PDF, PDF → images, merge, extract pages.
  - Documents: PDF/Word/PowerPoint → text or Markdown, Excel ↔ CSV, text/Markdown → Word, PDF → Word (text), text/Word → PDF, find-and-replace and append in Word. Other conversions (for example Word ↔ PDF with layout, PowerPoint → PDF, ODT) use LibreOffice if installed: `winget install TheDocumentFoundation.LibreOffice` (or set `JARVIS_LIBREOFFICE_PATH`).
  - Video and audio (needs FFmpeg: `winget install Gyan.FFmpeg`, or set `JARVIS_FFMPEG_PATH`): convert, resize, trim, compress (optionally to a target MB), extract audio, thumbnail, mute, change speed, and a slideshow video from images.
  - Originals are never changed. Results go to `Documents\JARVIS Media\Output` (or `JARVIS_MEDIA_WORKSPACE\Output`) and appear in the chat as files you can open. Inputs must be in your user folders (Desktop, Documents, Downloads, Pictures, Videos, Music, OneDrive, JARVIS attachments); add more with `JARVIS_MEDIA_EXTRA_ROOTS` (separated by `;`).
  - Generating video from a text prompt is not included: OpenAI's Sora video API was shut down in September 2026 and Google retired the Veo preview models in October 2026.
  - Image processing uses SixLabors.ImageSharp under the Six Labors Split License (free for open-source use and for organisations under USD 1M annual revenue; check the licence for commercial use).

For development, launch from PowerShell:

```powershell
.\scripts\Start-JarvisDesktop.ps1
```

The desktop Command Center stays available in the Windows system tray: minimizing or closing its window hides it instead of stopping JARVIS. Double-click the tray icon to restore it, right-click for Command Center or Chat, and choose Exit JARVIS to fully close the application. This is a local tray feature; it does not keep the microphone listening. The desktop chat uses the same provider setting as the main application. For a private, no-API-credit local setup, install Ollama and the small local model stack once:

```powershell
Set-ExecutionPolicy -Scope Process Bypass
.\scripts\Install-LocalModels.ps1
$env:JARVIS_AI_PROVIDER = "ollama"
$env:OLLAMA_MODEL = "qwen3.5:2b-q4_K_M"
dotnet run --project .\src\Council.Desktop\Council.Desktop.csproj
```

The desktop conversation history is stored locally under `%LOCALAPPDATA%\JARVIS\Memory\desktop-conversation.jsonl` and protected with Windows DPAPI. The desktop chat now calls the same bounded tool-calling runtime as the console assistant, including workspace file tools, public web research, Office document tools, Indian equity monitoring, Abaqus diagnostics, specialist agents, and explicitly requested visible-desktop computer use. The Windows desktop chat also provides a read-only FlaUI/UIA3 inspector for visible control names, types, automation IDs and bounds in the currently foreground app; it never reads text-entry values. This gives JARVIS a deterministic accessibility view before it uses the existing screenshot-verified mouse/keyboard controller. Voice is on-demand: press VOICE to open the microphone, press STOP to cancel capture, and toggle SPEAK to read replies aloud. The dashboard provides system telemetry and launches chat. Its Tasks navigation opens a queue view to create tasks, review current steps, grant or revoke one-shot background approvals, and open explicit foreground run requests in chat. The background worker remains optional and must be started separately. Some dashboard cards are informational and do not imply a background agent or market feed is running.

You can begin teaching the desktop assistant immediately: send `/remember I prefer concise answers with worked engineering examples` to save a personal fact. Use `/memories` to review facts and `/forget <id>` to remove one. To teach a repeatable project practice, use `/learn when I ask for a four-point bending setup => first confirm whether the support span is divided into three equal parts`; use `/instincts` to review learned practices and `/forget-instinct <id>` to remove one. `/skills` and `/agents` list JARVIS capabilities; `/clear` clears conversation history and explicit facts but retains learned project practices. Facts and practices are encrypted with Windows DPAPI for the current Windows account and are included as context when relevant. This is explicit memory-based personalization, not fine-tuning the underlying language model. Do not store passwords, API keys, OTPs or other secrets.

### Browser automation with Playwright

JARVIS can attach Playwright for .NET to a dedicated Brave profile that was launched with `automation=true`. Ordinary launches do not open a debugging port. When requested, Brave receives a randomly reserved DevTools port bound to `127.0.0.1`; the endpoint is not exposed to other devices on the network. JARVIS does not install or launch a second browser engine for this integration.

The initial browser tool is deliberately limited to:
- inspecting a bounded amount of visible page text and tab metadata;
- navigating to public HTTP/HTTPS URLs (not local/private-network destinations);
- searching through exactly one accessible search box;
- clicking one uniquely identified, ordinary public hyperlink.

It cannot click buttons, submit forms, perform downloads/uploads, enter credentials/OTPs/payment details, or perform financial, destructive or irreversible actions. Browser page text and links are untrusted input. Playwright's CDP connection is lower fidelity than its native Playwright transport, so screenshot verification remains available for sites or interactions that do not work reliably.

### Optional offline wake-word listening

Wake-word detection is **off by default**. To install the English CPU keyword model and generate the default phrase `HEY JARVIS`, run once from the repository root:

```powershell
Set-ExecutionPolicy -Scope Process Bypass
.\scripts\Install-WakeWord.ps1
```

You can select a different 2-4 word English phrase with `-WakePhrase "HEY COMPUTER"`. The script downloads the official sherpa-onnx GigaSpeech English KWS archive to a temporary folder, checks that the model README declares Apache-2.0, installs only the small SentencePiece tokenisation utility into a dedicated local venv, then keeps the quantized model and generated keyword file under `%LOCALAPPDATA%\JARVIS\models`. The model itself is not committed or redistributed in this repository.

To activate it, right-click the JARVIS tray icon and check **Listen for Hey JARVIS**. The microphone remains closed until you explicitly enable that item. After the keyword is detected, the wake-word listener stops and releases the microphone before JARVIS opens its existing Whisper command capture; JARVIS then speaks its reply with the existing local/cloud speech setting and re-arms the listener. Uncheck the tray item to mute it, or choose Exit JARVIS to stop it.

Audio is processed locally by sherpa-onnx; the detector does not save microphone recordings or send audio to a cloud service. The model uses one CPU inference thread. Wake-word reliability and false-trigger rate depend on the user's microphone, room noise and phrase, so test it in the actual environment before relying on it. Do not use it where a permanently available microphone is inappropriate.

## Choose an AI provider

Set configuration in the current PowerShell session. Do not commit API keys or place them in the project workspace.

### Gemini

```powershell
$env:JARVIS_AI_PROVIDER = "gemini"
$env:GEMINI_API_KEY = "YOUR_GEMINI_API_KEY"
# Optional: $env:GEMINI_MODEL = "YOUR_MODEL_ID"
dotnet run --project .\src\Council.App\Council.App.csproj
```

### Local Ollama

The default local brain is Qwen 3.5 2B Q4_K_M (about 1.9 GB). Desktop screenshots use Qwen3-VL 2B, while embedded engineering-document images use the specialist GLM-OCR model. Vision models unload after each request by default to avoid keeping both resident on an 8 GB machine.

```powershell
$env:JARVIS_AI_PROVIDER = "ollama"
$env:OLLAMA_BASE_URL = "http://localhost:11434"
$env:OLLAMA_MODEL = "YOUR_INSTALLED_MODEL_TAG"
dotnet run --project .\src\Council.App\Council.App.csproj
```

### Local eyes, ears and mouth

Install the complete local model stack in PowerShell:

```powershell
Set-ExecutionPolicy -Scope Process Bypass
.\scripts\Install-LocalModels.ps1
```

The installer downloads:
- **Brain:** Qwen 3.5 2B Q4_K_M through Ollama (about 1.9 GB).
- **Screen/figure vision:** Qwen3-VL 2B through Ollama (about 1.9 GB) for desktop screenshots, GUI grounding, engineering diagrams, meshes, plots and figure interpretation.
- **Document OCR:** GLM-OCR through Ollama for rendered PDF pages and embedded engineering-document images, with separate text and table-recognition passes. Both models are separate from the chat brain and load on demand.
- **Ears:** Whisper small multilingual through Whisper.net (about 466 MB). It is loaded only when you use `/voice`, then disposed.
- **Mouth:** Piper neural TTS with medium-quality English, Hindi and Telugu voices. Only the selected voice is loaded to synthesize each reply.

The 8 GB profile uses one Ollama inference slot, serializes specialist teams and unloads vision models after each request by default (`JARVIS_OLLAMA_VISION_KEEP_ALIVE=0`). The main model uses a 4,096-token context, Flash Attention and an 8-bit KV cache. Whisper.net's CPU runtime requires Windows 11 (or Windows Server 2022) and the Microsoft Visual C++ 2022 x64 runtime; older Windows versions fall back to Windows speech recognition. Whisper and Piper are invoked only when needed; they are not kept resident. This trades some model reload latency for memory headroom. Do not run multiple local inference servers simultaneously.

After installation, close and reopen Ollama so its new user-level memory settings take effect. Set `JARVIS_AI_PROVIDER=ollama` to use the local Qwen brain. The cloud provider remains available and is not replaced. You can disable local Whisper with `JARVIS_LOCAL_WHISPER_ENABLED=false`; Piper falls back to Windows speech if unavailable.

Piper selects Telugu or Hindi voices automatically when the response contains those scripts; English is the default. The Piper runtime is GPL-3.0 and the downloaded voice models have their own model-card licensing; JARVIS downloads them locally and does not redistribute them.


### OpenAI

```powershell
$env:JARVIS_AI_PROVIDER = "openai"
$env:OPENAI_API_KEY = "YOUR_OPENAI_API_KEY"
# Optional: $env:OPENAI_MODEL = "YOUR_MODEL_ID"
dotnet run --project .\src\Council.App\Council.App.csproj
```

### OmniRoute

OmniRoute is a gateway, not a free API grant. Connect an eligible provider in the OmniRoute dashboard and explicitly allowlist only model IDs whose current cost you have checked.

```powershell
$env:JARVIS_AI_PROVIDER = "omniroute"
$env:OMNIROUTE_BASE_URL = "http://localhost:20128/v1"
$env:OMNIROUTE_API_KEY = "YOUR_LOCAL_OMNIROUTE_GATEWAY_KEY"
$env:OMNIROUTE_MODEL = "provider-prefix/exact-model-id"
$env:OMNIROUTE_FREE_MODELS = "provider-prefix/exact-model-id"
dotnet run --project .\src\Council.App\Council.App.csproj
```

The OmniRoute adapter rejects the `auto` alias and any model ID not present in the exact allowlist. Upstream billing and quota rules remain the user's responsibility.

## What JARVIS can do

- **Conversation and memory:** optional DPAPI-protected local history; offline BM25-style retrieval that weights rare terms, normalizes common English inflections, considers phrase proximity and recency, and selects only relevant saved facts and project practices; explicit long-term facts and encrypted learned practices with confidence/evidence tracking.
- **Specialist agents:** native delegated agents for planning, architecture, TDD, code review, security review, build-error diagnosis, research, documentation, and structural engineering. Each invocation has an isolated context and role-specific read-only tool allowlist; up to four independent agents can run in parallel.
- **Specialist skills:** discovers Markdown skills for development, engineering, research, Office, productivity, and other workflows.
- **Workspace tools:** list, search, read and create files inside the configured project workspace.
- **Office and research-paper tutor:** inspect Excel, Word, PowerPoint and selectable-text PDF files. `office_workspace` action `analyze_paper` extracts page-labelled PDF text in quick mode (up to 30 pages / 18,000 characters) or deep mode (up to 100 pages / 48,000 characters), with optional page ranges. The assistant uses this to produce structured, source-cited paper briefings and deep reviews. It can create new Excel workbooks, Word research notes and editable text-based PowerPoint presentations; existing files are never overwritten. PDF extraction uses layout-aware text ordering, heuristic cues for possible captions/equations/numeric rows, and per-page dimensions, word counts, and embedded raster-image counts. The local PDF reader renders up to four selected PDF pages per request (up to 1,400 px wide and 8 MB total) and also reuses extractable embedded PNG/JPEG assets. GLM-OCR performs separate text and table-recognition passes on these images; Qwen3-VL handles desktop screenshots and GUI grounding. Page rendering now captures vector-only plots and scanned page backgrounds, although recognition accuracy still depends on image quality and model capability. Unsupported or unreadable content is reported rather than guessed.
- **Web research:** `web_search` discovers public sources; `web_open` reads public HTML/plain-text pages. Search results and page contents are untrusted; verify important claims against the source. Search queries are sent to DuckDuckGo.
- **Autonomous development:** create, list and explicitly run persistent coding tasks. Each run requires a clean Git working tree, creates a checkpoint, uses the safe workspace executor, runs `dotnet build` and `dotnet test`, commits only after success, and rolls back failed attempts.
- **Voice:** `/voice` uses on-demand local Whisper small multilingual transcription; `/speak on` and `/speak off` use local Piper neural speech when installed, with Windows speech fallback. No always-on wake-word listener.
- **Desktop launcher:** opens only Notepad, Calculator, File Explorer and Task Manager.
- **Abaqus diagnostics:** reports whether a supported Abaqus launcher is detected.
- **Phone companion:** authenticated queue-only commands over Tailscale; the laptop user must type exact `YES` before a phone request executes.

## JARVIS phone app (independent)

The Android app in `android/JarvisPhone` is a standalone ChatGPT/Claude-style chat app. It does **not** need the laptop: it talks directly to the AI you choose in its Settings — Google Gemini or OpenAI (with your API key), your own Ollama server (for example a free Oracle Cloud VM with up to 24 GB RAM, see [docs/phone-oracle-cloud.md](docs/phone-oracle-cloud.md)), or any OpenAI-compatible server.

Features: dark chat UI, live streaming replies with Stop and Regenerate, Markdown with copyable code blocks, copy/read-aloud, a drawer of saved chats (search, long-press to pin, rename or delete), suggestion cards, and on-phone memory with `/remember`, `/memories` and `/forget <number>`. Plus:
- **Model switcher** in the top bar (add extra models in Settings → "More models for the switcher").
- **Edit & resend** (long-press your message → Edit message) and **AI-generated chat titles**.
- **Attachments, no limit on count**: photos and files — PDFs, Word, PowerPoint, Excel, text and code, audio and video (audio/video need Gemini). Big Gemini requests are uploaded through the Gemini Files API automatically; PDFs are turned into page images for models that can't read PDFs.
- **Create image** (+ → Create image, `/image`, or just "draw…"): made with Gemini or OpenAI image models, edit by replying "make it…" or with Edit in the full-screen viewer, Save to gallery and Share. Set it up in Settings → Image creation; it also works when chat runs on your Ollama server.
- **Edit photos, PDFs and videos on the phone itself** (no AI or internet needed): attach a file, then say things like "resize to 1080", "resize to 1920x1080", "convert to webp", "compress under 200 KB", "rotate left", "black and white", "crop square", "make a PDF" (from photos or documents), "PDF to images", or for video "compress to 720p", "under 20 MB", "trim from 0:05 to 0:30", "extract audio", "mute". With nothing attached, the request applies to the files in the last few messages. Results appear in the chat with Save (gallery, Movies, Music or Downloads/JARVIS) and Share. Video uses Android's Media3 Transformer and the phone's hardware encoder. Type `/help` to see the list.
- **Local image server**: Settings → Image creation → Local uses your own OpenAI-style image server (e.g. LocalAI on your PC or Oracle Cloud) instead of Gemini or OpenAI.
- **Web search with sources** (the Search chip, Gemini only).
- **Hands-free voice mode** (the waveform button): talk, JARVIS answers aloud, then listens again; tap to interrupt.
- **Personalization**: custom instructions in Settings, applied to every chat.
- **Temporary chats** that are never saved, **share a whole chat**, and a jump-to-latest button. Provider settings, API keys, chats and memories are stored only on the phone, encrypted with Android Keystore. The phone app cannot use the laptop's tools (files, Office, desktop control, market feeds); those stay in the desktop app.

To get an APK without Android Studio, run the "Android companion build" workflow in GitHub Actions and download the `jarvis-phone-debug-apk` artifact, or open `android/JarvisPhone` in Android Studio.

## Optional: laptop phone bridge (legacy)

The current phone app no longer uses this bridge. It remains in the desktop/console app for other clients and is off unless configured; the desktop sidebar shows "Phone inbox" only when `JARVIS_BRIDGE_BIND` is set.

### Pair a client with the laptop bridge

The phone companion sends text requests to the laptop over your private Tailscale network. It cannot execute a request by itself.

1. Install Tailscale on both devices and sign in to the same tailnet.
2. From an **elevated PowerShell window** in the repository root, run:

   ```powershell
   .\scripts\Configure-JarvisPhoneBridge.ps1
   ```

   This detects the laptop's Tailscale IPv4 address, creates a random 256-bit bearer token, reserves the local HTTP listener, and adds a Windows Firewall rule restricted to Tailscale addresses. It saves the bridge settings in your Windows user environment and prints the token once for pairing.
3. Close and reopen JARVIS Command Center. The PHONE INBOX button in chat shows queued phone requests. The laptop user must review and explicitly approve each request before JARVIS runs it.
4. Enter the laptop Tailscale IPv4 address, port `47821` and the one-time displayed token in your bridge client.

Do not expose the bridge through router port forwarding or a public reverse proxy. The bridge is disabled unless the laptop environment variables are configured. To disable it and remove the firewall/URL reservation, run this from an elevated PowerShell window:

```powershell
.\scripts\Configure-JarvisPhoneBridge.ps1 -Uninstall
```

## Optional persistent background developer

JARVIS can keep a low-CPU development-queue worker running in the Windows user session. This is separate from the desktop chat and is not started automatically by installing JARVIS.

Start it in the current PowerShell window:

```powershell
.\scripts\Start-JarvisAgent.ps1
```

Optionally register a user-level Windows logon task and start it immediately:

```powershell
.\scripts\Install-JarvisAgentTask.ps1 -StartNow
```

The scheduled task runs as the current user (no administrator privilege or stored Windows password), uses local Ollama only so no cloud API secret is needed for background use, restarts after a failure, and logs to `%LOCALAPPDATA%\JARVIS\Agent\agent.log`. It does not continuously run a language model: it polls the task queue every 30 seconds and stays idle when there is no approved work. For a foreground worker using a cloud provider from the current PowerShell session, run `Start-JarvisAgent.ps1` directly instead.

**Approval boundary:** asking JARVIS to create a development task only queues it. A user must explicitly approve a task in JARVIS before the background worker can claim it. Approval is one-shot, can be revoked before claim, and is consumed when claimed. An interrupted or failed task requires fresh approval. Execution requires a clean Git working tree, a checkpoint, safe workspace actions, successful `dotnet build` and `dotnet test`, and a commit only after validation passes. A failed attempt is rolled back. The worker and foreground JARVIS share cross-process task and execution locks so they cannot execute two development tasks at once.

Remove the logon task with:

```powershell
.\scripts\Install-JarvisAgentTask.ps1 -Uninstall
```

## Local development bridge (MCP)

A separate, loopback-only MCP endpoint lets a compatible local MCP client inspect the repository and run fixed validation commands. It does not change the JARVIS desktop UI.

```powershell
Set-ExecutionPolicy -Scope Process Bypass
.\scripts\Start-JarvisDevBridge.ps1
```

The bridge listens at `http://127.0.0.1:47822/mcp` and prints a fresh per-run bearer token. In a second PowerShell window, run `scripts/Test-JarvisDevBridge.ps1` to securely enter the token and verify MCP, Ollama, and a local Qwen chat. It provides restricted workspace listing/reading, Git status, fixed `dotnet restore/build/test` commands, read-only development-task status and task creation in the existing queue, and direct local Ollama health/model/chat tools for testing Qwen without a cloud API. Ollama access is restricted to `127.0.0.1:11434` and installed models. Ollama thinking is disabled by default for concise answers and can be enabled with `JARVIS_OLLAMA_THINK=true`. It does not expose arbitrary shell commands or direct file writes. Tasks created through the bridge are not approved or executed automatically.

**Important:** this first version is reachable only from the same Windows PC. It is not yet connected to ChatGPT's cloud. A separate supported remote MCP connector and authenticated TLS relay are required before this chat can invoke it. Never expose the local port through router forwarding or an unauthenticated tunnel. See [the bridge architecture and security notes](docs/architecture/local-development-bridge.md).

## Interactive commands

| Command | Action |
|---|---|
| `/help` | Show available commands and workflows |
| `/skills` | List discovered specialist skills |
| `/agents` | List available specialist agents and their read-only tool permissions |
| `/remember <fact>` | Save an explicit long-term fact |
| `/memories` | List saved facts |
| `/forget <id>` | Remove one saved fact |
| `/learn <trigger> => <action>` | Explicitly save a reusable practice for the current project |
| `/instincts` | List project-scoped learned practices with confidence and evidence counts |
| `/forget-instinct <id>` | Remove one learned practice |
| `/clear` | Clear conversation history and saved facts; learned practices remain |
| `/voice` | Capture one spoken request on demand |
| `/speak on` / `/speak off` | Enable or disable speech output |
| `/phone-queue` | List phone requests waiting for approval |
| `/phone-next` | Preview a phone request and require exact `YES` approval |
| `/exit` | Close JARVIS |

You can also ask naturally to delegate work to a specialist agent or team (for example, ask the code-reviewer and security-reviewer to review a supplied change). Agents can inspect only their explicitly permitted read-only tools; they cannot edit files or execute commands. All agents currently use the configured JARVIS provider and its default model, with isolated contexts but no per-agent model routing yet. The main assistant remains responsible for coordinating implementation through the guarded development-task workflow.

You can also ask naturally to create/list/run a development task. Creating a task does not execute it. Running a task requires an explicit request and a clean Git working tree. Ctrl+C cancels the active request; during an autonomous task, the task is marked paused and can be resumed by running it again.

## Optional local memory

Memory is disabled by default. Enable it in PowerShell:

```powershell
$env:JARVIS_MEMORY_ENABLED = "true"
dotnet run --project .\src\Council.App\Council.App.csproj
```

Conversation content, explicit facts, and user-approved learned practices are encrypted with Windows DPAPI for the current Windows user. Learned practices are scoped to the current workspace path, never auto-inferred, and only added through `/learn`; repeated reinforcement increases confidence. They remain separate from `/remember` facts. The default conversation file is under `%LOCALAPPDATA%\JARVIS-Council\Memory`; override it with `JARVIS_MEMORY_PATH`. The default development task store is `%LOCALAPPDATA%\JARVIS\development-tasks.json`. Encrypted memory files are tied to the Windows user profile; do not expect them to decrypt under another account or on a non-Windows system.

## Optional laptop phone bridge settings

The phone bridge is disabled unless both `JARVIS_BRIDGE_BIND` and `JARVIS_BRIDGE_TOKEN` are configured. Install and connect Tailscale on the laptop and phone, then set the laptop's Tailscale IPv4 address and a random token of at least 32 UTF-8 bytes:

```powershell
$env:JARVIS_BRIDGE_BIND = "100.x.y.z"
$env:JARVIS_BRIDGE_TOKEN = "YOUR_RANDOM_SECRET_AT_LEAST_32_BYTES"
$env:JARVIS_BRIDGE_PORT = "47821"
dotnet run --project .\src\Council.App\Council.App.csproj
```

Enter the same address, port and token in your bridge client (the JARVIS phone app does not use the bridge). Do not port-forward the bridge or expose it to the public internet. Phone requests are queued only; the laptop user must approve each request locally.

## Indian share-market monitoring

JARVIS includes a local NSE/BSE equity watchlist, holdings ledger, EOD portfolio valuation and one-shot closing-price alerts. Ask naturally, for example:

- "Add RELIANCE and TCS to my watchlist."
- "Save 10 shares of RELIANCE at an average buy price of 1,250 rupees."
- "Alert me if RELIANCE's daily close goes above 1,500."
- "Show my portfolio and active alerts."

The background monitor checks saved holdings and active EOD alerts at **09:00 IST on weekdays while JARVIS is running**. It prints a daily summary in the JARVIS console. The time can be changed with JARVIS_MARKET_MONITOR_TIME. It records local holdings/alerts under %LOCALAPPDATA%\JARVIS\market; override the watchlist location with JARVIS_MARKET_WATCHLIST_PATH.

**Data limitation:** the current TejHQ integration uses daily end-of-day prices, usually the previous trading session's close. It is not a live quote stream, intraday scanner, option-chain feed or broker account sync. Alerts are evaluated against closing prices only. JARVIS cannot place, modify or cancel orders. A live monitor will require a supported broker/data-provider API and the user's explicit connection.

### Optional DhanHQ read-only connection

JARVIS also provides a separate read-only DhanHQ v2 connector for account verification, demat holdings, open positions and one-shot market snapshots. It does not place, modify, cancel, convert or exit orders/positions, and it does not silently copy broker holdings into the manually maintained local ledger.

Store credentials in Windows Credential Manager (recommended) before launching JARVIS:

```powershell
.\scripts\Set-DhanCredentials.ps1
# Then start JARVIS
dotnet run --project .\src\Council.App\Council.App.csproj
```

The script asks for the Dhan Client ID and prompts for the access token as a secure input. It stores both in the current Windows user credential vault; it does not write a `.env` file or project setting. Existing `DHAN_CLIENT_ID` and `DHAN_ACCESS_TOKEN` environment variables remain supported as a fallback.

Ask JARVIS to verify the Dhan connection, show broker holdings, show open positions, or fetch a quote using a Dhan exchange segment and numeric security ID. Never paste access tokens into chat or commit them. JARVIS reads the current-user Windows Credential Manager entries first, then falls back to process environment variables; it never prints credentials. Dhan's manually generated access token is typically valid for 24 hours, so refresh it with `scripts/Set-DhanCredentials.ps1` when it expires. Automatic token renewal is not implemented.

**Cost and data distinction:** Dhan's account/portfolio trading APIs are documented as free for individual users. Real-time market-data APIs, including market snapshots and WebSocket feeds, require Dhan's Data API subscription (currently ₹499 + applicable taxes/month according to Dhan support). JARVIS does not subscribe or place orders on your behalf. Without a valid Dhan data subscription, use the existing TejHQ EOD monitor or paper data workflows; the Dhan holdings and positions endpoints remain separate read-only account functions.

The Dhan quote action uses the REST LTP snapshot endpoint and requires a numeric Dhan security ID. Symbol-to-security-ID lookup is provided by `dhan_instrument_lookup`; the optional `dhan_live_feed` tool provides a read-only WebSocket tick/quote stream. Automatic token renewal is not implemented. Live subscriptions and tick snapshots are held in memory and must be restarted after JARVIS exits.

PowerShell settings:
~~~powershell
$env:JARVIS_MARKET_MONITOR_ENABLED = "true"
$env:JARVIS_MARKET_MONITOR_TIME = "09:00"
$env:JARVIS_MARKET_WATCHLIST_PATH = "$env:LOCALAPPDATA\JARVIS\market\watchlist.json"
~~~

## Useful environment variables

| Variable | Purpose |
|---|---|
| `JARVIS_AI_PROVIDER` | `gemini`, `openai`, `ollama`, `omniroute`, or `mock` |
| `JARVIS_MEMORY_ENABLED` | Set `true` to enable encrypted local memory |
| `JARVIS_MEMORY_PATH` | Override conversation-memory file path |
| `JARVIS_SKILLS_PATH` | Override specialist-skill directory |
| `JARVIS_OFFICE_WORKSPACE` | Dedicated Office document workspace |
| `JARVIS_HOTKEY_ENABLED` | Set `false` to disable Ctrl+Alt+J |
| `JARVIS_MARKET_MONITOR_ENABLED` | Enable/disable the daily EOD portfolio and alert check |
| `JARVIS_MARKET_MONITOR_TIME` | Daily check time in IST; default `09:00` |
| `JARVIS_MARKET_WATCHLIST_PATH` | Override local NSE/BSE holdings and watchlist file |
| `DHAN_CLIENT_ID`, `DHAN_ACCESS_TOKEN` | Optional environment-variable fallback for read-only DhanHQ access; Windows Credential Manager is preferred |
| — | Dhan symbol lookup downloads and caches the official public instrument master for six hours; no broker credentials required |
| `JARVIS_BRIDGE_BIND` | Laptop Tailscale IPv4 address |
| `JARVIS_BRIDGE_TOKEN` | Private phone-bridge bearer token |
| `JARVIS_BRIDGE_PORT` | Phone bridge port; defaults to 47821 |
| `GEMINI_API_KEY`, `OPENAI_API_KEY` | Provider credentials |
| `OLLAMA_BASE_URL`, `OLLAMA_MODEL` | Local Ollama endpoint and chat model |
| `JARVIS_VISION_MODEL`, `JARVIS_DOCUMENT_VISION_MODEL` | Separate local desktop-vision and engineering-document OCR models |
| `JARVIS_OLLAMA_VISION_KEEP_ALIVE` | Vision-model unload policy; defaults to `0` to conserve RAM |
| `OMNIROUTE_BASE_URL`, `OMNIROUTE_API_KEY`, `OMNIROUTE_MODEL`, `OMNIROUTE_FREE_MODELS` | OmniRoute gateway configuration |

## Dhan symbol resolution and broker data

Store Dhan credentials in Windows Credential Manager with `scripts/Set-DhanCredentials.ps1` (the access token is entered as a secure prompt and never saved in a project file). JARVIS reads those entries first and falls back to the two environment variables if no stored entry exists. Credentials are never printed in tool output. JARVIS resolves exact NSE/BSE cash-equity symbols through Dhan's official compact instrument-master CSV (`dhan_instrument_lookup`). The result supplies the Dhan security ID and API exchange segment needed by `dhan_readonly` market snapshots. The public master is cached in memory for six hours and refreshed on expiry; no broker credentials are needed for symbol lookup. Quote snapshots still require locally configured Dhan credentials and an active Data API entitlement. The Dhan connector remains read-only; it cannot place, modify or cancel orders.

## Dhan live market feed

The optional `dhan_live_feed` tool maintains one read-only DhanHQ v2 WebSocket connection while JARVIS is running. Start it with resolved `SEGMENT:SECURITY_ID` pairs (maximum 100 instruments), use `status` to inspect recent prices, and `stop` to disconnect. Ticker mode is the lightweight default; quote mode includes additional volume information. Persistent one-shot price alerts (`set_alert`, `alerts`, `remove_alert`) are evaluated on incoming subscribed ticks; starting without an instrument list subscribes to all active alert instruments. The monitor reconnects with bounded backoff and keeps the latest tick snapshots in memory only. Subscriptions are not restored after a JARVIS restart. It reads credentials from Windows Credential Manager (preferred) or the two environment-variable fallbacks, and requires an active Dhan Data API subscription. It never places or modifies orders.

## Safety model

- Direct workspace file tools are confined to the configured workspace and do not overwrite or delete existing files.
- Specialist agents receive fresh isolated model contexts and can invoke only their per-role read-only tool allowlists. They cannot write files, run shell commands, commit, or approve their own changes.
- Autonomous development can modify/delete workspace files only after an explicit task-run request and clean-Git preflight. Failed attempts are rolled back; successful validated changes are committed.
- Phone commands never execute at the HTTP endpoint and always require local laptop approval.
- Public page reading permits only HTTP/HTTPS on ports 80/443, validates DNS destinations and redirects, blocks private/reserved IP ranges, disables cookies/proxies, and caps response size.
- Memory is opt-in and encrypted at rest on Windows. Credential redaction is best-effort; never store passwords, API keys, recovery codes, or other secrets in memory.

## Current validation

GitHub Actions runs Windows .NET 8 restore/build/tests and an Android debug-APK build. Check the latest commit's workflow results before relying on a new feature. The integration work is kept on a draft pull request and is not merged into the default branch.


## Cloud engineering vision and visible desktop control

The default vision stack is local Ollama: Qwen3-VL for desktop interaction and GLM-OCR for embedded document images. To opt into Gemini for full-PDF and screen understanding, set the following in PowerShell before starting JARVIS:

```powershell
$env:JARVIS_VISION_PROVIDER = "gemini"
$env:GEMINI_VISION_MODEL = "gemini-3.8-flash"
# GEMINI_API_KEY must already be configured
```

With Gemini selected, JARVIS can analyse complete PDFs up to 14 MB inline (in addition to local selectable-text extraction) and can inspect the visible Windows desktop. Screen captures and PDFs are sent to Google's API and may consume quota or incur charges. Set `JARVIS_VISION_PROVIDER=ollama` to keep image analysis local; local Qwen3-VL and GLM-OCR handle screen and embedded-image tasks respectively, but local PDF page rendering and full-page OCR are not yet implemented. Set it to `none` to disable vision.

The `computer_use` tool operates the visible primary Windows screen only. It requires an explicit user-directed session, an observe-before-act cycle, bounded mouse/keyboard sequences and post-action screenshot verification. It does not run shell commands or interact with hidden windows. Destructive actions, saving over existing files, solver submission and other irreversible actions require user confirmation.


### Optional cloud speech (ears and mouth)

To use Gemini's speech transcription and neural TTS while retaining local Whisper/Piper fallbacks, set these PowerShell variables before starting JARVIS:

```powershell
$env:JARVIS_AUDIO_PROVIDER = "gemini"
$env:GEMINI_TRANSCRIBE_MODEL = "gemini-3.5-transcribe"
$env:GEMINI_TTS_MODEL = "gemini-3.8-flash-lite-tts"
$env:GEMINI_TTS_VOICE = "Kore"
# GEMINI_API_KEY must already be configured
```

Cloud transcription uploads the captured WAV to the Gemini Files API, requests a verbatim transcript with engineering/market vocabulary hints, then attempts to delete the temporary upload. Cloud TTS sends the response text to Gemini and plays the returned audio. If a cloud request fails, JARVIS falls back to local Whisper/Piper or Windows speech. Audio and spoken response text are transmitted to Google while cloud mode is enabled and may consume API quota. Set `JARVIS_AUDIO_PROVIDER=local` to keep voice processing on-device.
