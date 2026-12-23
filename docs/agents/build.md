# Building and testing

Run every command from the root of your checkout or worktree.

## Before the first Gradle run

- **Worktree**: `local.properties` is gitignored, so a new worktree lacks the Android SDK path. Copy it from the main checkout:

  ```bash
  cp "$(git worktree list --porcelain | sed -n '1s/^worktree //p')/local.properties" .
  ```

- **Sandbox**: run Gradle outside the agent sandbox. It takes lock files under `~/.gradle`, which the sandbox blocks.

## Unit tests

```bash
./gradlew testDebugUnitTest
```

These run on the JVM and never compile the C++ code, so a pass says nothing about the native build.

Static analysis, which checks for swallowed coroutine cancellation: `./gradlew :detekt-rules:test :app:detektDebug`.

## Native build

Prerequisites:

- The Android NDK and CMake: see [Building the Native ARM64 JNI Library](../local-llm-setup.md#2-building-the-native-arm64-llamacpp-jni-library).
- `llama.cpp`, which is gitignored, so each worktree needs its own copy. The setup script owns which version is used:

  ```bash
  ./scripts/download_qwen3_gguf.sh --setup-llamacpp --skip-download
  ```

Build:

```bash
./gradlew assembleDebug -PenableNativeLlm=true
```

Keep the `-PenableNativeLlm=true` flag: without it, Gradle leaves the native library out when a prerequisite is missing, and the build still succeeds. It warns if the NDK or CMake is missing, but not if `llama.cpp` is.

Then check that `llama.cpp` was compiled with full optimisation, as CI does:

```bash
./scripts/check_native_optimisation.py
```

## Done for native changes

A change is native when it touches `app/src/main/cpp/`, the `llama.cpp` version, the Kotlin `external` declarations, or the native build configuration. It is done when the ticket report and the PR both state one of:

- `native build: passed`, after the native build command above succeeded on the final code
- `native build: NOT RUN`, with the reason
