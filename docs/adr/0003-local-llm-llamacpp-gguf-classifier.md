# On-device llama.cpp with GGUF models for local LLM classification

We will run local LLM classification strictly on-device using `llama.cpp` (via Android NDK/JNI) with GGUF-quantized models—recommending the official **Qwen3** release `Qwen/Qwen3-1.7B-GGUF` `Q8_0` (`Qwen3-1.7B-Q8_0.gguf`, ~1.83 GB) as the default—loaded from local device storage outside the APK with zero `INTERNET` permission. Because the researcher classifies multilingual Instagram **Content Units** using short **Classification Prompts** and strict discrete output codes (e.g., `1`, `2`), `llama.cpp` provides GBNF grammar-constrained decoding to enforce valid codes, KV-cache prompt-prefix reuse to keep batch prefill fast, and broad compatibility across mid-range ARM64 Android devices without waiting on proprietary model conversions.

The default is `Q8_0` because it is the only GGUF quantization the official publisher (`Qwen` on Hugging Face) offers for this model. A 4-bit `Q4_K_M` file is smaller (~1.11 GB) but comes only from third-party publishers such as `unsloth`; we preferred provenance over the smaller download. Researchers can still import any other `.gguf` file, including a `Q4_K_M` one.

## Considered Options

- **Google LiteRT-LM (`.litertlm`)**: Rejected as the primary runtime because its model catalog is limited to pre-converted `.litertlm` bundles, mid-range Android devices often fall back from GPU/NPU delegates to CPU, and it lacks flexible GBNF grammar constraints for arbitrary researcher-defined output codes.
- **Remote LLM API**: Rejected because sending captured Instagram text off-device violates the local-first, zero-network-permission privacy model established in ADR-0001.
- **Third-party `Q4_K_M` build of `Qwen3-1.7B` as the default**: Rejected because it is not published by the model's authors. It remains an optional smaller alternative.
- **Bundling a GGUF model in the APK**: Rejected because a ~1–2 GB model makes APK builds/installs impractical and prevents researchers from swapping models on-device.

## Consequences

- Requires maintaining a native Android NDK/CMake build (or JNI wrapper) for `llama.cpp` targeting ARM64 Android devices.
- Researchers import `.gguf` files via Android's local file picker (SAF), preserving zero `INTERNET` permission in `AndroidManifest.xml`.
- Qwen3 models include a thinking mode (`<think>...</think>`) that must be disabled for single-token classification latency; grammar-constrained decoding guarantees syntactically valid class codes when inference succeeds.
