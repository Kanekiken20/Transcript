# LiveBilingual — Standalone Android App (Kotlin + Jetpack Compose)

Complete single-module Android project implementing **LiveBilingual v1.1.0** (Min SDK 29, Target SDK 35, `arm64-v8a`, zero NDK/C++, zero accounts, zero login). This is an in-place upgrade of `com.livebilingual.app` with `versionCode = 2`.

## Features Included
- **Audio Capture (`AudioCaptureManager` + `TranscriptionForegroundService`)**: Mic Mode (`AudioSource.MIC`, built-in mic routing, silenced-mic callback), Device Audio Mode (`AudioPlaybackCapture` with single-use `MediaProjection` acquired strictly after `startForeground()`), >3 s all-zero blocked-audio banner, bounded non-ref-counted `PARTIAL_WAKE_LOCK`, and one-tap battery optimization exemption prompt.
- **Three Selectable WebSocket Streaming Engines (`LiveTranscriptionClient`)**: Gemini Live raw-verbatim transcription, Soniox `stt-rt-v6` pure ASR with token-level speaker diarization, and Deepgram Nova-3 diarization; configured engines share the captured PCM stream for multi-hop failover.
- **Speaker Identification & Naming**: Native diarization labels, accessible color badges, instant speaker renaming, on-demand Gemini speaker assignment for sessions without native labels, and speaker-aware Copy / Markdown export.
- **Crash-Safe Local Storage (`SessionStorage`)**: Backwards-compatible append-only JSONL files in app-private storage, monotonic `Session 1 / 2 / 3` numbering, one-swipe delete, Copy, Markdown (`.md`) export via `CreateDocument`, and on-demand **Summarize / Action Items** (`gemini-3.8-flash:generateContent`).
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
