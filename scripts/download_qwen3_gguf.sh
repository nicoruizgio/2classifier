#!/usr/bin/env bash
set -euo pipefail

# Helper script for researchers to:
# 1. Download an official Qwen3 GGUF model (default: Qwen/Qwen3-1.7B-GGUF Q8_0)
# 2. Optionally push the .gguf file to an Android device via adb for offline SAF import
# 3. Optionally check out the pinned llama.cpp commit in app/src/main/cpp/llama.cpp for ARM64 NDK/CMake builds

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUTPUT_DIR="${REPO_ROOT}/exported_llm"
HF_REPO="Qwen/Qwen3-1.7B-GGUF"
GGUF_FILE="Qwen3-1.7B-Q8_0.gguf"
# The only place that defines the llama.cpp version, for local builds and CI alike.
LLAMA_CPP_PIN="1e7cca681d74feb5306a33ad7a13779bc7e3fcbb"
LLAMA_CPP_URL="https://github.com/ggml-org/llama.cpp.git"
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
  --setup-llamacpp    Check out the pinned ggml-org/llama.cpp in app/src/main/cpp/llama.cpp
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
  # Set by git when it runs hooks; they would redirect the commands below.
  unset GIT_DIR GIT_WORK_TREE GIT_INDEX_FILE

  # Naming the git directory stops git from falling back to this repository
  # when llama.cpp has no usable .git of its own.
  llama_git() {
    git --git-dir="${LLAMA_DIR}/.git" --work-tree="${LLAMA_DIR}" "$@"
  }

  if [[ ! -e "${LLAMA_DIR}/.git" ]]; then
    if [[ -n "$(ls -A "${LLAMA_DIR}" 2>/dev/null)" ]]; then
      echo "Error: ${LLAMA_DIR} is not empty and is not a git checkout." >&2
      echo "Nothing was changed. Move or delete it, then run setup again." >&2
      exit 1
    fi
    git init --quiet "${LLAMA_DIR}"
  fi

  # Empty when nothing has been checked out yet.
  LLAMA_HEAD="$(llama_git rev-parse --quiet --verify HEAD || true)"

  LOCAL_CHANGES="$(llama_git status --porcelain --untracked-files=normal)"
  if [[ -n "${LOCAL_CHANGES}" && -z "${LLAMA_HEAD}" ]]; then
    echo "Error: ${LLAMA_DIR} has files but no commit checked out." >&2
    echo "An earlier setup was probably interrupted. Nothing was changed." >&2
    echo "Delete that directory, after moving out any files of your own, then run setup again." >&2
    exit 1
  fi
  if [[ -n "${LOCAL_CHANGES}" ]]; then
    echo "Error: llama.cpp has local changes in ${LLAMA_DIR}:" >&2
    echo "${LOCAL_CHANGES}" >&2
    echo "Nothing was changed. Commit, stash or remove them, then run setup again." >&2
    exit 1
  fi

  if [[ "${LLAMA_HEAD}" == "${LLAMA_CPP_PIN}" ]]; then
    echo "llama.cpp is already at the pinned commit ${LLAMA_CPP_PIN}"
  else
    if ! llama_git cat-file -e "${LLAMA_CPP_PIN}^{commit}" 2>/dev/null; then
      echo "Fetching llama.cpp ${LLAMA_CPP_PIN}..."
      # --depth would truncate the history of an existing full clone.
      if [[ -z "${LLAMA_HEAD}" || "$(llama_git rev-parse --is-shallow-repository)" == "true" ]]; then
        llama_git fetch --quiet --no-tags --depth 1 "${LLAMA_CPP_URL}" "${LLAMA_CPP_PIN}"
      else
        llama_git fetch --quiet --no-tags "${LLAMA_CPP_URL}" "${LLAMA_CPP_PIN}"
      fi
    fi

    if [[ -n "${LLAMA_HEAD}" ]]; then
      # Commits made on a detached HEAD would become unreachable: keep them on a branch.
      # Other refs do not count: dropping a stash, for example, would lose the commit.
      if [[ -z "$(llama_git for-each-ref --contains "${LLAMA_HEAD}" refs/heads refs/remotes refs/tags refs/setup)" ]]; then
        llama_git branch "before-setup-${LLAMA_HEAD:0:12}" "${LLAMA_HEAD}"
      fi
      echo "Moving llama.cpp from ${LLAMA_HEAD}"
      llama_git for-each-ref --contains "${LLAMA_HEAD}" --format='  still on branch %(refname:short)' refs/heads
    fi
    llama_git -c advice.detachedHead=false checkout --quiet --no-overwrite-ignore --detach "${LLAMA_CPP_PIN}"
    # Marks this commit as fetched by setup, so a later pin change needs no backup branch.
    llama_git update-ref refs/setup/pin "${LLAMA_CPP_PIN}"
    echo "llama.cpp is at the pinned commit ${LLAMA_CPP_PIN}"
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
