#!/usr/bin/env python3
"""Export and INT8-quantize a Hugging Face NLI model to ONNX for on-device Android inference.

Default model: MoritzLaurer/mDeBERTa-v3-base-mnli-xnli

Outputs in --output-dir:
  - model_quantized.onnx : INT8 dynamically quantized ONNX model (single file)
  - spm.model            : SentencePiece Unigram model file
  - model_config.json    : Metadata (label indices, special token IDs, max_length)
"""

from __future__ import annotations

import argparse
import json
import math
import shutil
import sys
import tempfile
from pathlib import Path
from typing import Any, Dict, List, Sequence, Tuple

DEFAULT_MODEL_ID = "MoritzLaurer/mDeBERTa-v3-base-mnli-xnli"
DEFAULT_OUTPUT_DIR = Path("exported_model")
DEFAULT_HYPOTHESIS_TEMPLATE = "This example is {}."


def resolve_nli_label_ids(id2label: Dict[int, str]) -> Tuple[int, int, int]:
    """Resolve (entailment_id, neutral_id, contradiction_id) from Hugging Face config."""
    normalized = {int(k): v.strip().lower() for k, v in id2label.items()}
    entailment_id = next((k for k, v in normalized.items() if "entail" in v), None)
    neutral_id = next((k for k, v in normalized.items() if "neutral" in v), None)
    contradiction_id = next((k for k, v in normalized.items() if "contra" in v), None)

    if entailment_id is None or contradiction_id is None:
        raise ValueError(
            f"Could not resolve entailment/contradiction IDs from id2label={id2label}"
        )
    if neutral_id is None:
        remaining = [k for k in normalized if k not in (entailment_id, contradiction_id)]
        neutral_id = remaining[0] if remaining else 1
    return entailment_id, neutral_id, contradiction_id


def locate_sentencepiece_model(model_id: str, revision: str | None) -> Path:
    """Download or locate the SentencePiece .model file from the Hugging Face repo."""
    from huggingface_hub import hf_hub_download

    candidates = ("spm.model", "sentencepiece.bpe.model")
    last_error: Exception | None = None
    for filename in candidates:
        try:
            downloaded = hf_hub_download(
                repo_id=model_id,
                filename=filename,
                revision=revision,
            )
            return Path(downloaded)
        except Exception as exc:  # noqa: BLE001
            last_error = exc
    raise FileNotFoundError(
        f"Could not find any of {candidates} in {model_id}. Last error: {last_error}"
    )


def entailment_probability(
    logits: Sequence[float],
    entailment_id: int,
    contradiction_id: int,
) -> float:
    """Compute multi-label zero-shot entailment probability (2-way softmax vs contradiction)."""
    e_logit = float(logits[entailment_id])
    c_logit = float(logits[contradiction_id])
    diff = c_logit - e_logit
    if diff > 80.0:
        return 0.0
    if diff < -80.0:
        return 1.0
    return 1.0 / (1.0 + math.exp(diff))


def run_verification(
    onnx_path: Path,
    tokenizer: Any,
    entailment_id: int,
    contradiction_id: int,
    max_length: int,
) -> None:
    """Run multilingual sanity checks on the quantized ONNX model."""
    import numpy as np
    import onnxruntime as ort

    print("\nRunning multilingual verification on quantized ONNX model...")
    session = ort.InferenceSession(str(onnx_path), providers=["CPUExecutionProvider"])

    examples: List[Tuple[str, str, bool]] = [
        (
            "The parliament voted today on a new tax reform bill proposed by the prime minister.",
            "politics",
            True,
        ),
        (
            "I baked a chocolate cake with strawberries for my sister's birthday.",
            "politics",
            False,
        ),
        (
            "El congreso aprobó la nueva reforma electoral tras un intenso debate entre los partidos políticos.",
            "politics",
            True,
        ),
        (
            "Fuimos a la playa el domingo y vimos un atardecer increíble con amigos.",
            "politics",
            False,
        ),
    ]

    for text, label, expect_high in examples:
        hypothesis = DEFAULT_HYPOTHESIS_TEMPLATE.format(label)
        encoded = tokenizer(
            text,
            hypothesis,
            return_tensors="np",
            truncation=True,
            max_length=max_length,
        )
        outputs = session.run(
            None,
            {
                "input_ids": encoded["input_ids"].astype(np.int64),
                "attention_mask": encoded["attention_mask"].astype(np.int64),
            },
        )
        prob = entailment_probability(outputs[0][0], entailment_id, contradiction_id)
        tag = "HIGH" if expect_high else "LOW "
        print(f"  [{tag}] P({label}) = {prob:.4f} | {text}")


def export_model(
    model_id: str,
    output_dir: Path,
    opset: int,
    max_length: int,
    weight_type: str,
    quantize_scope: str,
    revision: str | None,
    keep_fp32: bool,
    skip_verify: bool,
) -> None:
    import torch
    from onnxruntime.quantization import QuantType, quantize_dynamic
    from transformers import AutoConfig, AutoModelForSequenceClassification, AutoTokenizer

    class SequenceClassificationWrapper(torch.nn.Module):
        """Exports only (input_ids, attention_mask) -> logits for clean mobile inference."""

        def __init__(self, inner: torch.nn.Module) -> None:
            super().__init__()
            self.inner = inner

        def forward(self, input_ids: torch.Tensor, attention_mask: torch.Tensor) -> torch.Tensor:
            outputs = self.inner(input_ids=input_ids, attention_mask=attention_mask)
            return outputs.logits

    output_dir.mkdir(parents=True, exist_ok=True)
    quantized_path = output_dir / "model_quantized.onnx"
    spm_dest_path = output_dir / "spm.model"
    config_dest_path = output_dir / "model_config.json"

    print(f"Loading model and tokenizer: {model_id}")
    hf_config = AutoConfig.from_pretrained(model_id, revision=revision)
    tokenizer = AutoTokenizer.from_pretrained(model_id, revision=revision, use_fast=False)
    model = AutoModelForSequenceClassification.from_pretrained(model_id, revision=revision)
    model.eval()

    entailment_id, neutral_id, contradiction_id = resolve_nli_label_ids(hf_config.id2label)
    print(
        f"Resolved NLI label IDs: entailment={entailment_id}, "
        f"neutral={neutral_id}, contradiction={contradiction_id}"
    )

    spm_source = locate_sentencepiece_model(model_id, revision)
    shutil.copy2(spm_source, spm_dest_path)
    print(f"Copied SentencePiece tokenizer to {spm_dest_path}")

    wrapper = SequenceClassificationWrapper(model)
    dummy = tokenizer(
        "The government announced a new policy.",
        DEFAULT_HYPOTHESIS_TEMPLATE.format("politics"),
        return_tensors="pt",
        truncation=True,
        max_length=max_length,
    )

    with tempfile.TemporaryDirectory() as tmp_dir:
        fp32_path = (
            output_dir / "model_fp32.onnx"
            if keep_fp32
            else Path(tmp_dir) / "model_fp32.onnx"
        )

        print(f"Exporting FP32 ONNX graph (opset {opset}) to {fp32_path}...")
        with torch.no_grad():
            export_kwargs = {
                "input_names": ["input_ids", "attention_mask"],
                "output_names": ["logits"],
                "dynamic_axes": {
                    "input_ids": {0: "batch_size", 1: "sequence_length"},
                    "attention_mask": {0: "batch_size", 1: "sequence_length"},
                    "logits": {0: "batch_size"},
                },
                "opset_version": opset,
                "do_constant_folding": True,
            }
            # PyTorch 2.6+ defaults to dynamo=True; use legacy exporter for reliable
            # DeBERTa-v2 dynamic sequence length support when available.
            try:
                torch.onnx.export(
                    wrapper,
                    (dummy["input_ids"], dummy["attention_mask"]),
                    str(fp32_path),
                    dynamo=False,
                    **export_kwargs,
                )
            except TypeError:
                torch.onnx.export(
                    wrapper,
                    (dummy["input_ids"], dummy["attention_mask"]),
                    str(fp32_path),
                    **export_kwargs,
                )

        quant_type = QuantType.QUInt8 if weight_type == "quint8" else QuantType.QInt8
        op_types = ["Gather"] if quantize_scope == "embeddings" else None
        print(
            f"Applying dynamic INT8 quantization ({weight_type}, scope={quantize_scope}) "
            f"-> {quantized_path}..."
        )
        quantize_dynamic(
            model_input=str(fp32_path),
            model_output=str(quantized_path),
            weight_type=quant_type,
            op_types_to_quantize=op_types,
        )

    metadata = {
        "model_id": model_id,
        "opset": opset,
        "quantization": f"{weight_type}:{quantize_scope}",
        "max_length": max_length,
        "entailment_id": entailment_id,
        "neutral_id": neutral_id,
        "contradiction_id": contradiction_id,
        "cls_token_id": tokenizer.cls_token_id,
        "sep_token_id": tokenizer.sep_token_id,
        "pad_token_id": tokenizer.pad_token_id,
        "unk_token_id": tokenizer.unk_token_id,
        "default_hypothesis_template": DEFAULT_HYPOTHESIS_TEMPLATE,
    }
    config_dest_path.write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
    print(f"Wrote model metadata to {config_dest_path}")

    size_mb = quantized_path.stat().st_size / (1024 * 1024)
    print(f"\nExport complete! Quantized model size: {size_mb:.1f} MB")
    print(f"Artifacts ready in: {output_dir.resolve()}")

    if not skip_verify:
        run_verification(
            onnx_path=quantized_path,
            tokenizer=tokenizer,
            entailment_id=entailment_id,
            contradiction_id=contradiction_id,
            max_length=max_length,
        )


def parse_args(argv: List[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Export and INT8-quantize mDeBERTa-v3 NLI model to ONNX for Android."
    )
    parser.add_argument(
        "--model-id",
        default=DEFAULT_MODEL_ID,
        help=f"Hugging Face model ID (default: {DEFAULT_MODEL_ID})",
    )
    parser.add_argument(
        "--output-dir",
        type=Path,
        default=DEFAULT_OUTPUT_DIR,
        help=f"Directory to write ONNX + SentencePiece artifacts (default: {DEFAULT_OUTPUT_DIR})",
    )
    parser.add_argument(
        "--opset",
        type=int,
        default=14,
        help="ONNX opset version (default: 14)",
    )
    parser.add_argument(
        "--max-length",
        type=int,
        default=512,
        help="Maximum sequence length in tokens (default: 512)",
    )
    parser.add_argument(
        "--weight-type",
        choices=("quint8", "qint8"),
        default="quint8",
        help="Dynamic quantization weight type (default: quint8, optimal for ARM64 mobile CPUs)",
    )
    parser.add_argument(
        "--quantize-scope",
        choices=("embeddings", "all"),
        default="embeddings",
        help=(
            "Operators to INT8-quantize. 'embeddings' (default) quantizes the 250k-token Gather "
            "embedding table (~513 MB, preserves FP32 accuracy on mDeBERTa-v3 disentangled attention); "
            "'all' also quantizes MatMul/Gemm (~323 MB, smaller but lower accuracy on DeBERTa-v3)."
        ),
    )
    parser.add_argument(
        "--revision",
        default=None,
        help="Optional Hugging Face git revision / commit hash for strict reproducibility",
    )
    parser.add_argument(
        "--keep-fp32",
        action="store_true",
        help="Keep the intermediate model_fp32.onnx file in output-dir",
    )
    parser.add_argument(
        "--skip-verify",
        action="store_true",
        help="Skip the post-export multilingual ONNX verification check",
    )
    return parser.parse_args(argv)


def main(argv: List[str] | None = None) -> int:
    args = parse_args(sys.argv[1:] if argv is None else argv)
    export_model(
        model_id=args.model_id,
        output_dir=args.output_dir,
        opset=args.opset,
        max_length=args.max_length,
        weight_type=args.weight_type,
        quantize_scope=args.quantize_scope,
        revision=args.revision,
        keep_fp32=args.keep_fp32,
        skip_verify=args.skip_verify,
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
