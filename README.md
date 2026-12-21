# LiveBilingual Studio

Android 10+ live captions for English and Egyptian Arabic. Studio installs alongside the original LiveBilingual app with its own local history and keys. Its application ID is `com.livebilingual.studio`.

## First session

1. Choose **Preview bilingual captions** to see a short mixed-script example without capturing audio. Tap **Larger text** to adjust the live transcript.
2. Choose **Set up transcription**. Enter a Gemini, Soniox or Deepgram key. Testing a key contacts the provider. Saving it returns to the studio without opening the microphone.
3. Select **Microphone** or **Device audio**. Tap **Start transcription** and grant Android's capture permissions. Some apps block playback capture.
4. Tap **Stop transcription**. Read the result or tap **New session** to pick another source. The history icon opens the library. Search checks session titles, preview text, speaker names and saved summaries.

## Privacy and reliability

Live transcription streams audio to a configured external provider. Additional configured providers can take over after a failure. Add only providers you want to receive audio. Gemini summary and speaker analysis send transcript content when requested. Provider availability, fees and language support vary.

Android Keystore protects provider keys. Transcript files are ordinary text inside app-private storage. Copy and export move content outside that storage. Uninstalling Studio deletes its local history and keys. Export important sessions first.

## Development

Use JDK 17, Gradle 8.9 or 8.10.2, Android platform 35 and Build Tools 34.0.0. Set ANDROID_HOME and JAVA_HOME, then run `gradle testDebugUnitTest assembleDebug`. The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`.

The Studio workflow uploads a debug artifact. It has read-only repository permissions and leaves GitHub Releases untouched. Keep a stable signing key for any future distribution. Debug APKs from different runners can have different signatures.

## Device checks

- Test the sample in both text sizes and both themes. Check Arabic punctuation, scrolling and back navigation.
- Check that cancelling setup or a capture prompt leaves the microphone idle.
- With an authorized test key, speak in both languages. Check live text, final words after stop, speaker edits, overlay lock and notification stop.
- Reopen the library, search for a speaker, cancel deletion, export Markdown and verify the file. Try device audio using permitted playback.
