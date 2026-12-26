# MiniiChat Lab — dictaphone + local speech recognition

> Fork of [Minis233/miniichat](https://github.com/Minis233/miniichat), extended into a **dictaphone for scientists**:
> record what you're doing at the bench, have it transcribed **on-device** with [whisper.cpp](https://github.com/ggml-org/whisper.cpp),
> add photos of the setup / samples / instrument screens, and send everything to any OpenAI-compatible LLM
> that turns it into structured lab-notebook entries or project reports.

### What this fork adds

- **Dictaphone** — mic button next to the input. 16 kHz WAV recording with pause/resume, live level meter,
  discard / done. Runs as a foreground service, so recording continues with the screen off.
- **Local speech-to-text (whisper.cpp, JNI)** — no audio leaves the phone. Long recordings are processed in
  5-minute chunks cut at silent points, with live progress and partial text. Cancel any time.
- **Selectable Whisper model** — Settings → *Speech recognition*: download tiny / base / small / medium /
  large-v3-turbo (full or quantized, multilingual or English-only) from Hugging Face, or **import any ggml `.bin`**
  (e.g. a German fine-tune). Delete models to free space.
- **Recognition options** — spoken language (auto, Deutsch, English, …), **glossary / vocabulary hint** for
  technical terms (passed to whisper as initial prompt), CPU threads, translate-to-English, auto-transcribe.
- **Transcribe existing audio files** (m4a, mp3, ogg, opus, flac, wav, …) — decoded and resampled on-device.
- **Camera capture** — take a photo straight from the `+` menu and attach it.
- **Voice + image to AI** — the transcript lands in the message box for editing; recordings are attached as playable
  chips. Optionally also send the raw WAV as `input_audio` to audio-capable models.
- **Science presets** — *Lab notebook* 🔬 (Objective / Materials / Procedure / Observations / Results / Next steps,
  flags uncertain ASR terms with `[?]`, never invents numbers) and *Project report* 📋 assistants.
- **English / German app language** (Settings → Appearance & language), applied at once: screens, messages, notifications,
  built-in assistants and templates, generated notes and all prompts to the AI. New texts in code: `tr("english", "deutsch")`
  (`util/Lang.kt`); a test checks that every string resource has a German version. Installs side-by-side with upstream (`com.miniichat.lab`).

- **Obsidian-style wiki** — save any AI reply as a Markdown note (photos embedded), virtual folders,
  `[[wikilinks]]` with backlinks / unlinked mentions, tags, callouts, tables, task lists. Local auto-linking
  plus an **AI links** button where the LLM proposes links from a compact index (you review before applying).
  See [docs/WIKI.md](docs/WIKI.md) and the supported syntax in [docs/MARKDOWN.md](docs/MARKDOWN.md).
- **Export** — sortable/filterable checkbox list → ZIP (Obsidian vault layout), Markdown share, or API targets
  (generic webhook today; pluggable [Export API](docs/EXPORT_API.md) for further tools).

### New in 1.35.0

- **More data to answer from** — tasks, appointments, to-dos and project descriptions, plain text files (.txt, .md, .csv, .json,
  .html …) and the files of notes and downloaded mails are in the vector database as well. Mails are only read once downloaded.
- **Text files for the AI** — the content of an attached text file goes to the model, not only its name.

### New in 1.34.0

- **Read in all data** — Settings → AI → *Answers from your own data* reads all notes, saved mails, chats and their documents
  into the vector database, also those from before 1.33.0, with progress. Documents that gave no text before are tried again.
  Transcripts of recordings are searched as well, and a single unreadable chat no longer stops the indexing.

### New in 1.33.0

- **Reader for Word, Excel, PowerPoint and PDF** — tap a document attached to a chat or a downloaded mail, or open one
  from another app ("Open with" / "Share"). Works offline. PDF with its original pages, zoom and passwords; Office files as
  text, tables and pictures (not their exact layout). The AI gets the text of attached documents.
- **Answers from your own data (RAG)** — notes, mails, documents and chats are split into passages and stored in a vector
  database on the phone (`search/`: SQLite, full-text index + EmbeddingGemma vectors via llama.cpp). Each message is searched
  by meaning and by words; passages that fit go to the chat's model and are listed below the reply as sources. In a project
  only that project is searched. Settings → AI: switch, model download (334 MB, once), rebuild.

### New in 1.9.0

- **Document templates** — pick the target document per chat (chip in the top bar or step 1 of a new chat):
  *Project status* 📊, *Meeting preparation* 🗓️, *Meeting minutes* 📝, *Experiment summary* 🧪, or a free answer.
  Edit, add or reset templates in Settings → Documents → Templates. The model has to fill the template's sections.
- **Temperature only when wanted** — off by default (Settings → AI models). Reasoning models that reject it
  (o1/o3/o4, gpt-5, …) never get it; if a provider rejects it anyway, the request is retried without and the model is remembered.
- **Cancel no longer resends** — *Stop* only stops; *Discard* only deletes the answer. *Send again* / *Edit prompt*
  appear under an unanswered prompt, *Revise…* regenerates with your feedback.
- **Chaotic dictation** — transcripts are cleaned locally (fillers, whisper artefacts, repetition loops,
  vocabulary corrections). Long or messy recordings are first sorted into organised notes (by the chat model or an
  on-device model) before the document is written; the prompt adapts to what was detected.
  Settings → Dictation → *Organise before writing* (Off / Auto / Always).
- **Vocabulary** — list of your common terms (Settings → Documents → Vocabulary). Record or type how each term is
  heard in several languages; the list feeds whisper's prompt, corrects transcripts and can be inserted from the `+` menu.
- **On-device models** — `:llm-local` module with llama.cpp (`b13438`, arm64 only). Download a small GGUF model
  (Qwen 2.5 0.5–3B, Gemma 3 1B/4B, Llama 3.2 3B, Qwen3 4B) or import one, then choose *On-device* in the model picker.
  Download URLs point to Hugging Face and were not verified from the build environment.

**Speech recognition accuracy (1.9.2):** *Voice detection* (Silero VAD, 0.9 MB, downloaded once from
`ggml-org/whisper-vad`) sends only speech to Whisper, so pauses and noise don't become invented text.
*Accurate mode* uses beam search (5 beams), about 1.5–2× slower. With language "auto" the language detected in the
first part of a recording is kept for the rest. All in Settings → Speech recognition.

**Projects (1.12.0):** projects sit in the side menu like folders of chats, and a project opens like a new chat. Per project: appointments, tasks and to-do lists, created by talking
in a project chat (dictation is sent automatically once transcribed). Each reply shows a small box of what was saved, with
*Undo*. *Today* (side menu, and a small box in every new chat) lists what is due across all projects. Reminder notifications before appointments and on due dates,
plus a daily overview, with *Done* and *Snooze* buttons. One generated Markdown page per project in the wiki (Obsidian Tasks syntax),
and the project's notes are passed to the model as context. Items are stored one file each (git-friendly). See [docs/PROJECTS.md](docs/PROJECTS.md).

**1.13.0:** emails can be imported into a project (share a mail or `.eml` to the app, or *Project → + → Import email*):
the mail is saved as a project note and its tasks, appointments and deadlines are added, and the project summary is updated.
The Outline export converts callouts, block ids and task syntax into Outline's format. New setting *Speech recognition →
Delete recording after the reply* (the transcript stays). Back in a chat no longer closes the app right away (press twice),
and the template/model selectors at the top of the chat are larger.

**1.14.0:** calmer chat screen: the top bar only has the menu, the title and *new chat*. Template, model, wiki,
attachments and all project actions are in the **+** menu next to the input (a bottom sheet, like in the Claude app).
Project folders in the side menu open and close, and the project start screen is tidier (summary on top, no duplicate
"next" card, smaller rows).

**1.15.0 – Connections (MCP):** Outline, Kaneo and other MCP servers in *Settings → Connections*. Projects sync with
**Kaneo** both ways (tasks out, ticked-off and new Kaneo tasks back) and project pages + notes go to **Outline**. Sync is
manual by default (*Sync now*, also in the + menu), because company servers are often only reachable on the company
Wi-Fi; nothing is lost while offline. Other MCP servers offer their tools to the chat model, with a confirmation before
anything is changed. See [docs/CONNECTIONS.md](docs/CONNECTIONS.md).

**1.16.0** — Mail from Exchange (EWS) and IMAP: fetch sender and subject only, assign mails to projects, download content and attachments into the project. AI task plans from all project sources (tasks, mails, notes, chats, Kaneo, Outline) with subtasks, dependencies, critical path, optional times and matching against existing tasks; every task is reviewed by hand before it is added to the project or pushed to Kaneo. See [docs/MAIL_AND_PLANS.md](docs/MAIL_AND_PLANS.md).

**1.17.0** — Exchange login with NTLMv2 (also inside Negotiate) for servers without Basic login. Settings regrouped into seven categories with a search box; larger touch targets, whole-row switches and screen-reader labels.

**In-app update (1.10.0):** every push to `dictaphone-whisper` publishes the GitHub release `v<versionName>`
with the signed release APKs (CI step *Publish app release for in-app update*). The app checks this repository's
releases at most once a day (Settings → About, can be switched off), downloads the APK for the phone's CPU and opens
the Android installer. Releases are public, so no token is needed; Actions artifacts can't be used because they
need a GitHub login. Bump `versionCode` for a new update to be offered.

### Typical workflow

1. Settings → Providers: add your LLM (a vision-capable model if you send photos).
2. Settings → Speech recognition: download **Small (quantized)** or **Large v3 Turbo (quantized)**, set language,
   add your field's jargon to the glossary.
3. Settings → Assistants: select **Lab notebook**.
4. In the chat: tap 🎤, describe the experiment, tap **Done** → transcript appears. `+` → *Take photo* of the setup.
   Send. Edit/regenerate as needed; everything stays in local chat history.

**Fast mode for short recordings** (default on): clips up to ~18 s are encoded with a window fitted to their length instead of the full 30 s. For a 6-s German dictation the encoder was 3.8× faster with identical text.

**Engine builds** (picked automatically at start, see Settings → Speech recognition → Engine):
baseline (any CPU) · ARMv8.2 dot-product/FP16 (most phones since 2019, much faster) ·
**NPU (Qualcomm Hexagon v73 and newer, Snapdragon 8 Gen 2 onwards):** q8_0 models run on the NPU, on a Galaxy S23
about 6× as fast as on the CPU (turbo: 19.6× instead of 3.3× real time, same text). It works in a process of its own
(`whisper/NpuWhisper.kt`); after a crash or hang the recording continues on the CPU. Engines: `npu/build.sh`.

**Other phones:** Settings → *Speech recognition* → *Android's own speech recognition* (`whisper/SystemSpeech.kt`, ML Kit GenAI)
uses Gemini Nano on the AI chip where Google offers it (Pixel 10/11, phones with Dimensity 9400 or Snapdragon 8 Elite class chips,
Exynos 2600). Optional, because Google's library sends usage statistics; it only works while the app is open, otherwise Whisper
takes over. The *NPU test* at the end of that page measures every engine a phone has and makes a report to share.

**GPU: currently disabled.** An OpenCL build (Qualcomm Adreno kernels) exists in `:whisper-gpu`.
On a Galaxy S23 it first crashed while loading the model, because ggml-opencl's backend context
didn't exist yet (fixed by initialising the backend first). After that fix the encoder hung the
GPU until the phone was rebooted. The module and code stay in place behind
`WhisperLib.GPU_FEATURE_ENABLED`. Speech recognition runs on the CPU.

| Model | Size | Notes |
| --- | --- | --- |
| **large-v3-turbo-german-q8_0** | 834 MB | recommended for German (primeline fine-tune), built by `.github/workflows/german-model.yml` |
| large-v3-turbo-q8_0 | 834 MB | recommended for other languages |
| medium-german-q8_0 | 785 MB | German Medium fine-tune ([bofenghuang/whisper-medium-cv11-german](https://huggingface.co/bofenghuang/whisper-medium-cv11-german), Apache-2.0), less accurate than turbo (spells out numbers, misheard words). Built by `.github/workflows/german-medium-model.yml` |
| small-q8_0 / base-q8_0 / tiny-q8_0 | 252 / 78 / 42 MB | for phones with little memory, rougher |
| *-q5_0, *-q5_1 | | smaller files, but slow on phones |

Prefer **q8_0** over q5_0: ggml has fast ARM code (dot product, i8mm, Arm KleidiAI in `:whisper-opt`) for
q8_0 and q4_0 only. Turbo on a 4-core Arm server, 43 s of speech: q5_0 55 s, q8_0 22 s, q8_0 with KleidiAI 17 s.

Native code: `app/src/main/cpp/` (CMake fetches whisper.cpp `v1.9.5` at build time — the build needs internet and git).
Kotlin: `audio/` (recorder, service, decoder, WAV I/O), `whisper/` (JNI, models, downloader, chunked transcriber),
`ui/AudioUi.kt`, `ui/SpeechSettingsScreen.kt`.

---

## Upstream README


A small, open-source Android chat client for any OpenAI-compatible LLM API. Native Kotlin + Jetpack Compose, no backend, bring your own keys.

## Features

- **Multi-provider** — point at any OpenAI-compatible endpoint (OpenAI, OpenRouter, DeepSeek, Groq, Mistral, Together, Gemini OpenAI shim, SiliconFlow, Ollama, LM Studio, custom). 11 built-in presets.
- **Auto-fetch models** — `GET /models` pulls the model list per provider; manual add and remove also supported. Lists collapse after 5 entries.
- **Bottom-sheet model picker** — tap the chip in the top bar, search across all providers.
- **Custom assistants** — name, emoji avatar, system prompt, optional temperature override. 4 built-in presets (Default / Coder / Translator / Writer).
- **Prompt variables** — `{model} {provider} {assistant} {date} {time} {datetime} {weekday} {locale}` rendered into the system prompt.
- **Per-provider customization** — custom HTTP headers and extra body params (data layer; visual editor coming).
- **Media attachments** — pick image or file from `+` menu. Images are sent as base64 data URLs (works with vision-capable models).
- **Streaming** — Server-Sent-Events with a stop button.
- **Markdown** — headings, fenced code blocks, lists, quotes, bold / italic / inline code / strikethrough.
- **Material You + theme mode** — dynamic color on Android 12+, plus follow-system / light / dark.
- **Bilingual** — English and 简体中文 (Settings → Language).
- **Pure local storage** — DataStore preferences, no analytics, no backend.

## Download

- **Latest release**: <https://github.com/Minis233/miniichat/releases/latest>
- Each release ships a signed `release` APK (for general use) and a `debug` APK (for development).

## Configuration

1. Open the drawer (top-left) → **Settings → Providers**
2. **Add provider**, pick a preset (or "Custom"), paste your API key
3. Tap **Fetch models**, or add a model id manually
4. Back to chat, tap the model chip in the top bar to switch model
5. (Optional) **Settings → Assistants** to set up role-specific system prompts

Other compatible endpoints:

| Provider | Base URL | Example model |
| --- | --- | --- |
| OpenAI | `https://api.openai.com/v1` | `gpt-4o-mini` |
| OpenRouter | `https://openrouter.ai/api/v1` | `openrouter/auto` |
| DeepSeek | `https://api.deepseek.com/v1` | `deepseek-chat` |
| Groq | `https://api.groq.com/openai/v1` | `llama-3.1-70b-versatile` |
| Mistral | `https://api.mistral.ai/v1` | `mistral-small-latest` |
| Together | `https://api.together.xyz/v1` | `meta-llama/Meta-Llama-3.1-70B-Instruct-Turbo` |
| Gemini (OpenAI shim) | `https://generativelanguage.googleapis.com/v1beta/openai` | `gemini-1.5-flash` |
| SiliconFlow | `https://api.siliconflow.cn/v1` | `Qwen/Qwen2.5-7B-Instruct` |
| Ollama | `http://<host>:11434/v1` | `llama3.2` |
| LM Studio | `http://<host>:1234/v1` | (your loaded model) |

> The base URL field auto-appends `/v1` if you forget it. For Ollama / LM Studio on a real device, replace `10.0.2.2` (emulator-only) with your computer's LAN IP.

## Build

The repo includes a GitHub Actions workflow that produces signed `release` and `debug` APKs on every push.

```bash
# Local build (needs JDK 17 + Android SDK)
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease   # falls back to debug-signed if no release.keystore present
# APKs at app/build/outputs/apk/{debug,release}/
```

To make a release locally, drop a `release.keystore` next to `app/build.gradle.kts` and set `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD` env vars (or gradle properties).

CI uses an ephemeral keystore generated at build time, so artifacts won't match a previous install signature — uninstall the debug APK before installing the release APK on the same device.

## Project layout

```
app/src/main/kotlin/com/miniichat
├── MainActivity.kt                  # Compose entry, locale + theme
├── ChatViewModel.kt                 # State + send/stream/persist
├── api/LlmClient.kt                 # ktor + SSE, multipart content
├── data/                            # DataStore (settings + conversations + providers + assistants)
├── ui/AppRoot.kt                    # Routing, drawer, back-stack
├── ui/ChatScreen.kt                 # Top bar, message stream, bubbles
├── ui/InputBar.kt                   # Text input + attachment picker
├── ui/ModelPicker.kt                # Bottom-sheet model selector
├── ui/Drawer.kt                     # Date-grouped chat list, search
├── ui/SettingsScreen.kt             # Settings hub
├── ui/ProvidersScreen.kt            # Provider editor + fetch models
├── ui/AssistantsScreen.kt           # Assistant editor
├── ui/MarkdownText.kt               # Inline markdown renderer
└── ui/theme/Theme.kt                # Material 3 + dynamic color
```

## License

[MIT](LICENSE)

## Acknowledgements

This project's feature scope is inspired by two excellent open-source LLM clients. **No source code from either project is copied** — MiniiChat is original Kotlin/Compose, and the references below are to their public README feature lists (functionality is not protected by copyright). Both deserve a star.

- **[rikkahub/rikkahub](https://github.com/rikkahub/rikkahub)** — A native Android LLM chat client, Apache-2.0. Inspired the Material You theming, multi-provider switching, prompt-variables format, and custom-headers idea.
- **[Chevey339/kelivo](https://github.com/Chevey339/kelivo)** — A Flutter LLM chat client, AGPL-3.0. Inspired the assistant-presets concept, multi-language support, and the per-provider extra-body customization angle.

If you build something on top of MiniiChat, please go give those projects a ⭐ as well.
