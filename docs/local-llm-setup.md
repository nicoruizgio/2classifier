# Local LLM (`llama.cpp` + GGUF) Setup Guide

The Instagram Content Classifier runs local LLM inference strictly on-device via `llama.cpp` (Android NDK/JNI) with zero `INTERNET` permission in `AndroidManifest.xml` (see [ADR-0003](adr/0003-local-llm-llamacpp-gguf-classifier.md)).

## 1. Obtaining a Qwen3 `.gguf` Model

The default download from the official `Qwen` Hugging Face repo is **`Qwen3-1.7B` (`Q8_0`, ~1.83 GB)**, which offers strong multilingual accuracy (English, Spanish, etc.) and runs directly from the upstream `Qwen/Qwen3-1.7B-GGUF` release. (You can also pass `--repo` / `--file` to use a smaller 4-bit `Q4_K_M` quant if you need a smaller footprint.)

Use the helper script to download it on your computer:

```bash
./scripts/download_qwen3_gguf.sh
```

To download and push directly to a connected Android device's `Downloads` folder:

```bash
./scripts/download_qwen3_gguf.sh --push-adb
```

### Importing into the Android App (Offline SAF)

1. Copy the `.gguf` file to your Android device's `Downloads` folder (via USB, `--push-adb`, or AirDrop/Nearby Share).
2. Open the app and go to **Model** -> **Local LLM**.
3. On the **Local GGUF Model** card, tap **Import** (or **Replace** if a model is already imported) and pick the `.gguf` file using Android's system file picker (SAF).
   - The app copies the model into its local external storage (`Android/data/com.screen.classifier/files/llm_models/`), replacing any previously imported `.gguf` file.
   - No network permission is ever requested or used.

## 2. Building the Native ARM64 `llama.cpp` JNI Library

JVM unit tests (`./gradlew testDebugUnitTest`) run without Android NDK or CMake installed. To build the native `libllama_classifier_jni.so` library for ARM64 Android APKs:

1. Install **NDK 28.2.13676358** and **CMake 3.22.1**, the versions CI uses, via Android Studio SDK Manager (or `sdkmanager "ndk;28.2.13676358" "cmake;3.22.1"`). They are set in `gradle.properties`.
2. Check out the pinned `llama.cpp` commit in `app/src/main/cpp/llama.cpp`:

   ```bash
   ./scripts/download_qwen3_gguf.sh --setup-llamacpp --skip-download
   ```

   Run it again whenever the pin changes: it moves an existing checkout to the pinned commit. If the checkout has local changes, it stops and leaves them alone.

3. Build the APK (Gradle automatically enables `externalNativeBuild` when `app/src/main/cpp/llama.cpp` and those NDK and CMake versions are present, or you can force it explicitly):

   ```bash
   ./gradlew assembleDebug -PenableNativeLlm=true
   ```

   The APK contains one CPU library for each set of ARM CPU features. When it loads a model, the app picks the fastest one the phone supports, so the same APK works on older ARM64 phones. Android extracts these libraries at install time, so the installed app takes more space than the APK.

## 3. Running the Opt-In Real-Model Integration Test

`LocalLlmIntegrationTest` mirrors `OnnxZeroShotClassifierIntegrationTest` and skips cleanly when no `.gguf` model or native library is present.

Build the native library for your computer first. This needs the `llama.cpp` checkout and CMake from section 2, a C++ compiler, and a JDK (`JAVA_HOME`). Set `cmake_bin` to your Android SDK's CMake directory:

```bash
cmake_bin="$HOME/Library/Android/sdk/cmake/3.22.1/bin"
"$cmake_bin/cmake" -G Ninja -DCMAKE_MAKE_PROGRAM="$cmake_bin/ninja" \
  -S app/src/main/cpp -B app/build/host-native
"$cmake_bin/cmake" --build app/build/host-native
```

Then run the test. Keep the CPU libraries in the same directory as `libllama_classifier_jni`, where it looks for them:

```bash
LOCAL_LLM_NATIVE_LIB_DIR="$(pwd)/app/build/host-native/bin" \
LOCAL_LLM_GGUF_PATH="$(pwd)/exported_llm/Qwen3-1.7B-Q8_0.gguf" \
./gradlew testDebugUnitTest --tests "*LocalLlmIntegrationTest*"
```
