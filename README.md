# FlowVoice

A calm, editorial Android voice dictation app built to rival **Wispr Flow**, **Superwhisper**, and **Willow Voice** — powered by your own **Groq** API key (`whisper-large-v3-turbo` / `whisper-large-v3` + `openai/gpt-oss-20b`).

## What's Inside (v0.3.0)
- **Warm editorial design** — parchment cream / espresso charcoal themes, deep forest-green accents, terracotta live-voice pulse, Serif/Sans typography, and a custom adaptive vector logo (zero default purple!).
- **Smart focus-aware floating bubble** — automatically fades in **only** when you tap a text box and disappears when you leave it, plus a **Quick Settings Tile** for 1-tap toggle.
- **Per-app automatic tone** — detects WhatsApp/Telegram/Instagram/Discord (**Casual**) vs. Gmail/LinkedIn/Outlook/Docs (**Work**) automatically via active package name (zero keystroke logging).
- **Android Command Mode** — long-press the floating bubble inside any text box and speak an edit command (*"make it shorter"*, *"make this polite"*, *"translate to Hindi"*).
- **Real audio-reactive waveform & Cancel / Retry** — bars react to actual microphone RMS loudness; failed uploads preserve your audio so **1-tap Retry** never loses a recording.
- **Snippets, Replacements & Dictionary** — `trigger => replacement` shortcuts (e.g. `my email => you@example.com`, `grog => Groq`) plus Whisper spelling hints.
- **Custom AI Mode & Hinglish** — write your own formatting prompt or switch to Roman-script **Hinglish**.
- **Model picker & live API key tester** — toggle `whisper-large-v3-turbo` (Fast) vs. `whisper-large-v3` (Accurate), and validate your Groq key with zero tokens billed.
- **Voice Journal** — live **Words / Min Saved / Avg WPM / Streak** stats, search, **Edit & Re-polish** bottom sheet, **Share**, and full journal export.
- **Privacy & Security** — Android Keystore AES-256-GCM key storage, HTTPS-only network policy, password fields strictly skipped, temp audio deleted on success, R8 minification, and `allowBackup="false"`.

## Quick Setup
1. Download and install **`FlowVoice-v0.3.0.apk`** from the **`apk`** branch (signed with a 4096-bit RSA release key, APK Signature Scheme v2 + v3 — upgrades cleanly over v0.2.0).
2. Open **Studio → Groq API key**, paste your `gsk_...` key from [console.groq.com](https://console.groq.com), tap **Save**, and tap **Test key**.
3. On **Flow**, complete the setup checklist (Microphone, Floating bubble overlay, Smart focus & auto-paste).
4. Tap **Enable Smart Bubble** (or add the FlowVoice tile to Android Quick Settings).

## Building from Source
- Open `FlowVoice/` in Android Studio and click **Run**, or add `GROQ_API_KEY=gsk_...` to `local.properties` for local debug builds only (release builds always keep it empty).
- Before publishing publicly on the Play Store, add a thin backend proxy + user auth so your personal Groq key never ships inside public APKs.
