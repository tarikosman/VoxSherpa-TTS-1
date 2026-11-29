# VoxSherpa-TTS — Agent Guidelines

Offline Android Text-to-Speech app powered by `sherpa-onnx` (Piper/VITS, Kokoro, and MMS models).

## Environment & Tooling

This workspace runs in a **sandboxed Linux environment**:

- **Network & Android SDK**: Network access is disabled by default inside the sandbox, and the Android SDK referenced in `local.properties` may not be mounted. Do not assume `./gradlew` or `adb` will succeed without verifying first.
- **Available Tool Managers**:
  - **SDKMAN!** (`~/.sdkman`): Manages JDKs. The project compiles with **Java 11** (`sourceCompatibility` / `targetCompatibility` = `JavaVersion.VERSION_11`).
  - **uv**: Preferred Python runner and package/script tool (`uv run python ...`).
  - **nvm** (`~/.nvm`): Manages Node.js / npm (useful for docs/site tooling).
- **Non-persistent Shells**: Each command runs in a fresh shell session; source SDKMAN/nvm explicitly when switching tool versions, or invoke binaries directly.

## Repository Layout

- `app/src/main/java/com/CodeBySonu/VoxSherpa/`
  - **TTS Engines**: `VoiceEngine.java` (Piper/VITS & MMS), `KokoroEngine.java` (Kokoro multi-lang), `Sonic.java` (pitch/speed DSP).
  - **Pure-Java Helpers** (preferred home for testable logic): `AudioEmotionHelper.java`, `ModelStorageHelper.java`, `MmsCatalog.java`, `KokoroVoiceHelper.java`, `PiperVoiceHelper.java`, `AudioHelper.java`, `TextImportHelper.java`.
  - **UI Activities & Fragments**: `MainActivity.java`, `GenerateFragmentActivity.java`, `ModelsFragmentActivity.java`, `LibraryFragmentActivity.java`, `SettingFragmentActivity.java`, `TtssettingsActivity.java`.
  - **System TTS & Media**: `system/VoxSherpaTtsService.java`, `system/TtsLocaleHelper.java`, `system/TtsDefaultHelper.java`, `system/VoxMediaService.java`, `system/VoxMediaController.java`.
- `app/src/main/assets/`: Bundled `espeak-ng-data.zip`, `tts_frontend.zip`, and `languages-supported.json` (MMS catalog).
- `app/src/test/java/com/CodeBySonu/VoxSherpa/`: JUnit 4 JVM unit tests (`AudioEmotionHelperTest`, `ModelStorageHelperTest`, `VoiceEngineTest`, `MmsCatalogTest`).

## Build & Test Commands

### Standard Gradle (when Android SDK is available)

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

### Sandboxed JVM Unit Tests (when Android SDK is unavailable)

When `./gradlew` cannot resolve `sdk.dir`, compile and run pure-Java code and JUnit 4 tests directly with `javac --release 11` against the cached Gradle wrapper JUnit/Hamcrest jars and precompiled debug classes (`app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes`):

```bash
javac --release 11 -cp "$APP_CLASSES:$JUNIT_JAR:$HAMCREST_JAR" -d "$OUT_DIR" <sources>
java -cp "$OUT_DIR:$APP_CLASSES:$TEST_CLASSES:$GSON_JAR:$JUNIT_JAR:$HAMCREST_JAR" \
  org.junit.runner.JUnitCore com.CodeBySonu.VoxSherpa.<TestClass>
```

Write temporary compiled test outputs to a scratch directory (not inside the repository tree).

## Engineering & Coding Conventions

- **Java 11 Compatibility**: Avoid Java 12+ language/library features (e.g., `String.formatted`, `List.toList()`, switch expressions, `record`).
- **Design for JVM Testability**: Keep text processing, catalog/storage logic, validation, and audio framing in pure-Java static helpers or injectable interfaces decoupled from Android `Context`/UI and native `sherpa-onnx` JNI calls so every fix can be covered by a fast JVM unit test.
- **Keep UI Changes Minimal**: Prefer putting logic in helper/engine classes rather than `*Activity.java` / `*Fragment.java` (note also `CONTRIBUTING.md` restricts upstream PRs from modifying Activities, Fragments, or `app/build.gradle`).
- **Native Engine Thread Safety**: In `VoiceEngine` and `KokoroEngine`, guard all native `OfflineTts` calls and `release()` with `nativeLock` to prevent use-after-free crashes, and check `cancelRequested` promptly.
- **TTS & PCM Audio Invariants**:
  - PCM output is 16-bit signed little-endian mono; all buffers and inserted silence arrays must have an even byte length.
  - Preserve punctuation on text chunks sent to Piper/VITS/Kokoro, avoid splitting inside abbreviations or numbers (e.g., `U.S.`, `Dr.`, `3.14`, `1,000`), and never split mid-sentence punctuation into tiny fragments that destabilize VITS duration prediction.
- **Clean Working Tree**: Do not commit untracked scratch files (`temp/`), local SDK path changes (`local.properties`), or secrets (`app/src/main/res/values/secrets.xml`).
