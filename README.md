# LiveBilingual — Standalone Android App (Kotlin + Jetpack Compose)

Complete single-module Android project implementing **LiveBilingual Master Prompt v6** (Min SDK 29, Target SDK 35, `arm64-v8a`, zero NDK/C++, zero accounts, zero login).

## Features Included
- **Audio Capture (`AudioCaptureManager` + `TranscriptionForegroundService`)**: Mic Mode (`AudioSource.MIC`, built-in mic routing, silenced-mic callback), Device Audio Mode (`AudioPlaybackCapture` with single-use `MediaProjection` acquired strictly after `startForeground()`), >3 s all-zero blocked-audio banner, bounded non-ref-counted `PARTIAL_WAKE_LOCK`, and one-tap battery optimization exemption prompt.
- **Two True WebSocket Streaming Engines (`LiveTranscriptionClient`)**:
  - Primary: **Gemini `gemini-transcribe-live-1`** with exact `models/gemini-transcribe-live-1` setup frame, continuous 100 ms PCM streaming, 48,000-byte circular `PcmRingBuffer`, graceful `goAway` rotation, `sessionResumptionUpdate.newHandle` fallback, and unexpected-drop / WS `1008` lossless replay.
  - Backup / Switchable: **Deepgram `nova-3`** (`language=multi&language_hint=en&language_hint=ar`) with automatic failover on Gemini error/rate limit.
- **Crash-Safe Local Storage (`SessionStorage`)**: Append-only JSONL files in app-private storage, monotonic `Session 1 / 2 / 3` numbering, one-swipe delete, Copy, Markdown (`.md`) export via `CreateDocument`, and on-demand **Summarize / Action Items** (`gemini-3.8-flash:generateContent`).
- **Security**: Hardware-backed **Android Keystore AES-256-GCM** + Jetpack DataStore (fresh 12-byte random IV per encryption), URL & header secret scrubbing, and **Test Key** validation.
- **Material 3 UI & Native Floating Live-Captions Overlay**: Dynamic Color + neutral Light/Dark fallback, mixed Arabic + English `TextDirection.Content` / `BidiFormatter`, native `WindowManager` `FrameLayout + TextView` floating 2–3 line box (`55%–100%` background alpha, `100%` opaque text), smooth drag, one-tap expand, and Click-Through Lock with unlock in both the persistent notification and Main Screen.

## Build the Installable APK
### Option 1 — Automatic Cloud Build (GitHub Actions, Zero Local Setup)
1. Unzip this folder and push its contents to a new GitHub repository.
2. Open the **Actions** tab → **Build LiveBilingual APK** → download the **`LiveBilingual-arm64-v8a-APK`** artifact (`LiveBilingual-arm64-v8a.apk`) and install it on your phone.

### Option 2 — Build Locally in Android Studio
1. Open this folder in **Android Studio Ladybug+** (JDK 17).
2. Run **Build → Build Bundle(s) / APK(s) → Build APK(s)** or run `gradle testDebugUnitTest assembleDebug`.
3. Install `app/build/outputs/apk/debug/app-debug.apk` onto your Android device.
