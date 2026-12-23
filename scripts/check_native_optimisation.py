#!/usr/bin/env python3
"""Check that a native build compiled llama.cpp with -O3 and NDEBUG.

Reads the compile commands that the last Gradle native build of a variant
used, so run it after, for example:

    ./gradlew assembleDebug -PenableNativeLlm=true
"""

import argparse
import json
import re
import shlex
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
# Where CMake puts the object files of llama.cpp, inside the build directory. Selecting by
# object covers the generated unity sources, which are not in the llama.cpp checkout.
OBJECT_DIR = "llama.cpp/"
# Each must appear in the compile commands, or the check would pass on nothing.
REQUIRED = {"ggml": "llama.cpp/ggml/", "llama": "llama.cpp/src/"}


def problems_in(args):
    """What is wrong with one compile command. The last flag of a kind wins, as in clang."""
    levels = [arg for arg in args if re.fullmatch(r"-O(\w*)", arg)]
    ndebug = [arg for arg in args if re.fullmatch(r"-[DU]NDEBUG(=.*)?", arg)]
    problems = []
    if not levels:
        problems.append("no -O flag")
    elif levels[-1] != "-O3":
        problems.append(f"{levels[-1]} instead of -O3")
    if not ndebug or ndebug[-1].startswith("-U"):
        problems.append("NDEBUG not defined")
    return problems


def main():
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    parser.add_argument("variant", nargs="?", default="debug", help="build variant (default: debug)")
    variant = parser.parse_args().variant

    # The Android Gradle Plugin links the current configuration of each variant here.
    # The build directories beside it can also hold older configurations.
    found = sorted((REPO_ROOT / "app/.cxx/tools" / variant).glob("*/compile_commands.json"))
    if not found:
        sys.exit(f"Error: no compile commands for the {variant} variant. Run the native build first.")

    failed = False
    for path in found:
        entries = json.loads(path.read_text())
        print(f"Checking {path.relative_to(REPO_ROOT)}")
        commands = {}
        for entry in entries:
            args = shlex.split(entry["command"])
            target = args[args.index("-o") + 1]
            if target.startswith(OBJECT_DIR):
                commands[target] = args

        for library, directory in REQUIRED.items():
            if not any(target.startswith(directory) for target in commands):
                print(f"Error: no {library} objects in the compile commands.")
                failed = True

        bad = {target: problems for target, args in commands.items() if (problems := problems_in(args))}
        for target, problems in bad.items():
            print(f"  {target}: {', '.join(problems)}")
        if bad:
            print(f"Error: {len(bad)} of {len(commands)} llama.cpp objects lack full optimisation.")
            failed = True
        elif commands:
            print(f"OK: {len(commands)} llama.cpp objects compiled with -O3 and NDEBUG")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
