# FlowVoice

**Fast, private, studio-minimal Android voice dictation** powered by your own **Groq** API key (`whisper-large-v3-turbo` / `whisper-large-v3` + `openai/gpt-oss-120b` / `openai/gpt-oss-20b`).

Speak naturally in any Android app — WhatsApp, Gmail, Slack, Notes, or ChatGPT — and FlowVoice transcribes, cleans up fillers & self-corrections, and inserts polished text right where your cursor is.

![Version](https://img.shields.io/badge/version-v0.5.7-111111?style=flat-square)
![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026--35)-34A853?style=flat-square)
![Stack](https://img.shields.io/badge/Kotlin-Jetpack%20Compose%20%26%20M3-7F52FF?style=flat-square)
![Build](https://img.shields.io/badge/Release-R8%20Full--Mode%20%7C%2016%20KB-0A66C2?style=flat-square)

---

## Download Latest APK

- **Direct download:** [**Download `FlowVoice-v0.5.7.apk` (1.65 MB)**](https://github.com/Rohail-tecnology/FlowVoice/raw/apk/FlowVoice-v0.5.7.apk)
- **APK branch:** [Browse the `apk` branch](https://github.com/Rohail-tecnology/FlowVoice/tree/apk)

> **Build details:** `versionCode 16` · `versionName 0.5.7` · Android 8.0+ (`minSdk 26`, `targetSdk 35`) · R8 full-mode (`8.5.35`) · 16 KB page-size aligned · Signed RSA-4096 (APK Signature Scheme `v2` + `v3`)
>
> **SHA-256 signing certificate:** `39051041a7fbb58c8a224b4dc470ceeb7775a474b21d8cf4bae9dd20fde0ecdf`
>
> *(Note: if this repository is currently private, direct downloads require GitHub access to the repo; once made public, anyone can download directly from the link above.)*

---

## Quick Setup (2 Minutes)

1. **Install the APK** — download [`FlowVoice-v0.5.7.apk`](https://github.com/Rohail-tecnology/FlowVoice/raw/apk/FlowVoice-v0.5.7.apk) and open it on your Android phone (allow *Install unknown apps* if prompted).
2. **Get a free Groq API key** — sign in at [console.groq.com](https://console.groq.com), create an API key (starts with `gsk_`).
3. **Connect your key** — open **Studio → Groq connection**, paste your key, tap **Save**, then tap **Test**.
4. **Finish the 4 setup checks** on the **Flow** tab:
   - Groq API key connected
   - Microphone permission
   - Display over other apps (for the floating pill)
   - Accessibility smart pill (for smart auto-show, keyboard dodging, and text insertion)
5. **Turn it on** — tap **Enable floating pill** (or add the **FlowVoice** tile to Android Quick Settings for 1-tap toggle).

---

## Recommended Settings

| Setting | Recommended | Why |
| --- | --- | --- |
| **Speech model** | `Fast` (`whisper-large-v3-turbo`) | Fastest dictation; switch to `Accurate` in noisy rooms |
| **Auto-upgrade noisy clips** | **ON** | Retries doubtful clips (`avg_logprob < -0.60`) on `whisper-large-v3` |
| **Polish intelligence** | `Smart 120B` (`openai/gpt-oss-120b`) | Sharpest self-corrections, lists, and Hinglish; `Fast 20B` for instant simple edits |
| **Pill visibility** | `Smart` | Appears only when a text box is focused |
| **Auto tone per app** | **ON** | Casual in chats, Work in email/work apps |
| **Tone** | `Clean` | Fixes fillers, punctuation, and self-corrections while preserving intent |
| **Language** | `Auto` | Switch to `Hinglish` for natural Roman-script Hindi-English |
| **Personal dictionary** | *Your names/terms* | Improves Whisper spelling for names (e.g., `Priya`), brands, and jargon |

---

## Features

### Floating Smart Pill
- Crisp Dynamic-Island style matte carbon capsule with native Android hardware elevation shadow.
- Instant tap feedback, pulsing live dot, 9-bar reactive equalizer, rotating specular polishing rim, and animated emerald checkmark.
- Automatically glides **above your soft keyboard**, snaps cleanly to screen edges, and hides when no text field is focused (**Smart** mode).
- **Single-tap** to dictate and insert; **long-press** inside any text box for **Command Mode** (*"make this shorter"*, *"make it polite for email"*, *"translate to Hindi"*).
- **Drag to bottom** to dismiss, or toggle anytime from the **Quick Settings Tile**.
- Clear, specific pill error labels (`Timeout`, `Offline`, `Server err`, `Bad key`, `Rate limit`, `Too large`, `Too short`, `No voice`, `Mic busy`, `Empty STT`, `Too long`) held for `2.4s`.

### Dictation & Polish Engine
- **Clean audio capture** — direct `VOICE_RECOGNITION` 16 kHz mono PCM (no OEM noise suppressor or frame trimming), streaming `-6 dBFS` peak normalization, non-blocking tail drain on stop, and 5-minute auto-stop safety limit.
- **Faithful self-corrections** — resolves changes like *"meet at 4:00 actually no at 3:30"* → *"Meet at 3:30."* without dropping surrounding words, using deterministic `temperature = 0.0`.
- **Smart grammar & lists** — removes fillers/accidental stutters while keeping valid grammatical doubles (*"sign in in"*, *"know that that"*), formats spoken lists & punctuation commands, and writes Roman-script **Hinglish**.
- **Mid-sentence continuation** — reads only the current unfinished clause (up to 80 chars, never prior completed sentences) and strips duplicated prefixes before inserting.
- **Per-app tone** — detects messaging apps (**Casual**), email/work apps (**Work**), docs/notes, and AI prompt boxes automatically from the package name without logging keystrokes.
- **Snippets & replacements** — single-pass Unicode-boundary `trigger => replacement` shortcuts (supports symbols like `@email` and `c++` without cascading loops).

### Studio UI & Voice Journal
- Minimal **Light** and **Dark OLED** themes with adaptive 5-bar acoustic brand icon.
- **Journal** with live stats (**Words / Min Saved / Avg WPM / Streak**), search, **Edit & Re-polish** sheet, `Raw` fallback indicator when LLM polish is skipped, sensitive clipboard copy, and guarded Share/Export.

---

## Security & Privacy

Audited with a 4-agent defensive security, reliability, and R8 release review:

- **Bring your own key** — zero embedded API keys in debug or release APKs; zero analytics, telemetry, or logging.
- **Encrypted key storage** — Groq API key stored via Android Keystore **AES-256-GCM** with safe recovery from invalidated keys (password keyboard with autocorrect disabled).
- **Sensitive-field blocking** — skips password, visible-password, web-password, numeric-password, OTP/PIN/CVV/card/SSN fields, and known password managers/authenticators (1Password, Bitwarden, KeePass, LastPass, Dashlane, Proton Pass, Authy, Google Authenticator).
- **Cross-app overwrite protection** — snapshots the active `windowId` and `packageName` on record start; if focus shifts before insertion, FlowVoice copies to clipboard instead of overwriting another app.
- **Prompt & network hardening** — HTTPS-only (`usesCleartextTraffic="false"`, system CAs only), XML-escaped LLM inputs against delimiter breakout, Unicode bidi-override stripping, truncation checks (`finish_reason == "length"`), cancellable OkHttp calls, and bounded JSON reads.
- **Zero lingering data** — temporary WAV recordings are deleted immediately after upload and on overlay/cancel/null-key failures; `allowBackup="false"`, `fullBackupContent="false"`, and `dataExtractionRules` block Android 12+ cloud backup and device-to-device transfer; clipboard copies set `EXTRA_IS_SENSITIVE` on Android 13+.
- **Lock-screen safe** — Quick Settings Tile requires `unlockAndRun` when the device is locked.

---

## Tech Stack & Architecture

- **Language & UI:** Kotlin 2.0, Jetpack Compose, Material 3, Navigation Compose
- **DI & Persistence:** Hilt, Room (local on-device transcript history), Android Keystore
- **Networking & Audio:** OkHttp 4.12, `AudioRecord` 16 kHz mono PCM WAV
- **Android Services:** `OverlayDictationService` (`foregroundServiceType="microphone"`), `FlowVoiceAccessibilityService` (minimal events), `FlowVoiceTileService`

```text
app/src/main/java/com/flowvoice/app/
├── data/
│   ├── audio/        # Session-owned PCM recorder & streaming normalizer
│   ├── local/        # Keystore AES-GCM storage & Room database
│   ├── remote/       # Groq Whisper STT & GPT-OSS polish clients
│   └── repository/   # Transcription pipeline & temp-file hygiene
├── di/               # Hilt module
├── domain/           # Models, tone resolver, snippets, repository interface
├── service/          # Floating pill overlay, AccessibilityService, Quick Tile
└── ui/               # Studio, Flow, Journal screens, theme, ViewModel, permissions
```

---

## Building from Source

### Requirements
- Android Studio (or Gradle 8.8 + JDK 17 + Android SDK 35)
- `minSdk 26` · `compileSdk 35` · `targetSdk 35`

### Build Release APK
```bash
gradle assembleRelease
```
The release build runs `isMinifyEnabled = true`, `isShrinkResources = true`, `isDebuggable = false`, and `proguard-android-optimize.txt` with `mapping.txt` written to `app/build/outputs/mapping/release/mapping.txt`.

To produce a signed, 16 KB-aligned APK using your own keystore:
```bash
zipalign -f -P 16 4 app/build/outputs/apk/release/app-release-unsigned.apk FlowVoice-aligned.apk
apksigner sign --ks /path/to/release.jks --ks-key-alias <alias> \
  --v2-signing-enabled true --v3-signing-enabled true \
  --out FlowVoice.apk FlowVoice-aligned.apk
```

### Before Making Public / Publishing
- Keep your release keystore (`*.jks`, `*.p12`, `*.pfx`), password files (`*.pass`), `local.properties`, and R8 `mapping.txt` safely stored **outside Git** (already excluded in `.gitignore`).
- If you later want to publish on Google Play without requiring users to bring their own Groq key, place a thin authenticated backend proxy in front of Groq and add explicit Room migrations before bumping database version `2`.

---

## Version History

| Version | Highlights |
| --- | --- |
| **`v0.5.7`** | True **`Prompt` mode** with automatic **Antigravity / AI app detection** (native & Chrome/PWA window titles), Unicode-safe **background-music & foreign-script hallucination guard** (blocks CJK/Korean/Japanese/Cyrillic/music tags while preserving Hindi & Hinglish), single-pass **no-selection Command Mode** + WebView editable scan & `replaceRange` paste fallback, and **`"X and X"` stutter + non-breaking hyphen cleanup** |
| `v0.5.6` | New **Acoustic Aperture** app icon + Material You monochrome icon, progressive 3-step **onboarding** with live before/after preview & sandbox test, **5s Undo** chip on the floating pill, optional synthesized **start/stop clicks**, selected-span + whole-field **inline Command Mode**, **auto-learned dictionary** chips on Journal edits, opt-in **24h local audio replay** (20 MB cap, DB `3→4`), and **core JVM unit tests** |
| `v0.5.5` | Raw vs. Polished Undo AI edit & STT/polish diagnostics (safe DB migration `2→3`), neutral `Starting…` mic-ready haptic cue, 80 Hz rumble filter + `6×` whisper gain, one-tap overlay Retry pill, multi-language chip picker, Unrestricted battery shortcut, anodized glass orb + `LayoutTransition` + drag-tilt physics |
| `v0.5.4` | Deterministic list formatting across all tones (`<formatting>` cue hints), honest amber `Raw` / `20B` fallback pill, reliable Gmail/email/WhatsApp tone switching (`targetSnapshot` priority + overlay filter), cached Keystore key & faster STT/polish timeouts |
| `v0.5.3` | Unfinished-clause-only `<before_cursor>`, echoed-prefix deduplication, neutral prompt examples, grammatical doubled-word preservation, `-0.60` auto-upgrade threshold, clearer `2.4s` pill errors |
| `v0.5.2` | Full 4-agent security, crash, and R8 release audit (22 files hardened, Android 12+ `dataExtractionRules`, 16 KB alignment, `START_NOT_STICKY`) |
| `v0.5.1` | Fixed dropped words (removed OEM NS & aggressive frame trimming), fixed STT `fallbackText` bug & blocklist, fixed self-correction prompt |
| `v0.5.0` | Engine v2.0 (`openai/gpt-oss-120b` / `20b`, adaptive `whisper-large-v3` fallback, app writing profiles) |
| `v0.4.3` | Dynamic-Island pill redesign with native hardware shadow, lively tap motion, 9-bar equalizer, rotating polish rim |
| `v0.4.0` | Complete Studio Light/Dark OLED redesign, WhatsApp placeholder fix, keyboard dodging |
