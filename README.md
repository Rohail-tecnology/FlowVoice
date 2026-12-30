# FlowVoice

A clean, lightweight Android voice dictation app (Wispr Flow style) powered by **Groq** (`whisper-large-v3-turbo` for speech-to-text and `openai/gpt-oss-20b` for fast cleanup and tone rewriting).

## Features
- **System-wide floating mic pill** — works over WhatsApp, Gmail, Chrome, Notes, and more.
- **Auto-paste at cursor** — minimal-privilege Accessibility Service inserts transcripts directly into the focused input field (never reads passwords or logs keystrokes), with clipboard fallback.
- **Writing tones** — `Exact`, `Clean` (strips filler words), `Casual`, and `Professional`.
- **Personal dictionary** — add names, brands, or jargon so Whisper spells them right.
- **Local history** — saved offline in Room with one-tap copy and delete.
- **Security built in** — Android Keystore AES-256-GCM key storage, HTTPS-only network policy, temporary audio deleted immediately after upload, R8 minification for release builds, and `allowBackup="false"`.

## How to Run on Your Phone
1. Open the `FlowVoice` folder in **Android Studio**.
2. Wait for Gradle sync to download dependencies.
3. Add your Groq API key from [console.groq.com](https://console.groq.com) using **either** safe method:
   - **Option A (Recommended):** Install the app, open **Settings**, paste your `gsk_...` key, and tap **Save key**. It is stored encrypted on your device.
   - **Option B (Auto-loaded for local debug builds only):** Add this line to `FlowVoice/local.properties` (already ignored by `.gitignore`):
     ```properties
     GROQ_API_KEY=gsk_your_key_here
     ```
     Release builds always leave this field empty.
4. Click **Run** to install on your Android phone (Android 8.0+ / API 26+).
5. On the **Home** tab, follow the interactive setup checklist:
   - Grant **Microphone access**
   - Allow **Floating mic bubble** (`Display over other apps`)
   - *(Optional)* Enable **Auto-paste service** in Accessibility settings
6. Tap **Start Floating Bubble**, switch to any app, tap the pill to speak, and tap again to insert your cleaned text.

## Before Publishing to the Play Store
Never hardcode your personal Groq API key inside a public APK. Before sharing publicly:
- Put a small backend proxy (e.g., Cloud Run or Cloudflare Workers) in front of `api.groq.com` so the key stays on your server.
- Add user auth and rate limits to the proxy.
- Create a release signing keystore (never commit `.jks` or `.keystore` files).
