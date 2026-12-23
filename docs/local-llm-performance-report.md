# Local LLM speed and model choice

2026-12-23. Measured on a Pixel 10 (Tensor G5, Android 16) with the pinned `llama.cpp` commit. No app code was changed.

## Summary

1. **The slowness is mostly a build problem, not the model.** The debug build compiles `llama.cpp` with no compiler optimisation and without the phone's fast AI instructions. The same model on the same phone runs about 110–145 times faster at reading prompts when built correctly.
2. **In the background it can get slow again.** Android then limits the app to 3 cores, but the app always starts 6 threads.
3. **The current model is also a poor classifier for this task.** With the prompt saved in the app, Qwen3-1.7B found 3% of the political texts in a labelled test set.
4. **Recommendation:** fix the build first. Then switch to **Gemma 4 E2B** (the easier change), or to **d1-2B** (faster, smaller and more accurate here, but needs new native code and has a more restrictive licence).

| | Time for the 21 captured posts |
|---|---|
| Today (debug build) | about 8 min (estimated; the 4 posts finished in the app took 44–95 s each) |
| Same model, build fixed | **5.9 s** |
| Gemma 4 E2B, build fixed | 8.9 s |
| d1-2B, build fixed | 4.6 s |

Times exclude loading the model (2–10 s).

## Part 1: What makes it slow

### 1. `llama.cpp` is compiled without optimisation (critical)

`docs/agents/build.md` and `docs/local-llm-setup.md` say to build with `assembleDebug`. Gradle then sets `CMAKE_BUILD_TYPE=Debug`, and the compile commands in `app/.cxx/Debug` show `-g` with no `-O` flag. The `-O3` in `app/src/main/cpp/CMakeLists.txt` applies only to the small JNI wrapper, not to `llama.cpp`, which does all the work.

### 2. The phone's fast instructions are not used (critical)

No CPU architecture is set, so the code targets the oldest 64-bit ARM chips. The Tensor G5 supports `dotprod` and `i8mm`, which exist to speed up quantized models. A release build alone does not fix this.

Qwen3-1.7B Q8_0, 6 threads:

| Build | Reading the prompt (tokens/s) | Generating (tokens/s) |
|---|---|---|
| Debug (today) | 1.8 | 1.2 |
| Release | 75 | 15.5 |
| Release + `dotprod` | 225 | 16.2 |
| Release + `dotprod` + `i8mm` | **251–264** | 15.9–16.8 |
| Release + automatic CPU detection | 200 | 16.7 |

Classification is almost all prompt reading, so the first column matters most.

**Fix:** optimise `llama.cpp` in debug builds too, by adding this before `add_subdirectory` in `CMakeLists.txt`:

```cmake
set(CMAKE_C_FLAGS_DEBUG "${CMAKE_C_FLAGS_DEBUG} -O3 -DNDEBUG")
set(CMAKE_CXX_FLAGS_DEBUG "${CMAKE_CXX_FLAGS_DEBUG} -O3 -DNDEBUG")
```

Then choose how to enable the CPU instructions:

| Option | Trade-off |
|---|---|
| `GGML_CPU_ARM_ARCH=armv8.2-a+dotprod+i8mm+fp16` | Fastest and one line, but crashes on phones without `i8mm`. Fine if every study phone is recent. |
| `GGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16` | Nearly as fast. Still crashes on the oldest phones that `minSdk 26` allows. |
| `GGML_BACKEND_DL=ON`, `GGML_CPU_ALL_VARIANTS=ON`, `BUILD_SHARED_LIBS=ON` | Picks the right code at run time, so it is safe everywhere. Needs the extra libraries packaged in the APK and loaded at start-up. |

The `-O3` lines plus the `dotprod` option were checked on a copy of the app's CMake file: a Debug configuration built the JNI library with the right flags. The speeds come from standalone `llama.cpp` builds on the phone, not from a rebuilt APK.

### 3. Too many threads in the background (high)

`LlamaCppEngine.defaultThreadCount()` returns 6 on this phone. On screen that is the best value. Off screen, Android allows background apps only cores 0–2, and 6 threads on 3 cores get in each other's way:

| Qwen3-1.7B, build fixed | Prompt (tokens/s) | Generating (tokens/s) |
|---|---|---|
| All cores, 6 threads | 264 | 16.8 |
| Background cores, 3 threads | 55 | 12.2 |
| Background cores, 6 threads | 30 | **0.35** |

These limits were reproduced by pinning the test program to cores 0–2.

**Fix:** set the thread count from the cores the process may use now (`sched_getaffinity`), before each post. Running the worker as foreground work (`TODO.md` item 2) should also allow more cores.

### 4. One wasted step per post (small)

After the model outputs the code, `nativeGenerate` runs the model once more only to learn that the answer is finished. This costs about 60 ms of the roughly 280 ms per post. **Fix:** stop as soon as the output equals one of the codes and no longer code starts with it.

### What is already fine

- The shared start of the prompt is reused between posts.
- Output is limited to valid codes, and Qwen's thinking mode is off.
- The context size and batch size are reasonable.
- The model stays loaded between posts.

## Part 2: Is Qwen3-1.7B the best option?

No.

### How models were compared

- **Speed:** the 21 posts captured on the phone, with the `i8mm` build.
- **Accuracy:** the SIB-200 test set, 204 texts in each of English, Spanish and German, with 30 per language labelled "politics". F1 combines missed political texts and false alarms; 1.0 is perfect. Values are averages over the three languages.
- **"Your prompt"** is the one saved in the app, with codes `1` and `0`. **"Word codes"** uses a prompt that defines politics, and the codes `political` and `non-political`.

| Model | File | F1, your prompt | F1, word codes | 21 posts, all cores | 21 posts, background cores |
|---|---|---|---|---|---|
| **d1-2B** Q4_0 | 1.05 GB | **0.94** (yes/no question) | 0.92 (choice question) | **4.6 s** | 20.2 s |
| **Gemma 4 E2B** QAT Q4_0 | 3.35 GB | **0.85** | **0.89** | 8.9 s | 29.8 s |
| Qwen3.5-0.8B Q4_0 | 0.51 GB | 0.52 | 0.83 | 9.8 s | 28.8 s |
| d1-omni-600M Q8_0 | 0.41 GB | 0.87 (yes/no question) | 0.72 (choice question) | not timed | not timed |
| mDeBERTa (ONNX, already in the app) | 0.54 GB | 0.71 | – | 4.2 s including loading | not timed |
| Qwen3-1.7B Q4_0 | 1.06 GB | 0.46 | 0.68 | 5.8 s | not timed |
| **Qwen3-1.7B Q8_0 (current)** | 1.83 GB | **0.07** | 0.61 | 5.9 s | 18.6 s |
| Qwen3.5-2B Q4_0 | 1.21 GB | 0.45 | 0.42 | 15.0 s | not timed |
| LFM3-1.7B QAD Q4_0 | 1.05 GB | 0.26 | 0.04 | not timed | not timed |
| LFM2.5-1.2B QAD Q4_0 | 0.70 GB | 0.29 | 0.26 | not timed | not timed |
| Qwen3-0.6B Q8_0 | 0.64 GB | 0.26 | not tested | not timed | not timed |

Phone times use word codes, except Qwen3-1.7B Q8_0 (`1`/`0`) and d1-2B (yes/no question). The d1 models use their own question formats, so "your prompt" means the same question, not the same text; the choice question did not include the definition of politics. mDeBERTa used the hypothesis "This text is about politics." and a 0.5 threshold.

### Gemma for phones

Google publishes [Gemma 4 E2B](https://huggingface.co/google/gemma-4-E2B-it-qat-q4_0-gguf), made for phones and trained to keep its quality at 4 bits. It is a good fit:

- It scored well with your existing prompt and in all three languages, so it depends less on prompt wording.
- It comes from the official publisher under Apache 2.0, which keeps the provenance rule in ADR-0003.
- The pinned `llama.cpp` runs it.

Its costs are a 3.35 GB file and about 3.7–4.7 GB of peak memory (part of which Android can reclaim). That is acceptable on a 12 GB phone but risky on phones with 6 GB or less.

**It needs one app change.** `ClassificationPromptRenderer` always writes Qwen's chat format. Gemma still answers in that format, but F1 with your prompt drops from 0.85 to 0.66. The format should follow the model.

Google's own runtime, LiteRT-LM, reports [3,808 tokens/s for prompts on a Galaxy S26 Ultra GPU](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm). No Pixel figures are published there. With the build fixed, changing runtime is not worth it yet.

### d1-2B, a model built for classification

[local-](https://huggingface.co/LiquidAI/d1-2B) does not generate text. It reads the text and returns a probability for each class. It was the most accurate and the fastest here, and probabilities would also fill the gap noted in `TODO.md` item 3.

- **More work:** the app's current generation code cannot use it. The logic is in `llama.cpp`'s server (`tools/server/server-decision.cpp`) and would have to be ported to the JNI layer.
- **Licence:** LFM Open License v1.0. Research use is allowed, but commercial use is limited to organisations with under $10M annual revenue. Check it with your institution.

### Other options

- **Qwen3.5 and LFM models** store state that cannot be partly rewound. `nativeGenerate` ignores the failure that `llama.cpp` reports in that case, so from reading the code they are likely to fail or give wrong answers from the second post on. This was not tested in the app. Do not import them before that is fixed.
- **Gemini Nano**, built into Pixel phones, [works only while the app is on screen and has usage quotas](https://developers.google.com/ml-kit/genai). It does not suit background batches.

## Recommended plan

1. **Fix the build** (issues 1 and 2). This is the change that matters most.
2. **Set threads from the available cores** (issue 3).
3. **Use word codes** such as `political` / `non-political` in Classification Prompts and say what counts as political. This needs no code change and raised the current model from 0.07 to 0.61.
4. **Switch the default to Gemma 4 E2B**, with a chat format per model, and update ADR-0003.
5. **Try d1-2B** if Gemma's size is a problem or you want probabilities.
6. **Label 100–200 of your own posts** in an Evaluation Dataset before settling on a model.

## Limits of these results

- SIB-200 contains encyclopedia and news sentences, not Instagram captions, and only politics was tested. It is public, so any model may have seen it in training.
- With 30 political texts per language, small F1 differences mean little. The gap between the top models and the current one is far larger than that.
- Accuracy was measured on a Mac. The phone gave the same answers on the 21 posts for Qwen3-1.7B Q8_0 and Q4_0, but one or two differed for some other models.
- Speeds are short runs on a cool phone. Long batches may slow down as it heats up.
- The "about 8 min" figure is calculated from the measured debug speed.
