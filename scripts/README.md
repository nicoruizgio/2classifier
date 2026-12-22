# On-Device Model Export (`mDeBERTa-v3` ONNX INT8)

This directory contains the reproducible export script that downloads `MoritzLaurer/mDeBERTa-v3-base-mnli-xnli`, exports it to ONNX, applies dynamic INT8 quantization, and packages the SentencePiece tokenizer for strictly offline inference on Android.

## Prerequisites

- Python 3.9+
- ~3 GB free disk space (for PyTorch download + temporary FP32 export; final quantized model is ~280 MB)

## Setup & Export

```bash
python3 -m venv .venv
source .venv/bin/activate
pip install -r scripts/requirements.txt

python3 scripts/export_model.py --output-dir exported_model
```

### Generated Artifacts

| File | Purpose |
| --- | --- |
| `exported_model/model_quantized.onnx` | INT8 quantized ONNX model (~513 MB with `--quantize-scope embeddings` default preserving FP32 DeBERTa-v3 accuracy; ~323 MB with `--quantize-scope all`) |
| `exported_model/spm.model` | SentencePiece Unigram tokenizer model |
| `exported_model/model_config.json` | Optional metadata (NLI label indices, special token IDs, max sequence length) |

## Loading Artifacts into the Android App

Model files are intentionally kept **outside the APK** (see [ADR-0001](../docs/adr/0001-on-device-onnx-mdeberta-classifier.md)).

### Option 1: System File Picker (Recommended)

1. Copy `model_quantized.onnx` and `spm.model` (and optionally `model_config.json`) to your phone's `Downloads` folder (via USB, `adb push`, or AirDrop/Nearby Share).
2. Open the **Model** tab in the app.
3. Tap **Import ONNX Model** and **Import Tokenizer (`spm.model`)** to import them into the app's local model directory.

### Option 2: Direct `adb push` to App Storage

```bash
adb push exported_model/model_quantized.onnx /sdcard/Download/
adb push exported_model/spm.model /sdcard/Download/
```

Then pick both files from the **Model** tab in the app, or push directly into the app's external files directory if your device allows it:

```bash
adb shell mkdir -p /sdcard/Android/data/com.screen.classifier/files/models
adb push exported_model/model_quantized.onnx /sdcard/Android/data/com.screen.classifier/files/models/
adb push exported_model/spm.model /sdcard/Android/data/com.screen.classifier/files/models/
```

## Swapping Models

To export a different NLI model (for example `MoritzLaurer/multilingual-MiniLMv2-L6-mnli-xnli`):

```bash
python3 scripts/export_model.py \
  --model-id MoritzLaurer/multilingual-MiniLMv2-L6-mnli-xnli \
  --output-dir exported_minilm
```

## Running the Real-Model JVM Integration Test

Once `exported_model/model_quantized.onnx` and `exported_model/spm.model` exist locally, run:

```bash
CLASSIFIER_MODEL_DIR="$(pwd)/exported_model" ./gradlew testDebugUnitTest --tests "*OnnxZeroShotClassifierIntegrationTest*"
```
