# TODO

Updated 2026-12-23, after the foreground work prototype for #57.

## Plan

The open work, in the recommended order. Details are in the linked issues and in the numbered items below. The item numbers are not the order: issues refer to them, so they stay as they are.

1. **Done: prototype for #57 on a Pixel 10.** Foreground work meets the target: 21 texts take 15 to 16 s off screen, and about 33 to 39 s later in a long run with the phone locked. Results and open points are [on #57](https://github.com/nicoruizgio/2classifier/issues/57#issuecomment-8008346892). The code is on the branch `prototype/57-foreground-work`, not for main.
2. **Item 3: Session CSV export.** Sessions classified with the local LLM export blank labels, which affects study data. This is next.
3. **#58: emoji reach Qwen3 and other generative models in the wrong encoding.** A small fix. Do it before comparing models on Instagram captions.
4. **Item 1: move Evaluation Datasets onto `ClassificationRuns`.** The largest task. Do it before the full fix for #57 and before #59, so each is built only once.
5. **#57 and item 2: run classification as foreground work.** Then repeat the background check and post the result on #53. The target is under 40 s for 21 texts. Include a long run with the phone locked, where the margin is small.
6. **#54: make d1-2B the default model.** Blocked by #53. Afterwards, close the spec, #42.
7. **#59 and item 4.** #59: replacing the ONNX model during a run can mix two models.
8. **Item 5: other refactoring ideas.** Optional. Each needs its design agreed first.

**For the maintainer, before step 6:** label some of your own captured posts and evaluate d1-2B on them. The accuracy in `docs/local-llm-performance-report.md` was measured on encyclopedia and news sentences, not on Instagram captions.

Items 3 and 4 and #59 are likely bugs, found by reading the code and not reproduced yet.

### Testing on a phone

- The Pixel 10 used for #53 has the `d1_speed_test_21` Evaluation Dataset (21 texts written for the test) and d1-2B imported. Results so far are on #53: 8.2 to 8.4 s on screen, 107 s off screen.
- Build with `-PenableNativeLlm=true` (see `docs/agents/build.md`) and install with `adb install -r`, which keeps the app's data. `adb` is in the SDK's `platform-tools`.
- Do not force-stop the app if you can avoid it: Android then turns off its accessibility service, which must be turned on again by hand before capturing a Session.
- Do not sample `/proc` heavily or poll the database during an off-screen run. The app has only 3 cores there, so this can distort the times.
- The database from before PR #56 (version 10) is in the app's private storage, in `backup_before_d1/`. Delete it once it is no longer needed.

## 1. Move Evaluation Datasets onto `ClassificationRuns` (phase 2)

Phase 1 (PR #40) built the shared module and moved **Sessions** onto it. **Evaluation Datasets** still have their own runner, worker and scheduler, with the old behaviour:

- When Android stops a long evaluation, the restarted job begins again from the first unit as a new **Evaluation Run** and leaves a `CANCELLED` one behind. A long local LLM evaluation could keep restarting without ever finishing.
- After such a stop, the dataset shows as `CANCELLED` until the model has reloaded and the new run starts.

**Agreed design:**

- Create the Evaluation Run when it is requested, not when its worker starts. Its labels or **Classification Prompt** are fixed from then on. Queued runs appear in the run list, including those cancelled before they start.
- Follow the same rules as Sessions: only a cancel or a newer run on the same dataset cancels a run, progress is always kept, and an interrupted run resumes unless the model changed. Since PR #56, `ClassificationRuns` checks this by file name and, for local LLMs, by import time.
- Record the `.onnx` file name on ONNX runs. They store "ONNX" today.
- Keep the dataset's own copy of the status, updated together with the run, so no database migration is needed.
- Keep Session and Evaluation Run results in separate tables (ADR-0002).

**Steps:**

- Add an Evaluation Run adapter for `ClassificationRunStore`, covering both CSV and Session-backed datasets.
- Reduce `EvaluationClassificationWorker` to a thin shell, as `SessionClassificationWorker` is. Decide what happens to jobs queued by the previous version, which have no run ID.
- Keep what PR #56 added to the Evaluation path: a run fails if its local LLM file is replaced or removed, and a Classification Prompt with more than 26 classes fails on d1-2B.
- Have `EvaluationDatasetDetailViewModel` and `EvaluationDatasetsViewModel` call `ClassificationRuns` directly.
- Delete `EvaluationClassificationRunner`, `EvaluationWorkScheduler`, `ActiveWork`, and the run-writing functions in `EvaluationDatasetRepository`.

**Tests:** add Evaluation Datasets as a second `TargetKind` in `ClassificationRunsTest`. Remove the tests it replaces, including those from PR #39 that expect a restart to create a new run.

## 2. Keep long classification jobs running

Issue #57 covers this together with the slow background speed.

**Problem:** Android normally stops a background job after about 10 minutes, and neither worker asks to run longer (there is no `setForeground` call). A Session run now resumes after a stop, but with gaps between restarts. Evaluation Runs will do the same after item 1.

Local LLM runs are also about 13 times slower off screen, because Android keeps the cores at low clock speeds (measured on #53).

**To reproduce:** run a local LLM classification that takes more than 10 minutes on a device, and check that it stops and resumes.

**Fix:** run the workers as foreground work with a progress notification. The prototype for #57 showed that this works: a run of almost 12 minutes was not stopped. Do it after item 1, so it is built once.

**To handle:**

- A job that Android restarts while the app is off screen is not allowed to become foreground work again (`ForegroundServiceStartNotAllowedException`). It continues at the slow background speed.
- The prototype used the `specialUse` service type, because `dataSync` has a daily time limit on Android 15 and later. Google Play asks for a justification for `specialUse`.

## 3. Session CSV export leaves out local LLM predictions

**Problem:** `SessionCsvExporter` reads only ONNX scores (`getLatestScoresForSession` and `getLatestScoresForAllSessions`). If a **Session** was last classified with the local LLM, its `predicted_labels` and `scores` columns are blank, although the Session screen shows the predictions.

**To reproduce:** classify a Session with the local LLM, export it as CSV, and check `predicted_labels`.

**Possible fix:** also read the latest run's local LLM predictions. `getLatestLlmPredictionsForSession` and `getLatestLlmPredictionsForAllSessions` already exist in `SessionClassificationRepository` but nothing calls them.

**Suggested content of `scores`, to confirm before starting:** the `classProbabilities` for d1-2B, and blank for generative models, which have none.

**Tests:** export a Session classified by the local LLM without passing `metadataByUnitId`. No current test does this.

## 4. Starting a run from the dataset list keeps an old pinned run

**Problem:** `CODING_STANDARDS.md` says that starting a new **Evaluation Run** clears a pinned run selection. `EvaluationDatasetDetailViewModel` does this for runs started on the detail screen, but `EvaluationDatasetsViewModel` cannot reach that selection. The detail view model probably outlives the screen, because `MainActivity` keys it by dataset, so the old pin would still be there on return.

**To reproduce:** pin a run on the detail screen, go back, start a run from the dataset list, reopen the dataset, and check which run is shown.

**Possible fix:** clear the pin in the detail view model when a newer run appears, wherever it was started.

## 5. Other ideas from the architecture review

In rough order of value. Each needs its design agreed first.

- **Give Evaluation Run results one home (strong).** `EvaluationDatasetDetailViewModel` and `EvaluationCsvExporter` each load, join and filter a run's results, for CSV and Session-backed datasets and for both classifiers. One module should do it, so that the screen and the export cannot disagree. No difference in the numbers was found today.
- **Interpret Session results in one place (strong).** The same idea for the Session screen and `SessionCsvExporter`. It would also fix item 3.
- **Let the Evaluation Run own its status.** The dataset keeps a copy of its latest run's status, count and error, and `hasStatusOf` guesses whether they match. Read them from the newest run instead. Needs a Room migration, and item 1 first.
- **Start classifications from one module.** Three view models each check that a model is ready, pick the Classification Prompt and name the model, and their error messages have drifted apart.
- **Share one model file store (speculative).** `LocalModelStore` and `LocalLlmModelStore` duplicate the import code. They rarely change.
