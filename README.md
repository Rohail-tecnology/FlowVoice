<div align="center">

# Swar

**Private, fast voice dictation for Android — powered by your own Groq API key.**

Speak naturally in WhatsApp, Gmail, Antigravity, Slack, or Notes. Swar cleans up fillers, fixes self-corrections, switches tone per app, and inserts ready-to-send text right at your cursor.

<p>
  <img src="https://img.shields.io/badge/version-v0.6.2-111111?style=flat-square" alt="Version v0.6.2" />
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026--35)-1F883D?style=flat-square" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Kotlin-Compose%20%26%20M3-18181B?style=flat-square" alt="Kotlin Jetpack Compose" />
  <img src="https://img.shields.io/badge/APK-1.68%20MB%20R8-FF3B30?style=flat-square" alt="1.68 MB R8 APK" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-0969DA?style=flat-square" alt="MIT License" /></a>
</p>

<p>
  <a href="https://github.com/Rohail-tecnology/FlowVoice/releases/latest"><strong>Download APK (Swar v0.6.2)</strong></a>
  &nbsp;·&nbsp;
  <a href="https://github.com/Rohail-tecnology/FlowVoice/raw/media/FlowVoice-Ad-v2.mp4">Watch 16:9 Film (1080p60)</a>
  &nbsp;·&nbsp;
  <a href="https://github.com/Rohail-tecnology/FlowVoice/raw/media/FlowVoice-Reel-9x16.mp4">Watch 9:16 Reel</a>
</p>

<br />

<a href="https://github.com/Rohail-tecnology/FlowVoice/raw/media/FlowVoice-Ad-v2.mp4">
  <img src="https://raw.githubusercontent.com/Rohail-tecnology/FlowVoice/media/FlowVoice-Ad-v2-Preview.gif" width="100%" alt="FlowVoice launch video preview — tap to watch full 1080p60 video with sound" />
</a>

<sub><em>Tap the preview above to play the full 1080p60 launch film with audio.</em></sub>

</div>

---

## Visuals

<table>
  <tr>
    <td width="60%" align="center">
      <img src="https://raw.githubusercontent.com/Rohail-tecnology/FlowVoice/media/FlowVoice-Logo-Preview.png" width="100%" alt="FlowVoice Acoustic Aperture adaptive app icon and Material You monochrome mask" />
      <br />
      <sub><strong>Acoustic Aperture Icon</strong> — adaptive masks &amp; Android 13+ monochrome</sub>
    </td>
    <td width="40%" align="center">
      <a href="https://github.com/Rohail-tecnology/FlowVoice/raw/media/FlowVoice-Reel-9x16.mp4">
        <img src="https://raw.githubusercontent.com/Rohail-tecnology/FlowVoice/media/FlowVoice-Reel-9x16-Preview.gif" width="220" alt="FlowVoice 9:16 vertical reel preview" />
      </a>
      <br />
      <sub><strong>9:16 Reel</strong> — tap for full 1080×1920p60 video</sub>
    </td>
  </tr>
</table>

---

## Why Swar

Most AI dictation apps charge **$8–$15/month**, lock you into an account, and store your transcripts on their servers. Swar takes the opposite route:

- **No subscription, no word cap** — bring your own free [Groq](https://console.groq.com) API key (`whisper-large-v3-turbo` is `$0.04/hr`, `whisper-large-v3` is `$0.11/hr`).
- **Built for Android first** — `1.68 MB` R8-shrunk APK, `16 KB` page-size aligned, native floating pill that glides above your keyboard without replacing Gboard.
- **Dual-Hypothesis Hinglish Fusion** — when `whisper-large-v3` upgrades a noisy clip, both transcripts are fused during polish so Hindi words and English/tech spellings both survive intact.
- **Live language lock + zero-loss offline queue** — see and cycle `AUTO / HNG / EN / HI` right from the pill, notification, or Home header; timed-out or failed uploads save locally into Journal with 1-tap **Transcribe**.
- **Per-app tone switching & practical daily tools** — `Prompt` in Antigravity/ChatGPT/Claude/Gemini, `Casual` in WhatsApp/SMS, `Work` in Gmail/Outlook/Slack/LinkedIn, auto media pause/resume, multi-line `{{date}}`/`{{time}}` snippets, plain-text vocabulary Export/Import, and `7d / 30d / All` Journal cleanup.

---

## Download Latest APK

- **Latest Release:** [**Swar `v0.6.2`**](https://github.com/Rohail-tecnology/FlowVoice/releases/latest) *(formerly FlowVoice — installs right over `v0.5.x` / `v0.6.1` with zero data loss)*
- **Direct APK file:** [**`Swar-v0.6.2.apk` (1.68 MB)**](https://github.com/Rohail-tecnology/FlowVoice/raw/apk/Swar-v0.6.2.apk)

| Detail | Value |
| --- | --- |
| Version | `0.6.2` (`versionCode 24`) |
| Package ID | `com.flowvoice.app` *(unchanged for safe in-place upgrades)* |
| Compatibility | Android 8.0+ (`minSdk 26`, `targetSdk 35`) |
| Packaging | R8 full-mode · `16 KB` page-size aligned · RSA-4096 (`v2` + `v3`) |
| Signing cert SHA-256 | `39051041a7fbb58c8a224b4dc470ceeb7775a474b21d8cf4bae9dd20fde0ecdf` |
| APK file SHA-256 | `53de89ff10434a8678f51c5ecc49c3a32cfe2595ddd55e43561daf6bb9257c90` |

---

## 2-Minute Setup

1. Install **`Swar-v0.6.2.apk`** (allow *Install unknown apps* if prompted).
2. Create a free API key at [console.groq.com/keys](https://console.groq.com/keys) (starts with `gsk_`).
3. Launch Swar — the **3-step setup guide** configures your language/tone, verifies your key, runs a live sandbox test, and then unlocks **Display over apps** + **Accessibility**.
4. Tap **Enable floating pill** (or add the **Swar** Quick Settings tile).

> **Upgrading from FlowVoice `v0.5.x`?** Install right over the existing APK to keep your encrypted key, notes, dictionary, learned fixes, and snippets. Replay setup anytime under **Studio → Appearance → Replay setup guide**.

---

## Recommended Settings

| Setting | Default / Recommended | Why |
| --- | --- | --- |
| **Speech model** | `Fast` (`whisper-large-v3-turbo`) | Fastest turnaround; switch to `Accurate` in noisy rooms |
| **Auto-upgrade noisy clips** | `ON` | Retries low-confidence clips (`avg_logprob < -0.80`) on `whisper-large-v3` |
| **Polish intelligence** | `Smart 120B` (`openai/gpt-oss-120b`) | Sharpest self-corrections, lists & Hinglish (`Fast 20B` for quick edits) |
| **Pill visibility** | `Smart` | Appears only when a text box is focused |
| **Auto tone per app** | `ON` | `Prompt` (AI apps), `Casual` (chats), `Work` (email/Slack/LinkedIn) |
| **Tone** | `Clean` | Strips fillers, fixes self-corrections, formats lists consistently |
| **Languages** | `Auto` or `Hinglish` | Multi-language chip selector with Roman-script Hinglish support |
| **Start & stop click** | `OFF` *(optional)* | Subtle synthesized PCM mic cue for earbuds / eyes-free use |
| **24h local audio replay** | `OFF` *(optional)* | Keeps clips privately on device (`24h` TTL / `20 MB` cap) to check mic vs. AI |

---

## Key Features

**Floating Smart Pill**
- Anodized graphite capsule with native hardware elevation shadow, `LayoutTransition` morphing, drag-tilt physics, bottom dismiss target, and automatic keyboard dodging.
- Neutral `Starting…` indicator until `AudioRecord` is live (no clipped first words), haptic confirm, 9-bar reactive equalizer, rotating polish rim, and animated checkmark.
- **`5s Undo` chip** right on the pill after every insert or edit — tap **Undo** to revert instantly, or tap the left side to start the next dictation immediately.
- **Inline Command Mode** — long-press the pill to edit highlighted text (`Edit sel`), or the entire field when nothing is selected (`Cmd`).
- **One-tap Retry pill** — holds failed uploads for `8s` (`Offline · Tap retry`) instead of dropping audio.

**Transcription & Formatting Engine (Engine v3.0)**
- Clean `16 kHz` mono PCM WAV (`VOICE_RECOGNITION`), streaming `80 Hz` high-pass filter, `-6 dBFS` peak normalization (up to `6×` whisper gain), and **speech-structure-preserving silence compression** (keeps short pauses `< 1.2s` intact for punctuation, shrinks dead air to `0.36s` to stop silence hallucinations).
- **Zero-latency Faithfulness Guard** catches dropped lead-in instructions before lists, deleted clauses, missing multi-digit numbers (outside self-corrections), and English↔Hinglish flipping — with one targeted repair retry or safe raw fallback.
- Adaptive `reasoning_effort` (`low` for quick notes, `medium` for `Prompt`, lists, self-corrections, Indic scripts, and long dictations), English + Hindi/Hinglish list cues (`pehla… dusra…`, `पहला… दूसरा…`), self-correction resolution, and single-word + 2–4 word phrase-loop stutter cleanup.
- Unicode-safe **background-music & foreign-script hallucination guard** — blocks CJK/Korean/Japanese/Cyrillic/music watermarks, trailing YouTube credits, low-confidence single-word silence noise, and leaked Romanized Hinglish in English-only mode.
- **Snippets** (`trigger => replacement`), **Personal dictionary**, and **Advanced learning** — safely extracts focused mistake→fix pairs from your Journal edits (stored locally on device, skipping emails/OTPs) and feeds them to Whisper and AI polish.

**Studio & Journal**
- Light and Dark OLED themes with Material You monochrome launcher icon.
- Local Room Journal with search (polished + raw text), `Polished` / `Raw (Undo AI)` toggle, STT/polish latency diagnostics, re-polish in any tone, optional clip playback, and guarded share/export.

---

## Privacy & Security

- **Zero backend, zero accounts, zero telemetry** — no analytics, no HTTP logging, no hardcoded API keys.
- **Hardware-encrypted key** — stored with Android Keystore **AES-256-GCM** (`allowBackup="false"`, Android 12+ `dataExtractionRules` blocking cloud backup and device-to-device transfer).
- **Sensitive fields blocked** — password, visible-password, web-password, numeric-password, OTP/PIN/CVV/card fields, and major password managers/authenticators are ignored.
- **Cross-app overwrite guard** — snapshots `windowId` + `packageName` on record start; copies to clipboard instead of overwriting if focus moves.
- **Hardened networking & prompts** — HTTPS-only, XML-escaped LLM tags, bidi-override stripping, bounded response reads, `finish_reason == "length"` truncation guard, and Android 13+ `EXTRA_IS_SENSITIVE` clipboard flags.
- **Ephemeral audio** — WAVs are deleted immediately after upload and on error/cancel (unless opt-in 24h local replay is enabled).

---

## Building from Source

**Requirements:** Android Studio (or Gradle 8.8+ with JDK 17 & Android SDK 35) · `minSdk 26` · `compileSdk 35` · `targetSdk 35`

```bash
# Run core JVM unit tests
gradle :app:testDebugUnitTest

# Build R8-shrunk unsigned release APK
gradle :app:assembleRelease
```

Align (`16 KB` page-size) and sign with your own keystore:

```bash
zipalign -f -P 16 4 app/build/outputs/apk/release/app-release-unsigned.apk FlowVoice-aligned.apk
apksigner sign --ks /path/to/release.jks --ks-key-alias <alias> \
  --v2-signing-enabled true --v3-signing-enabled true \
  --out FlowVoice.apk FlowVoice-aligned.apk
```

### Project Layout

```text
app/src/
├── main/java/com/flowvoice/app/
│   ├── data/        # PCM recorder, silence compressor, vault, Keystore, Room, Groq clients
│   ├── di/          # Hilt module & non-destructive Room migrations (2→3, 3→4)
│   ├── domain/      # Models, AppToneResolver, snippets, DictionaryLearner, CorrectionLearner
│   ├── service/     # Floating pill overlay, AccessibilityService, Quick Tile
│   └── ui/          # Onboarding, Flow, Journal, Studio, theme, ViewModel
└── test/java/com/flowvoice/app/
    └── FlowVoiceCoreTest.kt
```

---

## Version History

| Version | Highlights |
| --- | --- |
| **`v0.6.2`** | **Hinglish Latin-script & English rescue fix:** when `HNG` (`Hinglish`) STT returns Devanagari (even on `Accurate` model), runs a fast `language="en"` Turbo rescue pass as `<alt_transcript>` while keeping the Devanagari Hindi pass as `<transcript>` so English words keep their real spelling and Hindi words stay in Roman Hinglish (never translated); adds hard Devanagari/Urdu blocker to `PolishFaithfulnessGuard` in `HNG` mode with repair retry; updates `AUTO` mode prompt so mixed English–Hindi isn't forced into Devanagari; 23/23 JVM unit tests |
| `v0.6.1` | **Rebranded to Swar + zero-loss daily workflow:** Dual-Hypothesis Hinglish Fusion (`<alt_transcript>` fused when `whisper-large-v3` upgrades a clip), live language lock badge & 1-tap cycle (`AUTO / HNG / EN / HI`) on pill, notification & Home header (with `ON_RESUME` sync), Pending Offline Queue (`pending_*.wav` 30-day/30 MB cap, **Save offline** on Home, auto-save on retry timeout/service stop, 1-tap **Transcribe** with double-tap guard), auto media pause/resume (phone-call safe), multi-line `\n` & `{{date}}`/`{{time}}` snippets, plain-text dictionary/learned/snippet Export & Import, Journal `7d / 30d / All` cleanup, spoken `"scratch that"` / `"delete last sentence"`, `Home` tab cleanup, pending-clip stats fix, 22/22 JVM unit tests |
| `v0.5.12` | **Engine v3.0 (quality & faithfulness):** speech-structure-preserving `WavSilenceCompressor` (shrinks long dead air `> 1.2s` to `0.36s` to stop silence hallucinations), `PolishFaithfulnessGuard` with 1 targeted repair retry (catches dropped lead-in instructions, deleted clauses, missing numbers, and English↔Hinglish flips), adaptive `medium` reasoning on Prompt/lists/self-corrections/long/Indic notes, 2–4 word phrase-loop collapse, Hindi/Hinglish list cues (`pehla… dusra…`), trailing watermark & low-conf noise filtering, Urdu-regression guard, 20/20 JVM unit tests |
| `v0.5.11` | Preserves all preceding instructions, headings & context when formatting lists (especially `Prompt` mode); keeps mixed English–Hinglish intact without rewriting English or changing meaning; adds **Advanced learning** (local mistake→fix pairs from Journal edits fed to Whisper & polish, skipping emails/OTPs); filters leaked Romanized Hinglish in English-only mode; upgrades `Auto` language detection (`whisper-large-v3` retry on Urdu & low confidence); clearer plain-English setting descriptions; 16/16 JVM unit tests |
| `v0.5.10` | Studio-hardware floating pill polish: single calibrated border per state (removed clashing double bevel ring), distinct `STARTING` border, cross-faded colors & continuous rotation centered during morphing, locked `46dp` height (zero vertical jump), magnetic edge snap without bounce glitch, `14dp` unclipped shadow padding, hidden-view animation guards, and optimized `2.44 MB` launch preview GIF |
| `v0.5.9` | Fixed Hindi/English flipping & Hinglish meaning errors: English-only now blocks leaked Hindi/Urdu/Indic background music, smart `whisper-large-v3` + `language="hi"` retry on Urdu/misfired Hinglish detection, medium-effort Devanagari/Urdu→Hinglish transliteration with strict English preservation, and clearer language labels |
| `v0.5.8` | Pre-publish quality & reliability audit: word-boundary tone detection, safer Urdu/Hindi/music filtering, odd-byte WAV normalization fix, serialized start/stop chimes, field-scoped Undo & clipboard clear fix, RTL/status-bar pill positioning & touch-race fixes, atomic onboarding key verification, async MediaPlayer cleanup, and regression tests |
| `v0.5.7` | `Prompt` mode + Antigravity/AI detection (native & browser window title), music & foreign-script hallucination guard, single-pass no-selection Command Mode + WebView fallback, `"X and X"` stutter & hyphen cleanup |
| `v0.5.6` | Acoustic Aperture icon + Material You monochrome icon, 3-step progressive onboarding, `5s Undo` pill chip, synthesized start/stop clicks, selected-span Command Mode, auto-learned dictionary chips, opt-in 24h local replay, JVM unit tests |
| `v0.5.5` | Raw vs. Polished Undo AI edit & diagnostics (DB `2→3`), `Starting…` mic-ready haptic cue, 80 Hz HPF + `6×` whisper gain, `8s` Retry pill, multi-language chips, battery shortcut, anodized glass orb physics |
| `v0.5.4` | Deterministic list formatting across all tones, honest amber `Raw` / `20B` fallback pill, improved Gmail/WhatsApp tone switching, cached Keystore reads |
| `v0.5.3` | Unfinished-clause `<before_cursor>`, overlap deduplication, doubled-word grammar preservation, `2.4s` pill errors |
| `v0.5.2` | 4-agent security, crash & R8 release audit (22 files hardened, 16 KB alignment) |
| `v0.5.0` | Engine v2.0 (`gpt-oss-120b` / `20b`, adaptive `whisper-large-v3` fallback) |
| `v0.4.0` | Studio Light / Dark OLED redesign, WhatsApp placeholder fix, keyboard dodging |

---

<sub>Built by <a href="https://github.com/Rohail-tecnology">Rohail</a> · Released under the <a href="LICENSE">MIT License</a>. Independent open-source project — not affiliated with Groq, OpenAI, Google, Meta, or Anthropic.</sub>
