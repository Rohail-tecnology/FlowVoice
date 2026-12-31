# FlowVoice

A fast, studio-minimal native Android voice dictation app built with Kotlin, Jetpack Compose, Material 3, Hilt, Room, and OkHttp — powered by your own **Groq** API key (`whisper-large-v3-turbo` / `whisper-large-v3` + `openai/gpt-oss-120b` / `openai/gpt-oss-20b`).

## Final Release — `v0.5.3` (`versionCode = 12`)

- **Studio UI (Light & Dark OLED)** — pure white / true obsidian surfaces, tight-tracked neo-grotesque typography, live red accent, 5-bar acoustic brand icon, flat hairline-divided Journal, and native grouped Studio settings.
- **Dynamic-Island floating pill** — matte carbon capsule with native hardware elevation shadow, instant tap animation, pulsing live dot, 9-bar reactive equalizer, rotating specular polishing rim, self-drawing emerald checkmark, keyboard dodging, and **Smart** visibility (appears only when a text box is focused).
- **Advanced Groq dictation engine**
  - Direct clean `VOICE_RECOGNITION` audio capture (no OEM noise suppressor or aggressive frame trimming, streaming `-6 dBFS` peak normalization, non-blocking tail drain, 5-minute auto-stop).
  - `whisper-large-v3-turbo` (**Fast**) with automatic confidence-based upgrade to `whisper-large-v3` (**Accurate**) on doubtful clips (`avg_logprob < -0.60`), plus conservative watermark/loop filtering.
  - Dual polish models: **Smart 120B** (`openai/gpt-oss-120b`) and **Fast 20B** (`openai/gpt-oss-20b`) with fallback, deterministic `temperature = 0.0`, full-sentence self-correction handling, grammatical doubled-word preservation (`"in in"`, `"that that"`), spoken list/punctuation formatting, and Roman-script **Hinglish**.
  - **Mid-sentence continuation** sends only the current unfinished clause (max 80 chars, never prior completed sentences) with automatic prefix-overlap deduplication.
  - **Per-app automatic tone** (Casual in WhatsApp/Telegram/Instagram/SMS, Work in Gmail/Outlook/Slack/Teams/LinkedIn, Docs/Notes, AI prompt boxes) and **Command Mode** (long-press the pill inside any text field to rewrite it).
  - **Snippets & Personal Dictionary** — single-pass Unicode-boundary `trigger => replacement` shortcuts and Whisper spelling hints.
  - **Clear pill error feedback** (`Timeout`, `Offline`, `Server err`, `Bad key`, `Rate limit`, `Too large`, `Too short`, `No voice`, `Mic busy`, `Empty STT`, `Too long`) held for `2.4s`.
- **Voice Journal** — live stats (**Words / Min Saved / Avg WPM / Streak**), search, **Edit & Re-polish** sheet, `Raw` fallback label, sensitive clipboard copy, and guarded Share/Export.
- **Security & Privacy (4-agent audit complete)**
  - API key encrypted on-device with Android Keystore **AES-256-GCM** (automatic recovery from invalidated keys; never wiped on transient errors; password keyboard with autocorrect disabled).
  - Blocks password, visible-password, web-password, numeric-password, OTP/PIN/CVV/card/SSN fields, and password-manager / authenticator apps.
  - Cross-app TOCTOU guard snapshots the target window/package at recording start so focus switches copy instead of overwriting another app.
  - XML-escaped LLM inputs against delimiter prompt injection, bidi-override stripping, `finish_reason == "length"` truncation checks, cancellable OkHttp calls with bounded response reads.
  - Temp audio deleted immediately after upload and on all overlay/null-key/cancel failure paths.
  - `allowBackup="false"`, `fullBackupContent="false"`, `dataExtractionRules` blocking Android 12+ cloud backup & device-to-device transfer, `usesCleartextTraffic="false"`, system CAs only.
  - Quick Settings Tile requires `unlockAndRun` when locked; zero hardcoded API keys, zero analytics, zero logging.
- **Hardened R8 Release APK** — `r8-mode: full` (`8.5.35`), resource shrinking, retracable `LineNumberTable` with anonymized `SourceFile`, `isDebuggable = false`, `vcsInfo.include = false`, `DebugProbesKt.bin` excluded, **16 KB page-size aligned**, signed with RSA-4096 APK Signature Scheme **v2 + v3** (`1.59 MB`).

## Quick Setup (for You, Friends & Family)
1. Download and install **`FlowVoice-v0.5.3.apk`** from the **`apk`** branch (allow *Install unknown apps* if prompted).
2. Create a free Groq API key at [console.groq.com](https://console.groq.com) (keys start with `gsk_`).
3. Open **Studio → Groq connection**, paste your key, tap **Save**, and tap **Test**.
4. On **Flow**, complete the 4 setup checks (Groq key, Microphone, Display over other apps, Accessibility smart pill).
5. Tap **Enable floating pill** (or add the **FlowVoice** tile to Android Quick Settings).

### Recommended Settings
- **Speech model:** `Fast` (`whisper-large-v3-turbo`)
- **Auto-upgrade noisy clips:** **ON** *(switch to `Accurate` in loud rooms)*
- **Polish intelligence:** `Smart 120B`
- **Pill visibility:** `Smart`
- **Auto tone per app:** **ON**
- **Tone:** `Clean` | **Language:** `Auto` *(or `Hinglish` for Roman Hindi-English)*
- **Personal dictionary:** Add names or terms you dictate often (e.g., `Priya`, `FlowVoice`).

## Building from Source
- Open `FlowVoice/` in Android Studio (JDK 17, compileSdk 35, minSdk 26, targetSdk 35) and run, or execute `gradle assembleRelease`.
- Neither debug nor release builds embed API keys; every user supplies their own key securely in **Studio**.
- Keep your release keystore (`*.jks`), password file (`*.pass`), and R8 `mapping.txt` stored safely **outside** Git.
- Before any public Play Store launch, add a backend proxy + user auth instead of BYOK if you want managed billing, plus explicit Room migrations before incrementing DB version `2`.
