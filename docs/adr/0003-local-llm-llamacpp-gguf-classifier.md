# On-device llama.cpp with GGUF models for local LLM classification

We will run local LLM classification strictly on-device using `llama.cpp` (via Android NDK/JNI) with GGUF-quantized models—recommending 4-bit **Qwen3** (e.g., `Qwen3-1.7B` `Q4_K_M`) as the default—loaded from local device storage outside the APK with zero `INTERNET` permission. Because the researcher classifies multilingual Instagram **Content Units** using short **Classification Prompts** and strict discrete output codes (e.g., `1`, `2`), `llama.cpp` provides GBNF grammar-constrained decoding to enforce valid codes, KV-cache prompt-prefix reuse to keep batch prefill fast, and broad compatibility across mid-range ARM64 Android devices without waiting on proprietary model conversions.

## Considered Options

- **Google LiteRT-LM (`.litertlm`)**: Rejected as the primary runtime because its model catalog is limited to pre-converted `.litertlm` bundles, mid-range Android devices often fall back from GPU/NPU delegates to CPU, and it lacks flexible GBNF grammar constraints for arbitrary researcher-defined output codes.
- **Remote LLM API**: Rejected because sending captured Instagram text off-device violates the local-first, zero-network-permission privacy model established in ADR-0001.
- **Bundling a GGUF model in the APK**: Rejected because a ~1–2 GB model makes APK builds/installs impractical and prevents researchers from swapping models on-device.

## Consequences

- Requires maintaining a native Android NDK/CMake build (or JNI wrapper) for `llama.cpp` targeting ARM64 Android devices.
- Researchers import `.gguf` files via Android's local file picker (SAF), preserving zero `INTERNET` permission in `AndroidManifest.xml`.
- Qwen3 models include a thinking mode (`<think>...</think>`) that must be disabled for single-token classification latency; grammar-constrained decoding guarantees syntactically valid class codes when inference succeeds.
