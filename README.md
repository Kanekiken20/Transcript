# LiveBilingual Studio

Android 10+ live captions for English and Egyptian Arabic (`ar-EG`), with bundled offline **TinyASR v11 + TinyLID** alongside cloud **Soniox Live (`stt-rt-v6`)**, **Gemini Live**, and **Deepgram Nova-3**. Studio installs alongside the original LiveBilingual app with its own local history and keys (`com.livebilingual.studio`).

## Engines & First Session

1. **Offline out of the box (TinyASR Local):** Select **TinyASR** on the main screen (or **Use TinyASR Offline** in the setup sheet). No API key or internet connection is required.
   - **Auto (EN + Egyptian AR):** Uses bundled **TinyLID** with Silero VAD to detect English (`en-US`, TZF8 v11) vs Egyptian Arabic (`ar-EG`, TZF7) per utterance while running only one active recognizer session at a time, replaying the current utterance seamlessly on language switches.
   - **Single-language modes:** Pick **English**, **Arabic (Egyptian)**, or **Arabic (Standard)** to load a single model and halve RAM usage.
   - Selecting **TinyASR Local** strictly keeps audio on-device and never fails over to cloud providers.
2. **Cloud engines (optional):** Add a **Soniox**, **Gemini**, or **Deepgram** API key in Settings or the setup sheet.
   - **Soniox Live (`stt-rt-v6`):** Authenticates via the `Authorization: Bearer` WebSocket header (without the deprecated JSON `api_key` field), automatically detects your project region (**US / EU / JP / IN**), and cleanly flushes final tokens via an empty text frame on Stop.
   - **Gemini Live** and **Deepgram Nova-3:** Full live streaming with graceful end-of-stream flushing on Stop. If a cloud provider fails mid-session, Studio automatically fails over to any other configured provider and finally to on-device TinyASR Local.
3. **Audio sources:** Choose **Microphone** or **Device audio** (MediaProjection playback capture; some apps block capture). Tap **Start transcription**, then **Stop transcription** — Studio waits briefly to flush the final words from the active recognizer before closing the session.

## Privacy and reliability

- When **TinyASR Local** is selected, 100% of audio capture and speech recognition runs on-device.
- When a cloud engine is selected, audio streams to that provider; additional configured providers or on-device TinyASR can take over after a failure. Gemini summary and AI speaker identification send transcript text only when explicitly requested.
- Android Keystore (AES-GCM) protects saved API keys. Transcript files are stored inside app-private storage (`.jsonl`), with clipboard copy and Markdown export.

## Development

- Build requirements: JDK 17, Gradle 8.10.2, Android SDK platform 35, and Build Tools 34.0.0.
- Set `ANDROID_HOME` and `JAVA_HOME`, then run `gradle testDebugUnitTest assembleDebug`.
- Output debug APK: `app/build/outputs/apk/debug/app-debug.apk`.
- The bundled arm64-v8a native bridge `app/src/main/jniLibs/arm64-v8a/libtinyasr_jni.so` is compiled from `app/src/main/cpp/tinyasr_jni.c` against TinyASR v11 (`cargo build --release --features c-api --target aarch64-linux-android`) with 16 KB ELF page alignment (`-Wl,-z,max-page-size=16384`).
- Bundled compressed models live in `app/src/main/assets/tinyasr/*.gzip` (`en.tzf.gzip`, `ar.tzf.gzip`, `tinylid.bin.gzip`, `silero_vad.onnx.gzip`) and unpack atomically into app-private storage on first use.
