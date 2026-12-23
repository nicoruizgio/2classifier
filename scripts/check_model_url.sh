#!/usr/bin/env bash
set -euo pipefail

# Check that the default model URL of download_qwen3_gguf.sh resolves, without
# downloading the model. Arguments are passed on to that script, for example
# --file FILENAME to check another file.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
URL="$("${SCRIPT_DIR}/download_qwen3_gguf.sh" "$@" --print-url)"

echo "Checking ${URL}"

# --head requests headers only. Without --fail, curl treats a 404 as a completed
# request, so --retry-all-errors retries network errors and transient statuses
# (408, 429, 5xx) but not a missing file.
if ! RESULT="$(curl --head --location --silent --show-error --output /dev/null \
  --connect-timeout 10 --max-time 30 \
  --retry 5 --retry-all-errors --retry-max-time 120 \
  --write-out '%{http_code} %{size_download}' "${URL}")"; then
  echo "Error: could not reach the model URL after retries: ${URL}" >&2
  exit 1
fi

read -r STATUS BODY_BYTES <<<"${RESULT}"
if [[ "${STATUS}" != "200" ]]; then
  echo "Error: the model URL returned HTTP ${STATUS}: ${URL}" >&2
  exit 1
fi

echo "OK: HTTP ${STATUS}, ${BODY_BYTES} body bytes downloaded"
