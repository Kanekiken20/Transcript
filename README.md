# Transcript

[![Android CI](https://github.com/Kanekiken20/Transcript/actions/workflows/build-apk.yml/badge.svg)](https://github.com/Kanekiken20/Transcript/actions/workflows/build-apk.yml)

Standalone, account-free Android application (Kotlin + Jetpack Compose, Min SDK 29 / Target SDK 35, `arm64-v8a`, zero NDK/C++) for real-time mixed **Arabic + English (RTL/LTR)** verbatim live transcription, speaker diarization, and click-through floating captions using bring-your-own-key (BYOK) streaming engines.

Download the latest CI-built APK from [**GitHub Releases**](https://github.com/Kanekiken20/Transcript/releases/latest).

## Runtime Pipeline

```mermaid
flowchart LR
    A[Mic / Device Audio<br/>AudioPlaybackCapture + MediaProjection] --> B[AudioCaptureManager<br/>+ PcmRingBuffer]
    B --> C[FailoverTranscriptionClient<br/>Gemini Live · Soniox · Deepgram]
    C --> D[BidiHelper<br/>Mixed Arabic/English RTL+LTR]
    D --> E[FloatingCaptionOverlay<br/>Click-Through WindowManager]
    D --> F[SessionStorage<br/>Append-Only JSONL + Markdown]
```

## Design Decisions & Tradeoffs

- **Bounded PCM ring buffer + shared failover stream (`PcmRingBuffer` / `FailoverTranscriptionClient`):** Decouples real-time audio capture from network jitter and lets configured BYOK adapters (Gemini Live, Soniox, Deepgram) fail over without restarting Android's single-use `MediaProjection` capture token.
- **Append-only JSONL over SQLite (`SessionStorage`):** Live captions stream continuously during long meetings/lectures; line-delimited JSONL avoids schema migrations, survives sudden process kills cleanly, and exports directly to speaker-attributed Markdown.
- **Native `WindowManager` overlay with explicit `BidiFormatter` (`FloatingCaptionOverlay` / `BidiHelper`):** Mixed Arabic (RTL) and English (LTR) code-switching breaks naive caption boxes; native `TextView` + `BidiFormatter` keeps overlay memory overhead minimal while supporting smooth drag and click-through lock.
- **Hardware-backed Android Keystore (`AES-256-GCM`) + zero accounts:** Users keep full control of API keys encrypted with per-record 12-byte random IVs, and `SecretScrubber` strips credentials before logging.

## Core Components

- **Dual-Source Audio Capture** — [`AudioCaptureManager.kt`](app/src/main/java/com/livebilingual/app/audio/AudioCaptureManager.kt) and [`TranscriptionForegroundService.kt`](app/src/main/java/com/livebilingual/app/audio/TranscriptionForegroundService.kt) support Microphone Mode and internal Device Audio Mode (`AudioPlaybackCapture` + `MediaProjection` acquired strictly after `startForeground()`), backed by [`PcmRingBuffer.kt`](app/src/main/java/com/livebilingual/app/core/PcmRingBuffer.kt).
- **Multi-Engine WebSocket Failover** — [`FailoverTranscriptionClient.kt`](app/src/main/java/com/livebilingual/app/transcription/FailoverTranscriptionClient.kt) coordinates BYOK adapters: [`GeminiTranscribeLiveAdapter.kt`](app/src/main/java/com/livebilingual/app/transcription/GeminiTranscribeLiveAdapter.kt), [`SonioxLiveAdapter.kt`](app/src/main/java/com/livebilingual/app/transcription/SonioxLiveAdapter.kt), and [`DeepgramNova3LiveAdapter.kt`](app/src/main/java/com/livebilingual/app/transcription/DeepgramNova3LiveAdapter.kt).
- **Bidi Floating Captions & Diarization** — [`BidiHelper.kt`](app/src/main/java/com/livebilingual/app/core/BidiHelper.kt) and [`FloatingCaptionOverlay.kt`](app/src/main/java/com/livebilingual/app/overlay/FloatingCaptionOverlay.kt) render mixed Arabic/English live captions with speaker badges and renaming.
- **Local-First Security & Storage** — [`KeystoreCipher.kt`](app/src/main/java/com/livebilingual/app/core/KeystoreCipher.kt), [`SecretScrubber.kt`](app/src/main/java/com/livebilingual/app/core/SecretScrubber.kt), and [`SessionStorage.kt`](app/src/main/java/com/livebilingual/app/storage/SessionStorage.kt).
- **Unit Tests & CI** — [`app/src/test`](app/src/test/java/com/livebilingual/app) covers bidi formatting, ring buffer bounds, JSONL storage, and WebSocket parsing/scrubbing; [`build-apk.yml`](.github/workflows/build-apk.yml) runs `gradle testDebugUnitTest assembleDebug` and publishes the APK on every push.

## Build & Test

```bash
# Run unit tests and build the arm64-v8a debug APK (JDK 17 + Android SDK)
gradle testDebugUnitTest assembleDebug
```

Or download the prebuilt APK directly from [Releases](https://github.com/Kanekiken20/Transcript/releases/latest) (no account required; configure your own Gemini, Soniox, or Deepgram key in-app).

## License

Licensed under the **MIT License** — see [`LICENSE`](LICENSE).
