#!/usr/bin/env python3
"""Compare the app's d1-2B probabilities with llama.cpp's own server. Standard library only.

  d1_reference.py --server path/to/llama-server --model path/to/d1-2B-Q4_0.gguf [app/build/d1-decisions.json]

LocalLlmDecisionIntegrationTest writes the input file. Build the server from the pinned llama.cpp commit and
link the app's native library to that same build: another CPU build or a GPU can differ by almost 0.01.
Exits with 1 if a predicted class differs or a probability differs by more than --tolerance.
"""
import argparse
import json
import pathlib
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request


def ask(url, case, text):
    """One `choice` question, as the app asks it. The server writes the prompt from the model's template."""
    question = {
        "type": "choice",
        "instructions": case["instructions"].strip().replace("{{text}}", "the text above"),
        "criteria": {label.strip(): None for label in case["labels"]},
    }
    body = json.dumps({"state": text, "questions": {"q": question}}).encode()
    request = urllib.request.Request(url + "/v1/systemone", body, {"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=300) as response:
        answer = json.load(response)["answers"]["q"]["probabilities"]
    return [answer[label.strip()] for label in case["labels"]]


def wait_until_ready(url, process):
    for _ in range(600):
        if process.poll() is not None:
            break
        try:
            with urllib.request.urlopen(url + "/health", timeout=2):
                return
        except (urllib.error.URLError, OSError):
            time.sleep(0.2)
    raise SystemExit("llama-server did not become ready. Run it by hand to see why.")


def compare(cases, url, tolerance):
    print("| Case | Texts | Same class | Largest difference |\n|---|---|---|---|")
    failed = False
    for case in cases:
        if len(case["texts"]) != len(case["probabilities"]):
            raise SystemExit(f"{case['name']}: a text has no probabilities")
        same, worst = 0, 0.0
        for text, app in zip(case["texts"], case["probabilities"]):
            server = ask(url, case, text)
            same += app.index(max(app)) == server.index(max(server))
            worst = max([worst] + [abs(a - b) for a, b in zip(app, server)])
        print(f"| {case['name']} | {len(case['texts'])} | {same} | {worst:.6f} |")
        failed = failed or same < len(case["texts"]) or worst > tolerance
    return failed


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("decisions", nargs="?", default="app/build/d1-decisions.json")
    parser.add_argument("--server", required=True)
    parser.add_argument("--model", required=True)
    parser.add_argument("--tolerance", type=float, default=0.01)
    args = parser.parse_args()

    cases = json.loads(pathlib.Path(args.decisions).read_text("utf-8"))["cases"]
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = str(s.getsockname()[1])
    command = [args.server, "-m", args.model, "--host", "127.0.0.1", "--port", port,
               "-c", "2048", "-b", "2048", "-ub", "2048", "-np", "1", "--device", "none", "-ngl", "0"]
    process = subprocess.Popen(command, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        url = f"http://127.0.0.1:{port}"
        wait_until_ready(url, process)
        failed = compare(cases, url, args.tolerance)
    finally:
        process.terminate()
        process.wait()
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
