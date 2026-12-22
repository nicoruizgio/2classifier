# On-device ONNX Runtime with mDeBERTa-v3 for zero-shot classification

We will run zero-shot multi-label classification strictly on-device using ONNX Runtime Mobile with an INT8-quantized `MoritzLaurer/mDeBERTa-v3-base-mnli-xnli` model (and its SentencePiece tokenizer) loaded from local device storage outside the APK. Because this is a local-first academic research tool handling multilingual Instagram content, keeping inference fully offline preserves participant/researcher privacy, guarantees reproducibility via a local export script (`scripts/export_model.py`), and avoids bloating the APK while allowing model swaps without rebuilding.

## Considered Options

- **Remote API (Hugging Face Inference / LLM API)**: Rejected because sending captured social media text to third-party servers violates the local-first research requirement and introduces external cost/availability dependencies.
- **Bundling the model inside the APK**: Rejected because a ~280 MB quantized model bloats build/install times and prevents swapping models (e.g., `multilingual-MiniLMv2-L6-mnli-xnli`) at runtime.
- **Smaller model first (`multilingual-MiniLMv2-L6-mnli-xnli`)**: Deferred in favor of starting with `mDeBERTa-v3-base-mnli-xnli` for higher multilingual NLI accuracy, while keeping the loader generic enough to swap models via local storage.

## Consequences

- Classification runs on-demand in a background worker (`WorkManager`) rather than live during scrolling, to avoid UI jank and battery drain.
- Raw probability scores are persisted per `(Content Unit, Label)` so threshold adjustments recompute metrics instantaneously without re-running ONNX inference.
- Requires a SentencePiece tokenizer implementation compatible with Android/Kotlin alongside ONNX Runtime Mobile.
