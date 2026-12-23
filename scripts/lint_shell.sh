#!/usr/bin/env bash
set -euo pipefail

# Run shellcheck on every shell script in the repo, found by extension or
# shebang so that new scripts are covered automatically. gradlew is left out:
# Gradle generates it, so findings there are not ours to fix.

cd "$(dirname "${BASH_SOURCE[0]}")/.."

SCRIPTS=()
while IFS= read -r -d '' FILE; do
  [[ -f "${FILE}" && "${FILE}" != "gradlew" ]] || continue
  if [[ "${FILE}" =~ \.(sh|bash)$ ]] ||
    LC_ALL=C sed -n '1p;q' "${FILE}" | LC_ALL=C grep -aqE '^#!.*[/ ](ba|da|k)?sh([[:space:]]|$)'; then
    SCRIPTS+=("./${FILE}")
  fi
done < <(git ls-files -z --cached --others --exclude-standard)

if [[ ${#SCRIPTS[@]} -eq 0 ]]; then
  echo "Error: no shell scripts found to check." >&2
  exit 1
fi

printf 'Checking %s\n' "${SCRIPTS[@]}"
shellcheck "${SCRIPTS[@]}"
