#!/usr/bin/env python3
"""Check that an APK contains the native libraries that local LLM inference needs.

These are the JNI library, the libraries it links to, and every ggml CPU variant for
Android. The variants are read from the llama.cpp checkout, so a new version that adds
one is covered. Run it after, for example:

    ./gradlew assembleDebug -PenableNativeLlm=true
"""

import argparse
import re
import sys
import zipfile
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
VARIANTS_SOURCE = REPO_ROOT / "app/src/main/cpp/llama.cpp/ggml/src/CMakeLists.txt"
LIBRARY_DIR = "lib/arm64-v8a/"
LINKED = ["llama_classifier_jni", "llama", "ggml", "ggml-base", "c++_shared"]


def main():
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    parser.add_argument(
        "apk",
        nargs="?",
        type=Path,
        default=REPO_ROOT / "app/build/outputs/apk/debug/app-debug.apk",
        help="APK to check (default: the debug build)",
    )
    apk = parser.parse_args().apk

    if not VARIANTS_SOURCE.is_file():
        sys.exit(f"Error: {VARIANTS_SOURCE} not found. Get llama.cpp first.")
    variants = re.findall(r"ggml_add_cpu_backend_variant\((android_[\w.]+)", VARIANTS_SOURCE.read_text())
    if not variants:
        sys.exit(f"Error: no Android CPU variants found in {VARIANTS_SOURCE}.")
    if not apk.is_file():
        sys.exit(f"Error: {apk} not found. Build it first.")

    with zipfile.ZipFile(apk) as archive:
        packaged = {info.filename: info for info in archive.infolist()}

    failed = False
    for name in LINKED + [f"ggml-cpu-{variant}" for variant in variants]:
        path = f"{LIBRARY_DIR}lib{name}.so"
        info = packaged.get(path)
        if info is None:
            print(f"  missing: {path}")
            failed = True
        # Gradle stores libraries uncompressed exactly when Android will not extract them.
        elif info.compress_type == zipfile.ZIP_STORED:
            print(f"  not extracted at install time, so ggml cannot find it: {path}")
            failed = True
    if failed:
        sys.exit(f"Error: {apk.name} cannot run the local LLM on every ARM64 phone.")
    print(f"OK: {apk.name} contains the JNI library and all {len(variants)} CPU variants")


if __name__ == "__main__":
    main()
