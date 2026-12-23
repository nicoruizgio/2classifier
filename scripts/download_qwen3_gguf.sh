#!/usr/bin/env bash
set -euo pipefail

# Helper script for researchers to:
# 1. Download an official Qwen3 GGUF model (default: Qwen/Qwen3-1.7B-GGUF Q8_0)
# 2. Optionally push the .gguf file to an Android device via adb for offline SAF import
# 3. Optionally clone llama.cpp into app/src/main/cpp/llama.cpp for ARM64 NDK/CMake builds

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUTPUT_DIR="${REPO_ROOT}/exported_llm"
HF_REPO="Qwen/Qwen3-1.7B-GGUF"
GGUF_FILE="Qwen3-1.7B-Q8_0.gguf"
PUSH_ADB=false
SETUP_LLAMACPP=false
SKIP_DOWNLOAD=false
PRINT_URL=false

usage() {
  cat <<EOF
Usage: $(basename "$0") [options]

Options:
  --output-dir DIR    Directory to save the .gguf file (default: exported_llm/)
  --repo HF_REPO      Hugging Face repository (default: ${HF_REPO})
  --file FILENAME     GGUF filename in the repository (default: ${GGUF_FILE})
  --push-adb          Push the downloaded .gguf file to /sdcard/Download/ via adb
  --setup-llamacpp    Clone ggml-org/llama.cpp into app/src/main/cpp/llama.cpp
  --skip-download     Skip downloading the .gguf file (useful with --setup-llamacpp)
  --print-url         Print the model download URL and exit without downloading
  -h, --help          Show this help message
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --output-dir)
      OUTPUT_DIR="$2"
      shift 2
      ;;
    --repo)
      HF_REPO="$2"
      shift 2
      ;;
    --file)
      GGUF_FILE="$2"
      shift 2
      ;;
    --push-adb)
      PUSH_ADB=true
      shift
      ;;
    --setup-llamacpp)
      SETUP_LLAMACPP=true
      shift
      ;;
    --skip-download)
      SKIP_DOWNLOAD=true
      shift
      ;;
    --print-url)
      PRINT_URL=true
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown option: $1" >&2
      usage
      exit 1
      ;;
  esac
done

DOWNLOAD_URL="https://huggingface.co/${HF_REPO}/resolve/main/${GGUF_FILE}?download=true"

if [[ "${PRINT_URL}" == "true" ]]; then
  echo "${DOWNLOAD_URL}"
  exit 0
fi

if [[ "${SETUP_LLAMACPP}" == "true" ]]; then
  LLAMA_DIR="${REPO_ROOT}/app/src/main/cpp/llama.cpp"
  if [[ -d "${LLAMA_DIR}/.git" ]]; then
    echo "llama.cpp already cloned at ${LLAMA_DIR}"
  else
    echo "Cloning llama.cpp into ${LLAMA_DIR}..."
    git clone --depth 1 https://github.com/ggml-org/llama.cpp.git "${LLAMA_DIR}"
  fi
fi

if [[ "${SKIP_DOWNLOAD}" == "false" ]]; then
  mkdir -p "${OUTPUT_DIR}"
  DEST_PATH="${OUTPUT_DIR}/${GGUF_FILE}"

  if [[ -f "${DEST_PATH}" ]]; then
    echo "Model already exists at ${DEST_PATH}"
  else
    echo "Downloading ${GGUF_FILE} from ${HF_REPO}..."
    if command -v curl >/dev/null 2>&1; then
      curl -fL --progress-bar -o "${DEST_PATH}.tmp" "${DOWNLOAD_URL}"
      mv "${DEST_PATH}.tmp" "${DEST_PATH}"
    elif command -v wget >/dev/null 2>&1; then
      wget -O "${DEST_PATH}.tmp" "${DOWNLOAD_URL}"
      mv "${DEST_PATH}.tmp" "${DEST_PATH}"
    else
      echo "Error: neither curl nor wget is installed." >&2
      exit 1
    fi
    echo "Saved GGUF model to ${DEST_PATH}"
  fi

  if [[ "${PUSH_ADB}" == "true" ]]; then
    ADB_BIN="$(command -v adb || true)"
    if [[ -z "${ADB_BIN}" && -x "${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb" ]]; then
      ADB_BIN="${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb"
    fi
    if [[ -z "${ADB_BIN}" ]]; then
      echo "Error: adb not found on PATH or in Android SDK platform-tools." >&2
      exit 1
    fi
    echo "Pushing ${GGUF_FILE} to /sdcard/Download/ via ${ADB_BIN}..."
    "${ADB_BIN}" push "${DEST_PATH}" "/sdcard/Download/${GGUF_FILE}"
    echo "Done. Open the app -> Model tab -> Local LLM -> Import and select ${GGUF_FILE} from Downloads."
  else
    echo ""
    echo "Next step: transfer ${DEST_PATH} to your Android device's Downloads folder"
    echo "(via USB, adb push, or file transfer), then import it offline from the app's Model -> Local LLM tab."
  fi
fi
