# TODO

Items 1 and 2 finish the classification refactor started in PR #40. Items 3 and 4 are likely bugs, found by reading the code and not reproduced yet. Item 5 lists the other ideas from the architecture review of 2026-12-23.

## 1. Move Evaluation Datasets onto `ClassificationRuns` (phase 2)

Do this one first. Phase 1 (PR #40) built the shared module and moved **Sessions** onto it. **Evaluation Datasets** still have their own runner, worker and scheduler, with the old behaviour:

- When Android stops a long evaluation, the restarted job begins again from the first unit as a new **Evaluation Run** and leaves a `CANCELLED` one behind. A long local LLM evaluation could keep restarting without ever finishing.
- After such a stop, the dataset shows as `CANCELLED` until the model has reloaded and the new run starts.

**Agreed design:**

- Create the Evaluation Run when it is requested, not when its worker starts. Its labels or **Classification Prompt** are fixed from then on. Queued runs appear in the run list, including those cancelled before they start.
- Follow the same rules as Sessions: only a cancel or a newer run on the same dataset cancels a run, progress is always kept, and an interrupted run resumes unless the model file name changed.
- Record the `.onnx` file name on ONNX runs. They store "ONNX" today.
- Keep the dataset's own copy of the status, updated together with the run, so no database migration is needed.
- Keep Session and Evaluation Run results in separate tables (ADR-0002).

**Steps:**

- Add an Evaluation Run adapter for `ClassificationRunStore`, covering both CSV and Session-backed datasets.
- Reduce `EvaluationClassificationWorker` to a thin shell, as `SessionClassificationWorker` is. Decide what happens to jobs queued by the previous version, which have no run ID.
- Have `EvaluationDatasetDetailViewModel` and `EvaluationDatasetsViewModel` call `ClassificationRuns` directly.
- Delete `EvaluationClassificationRunner`, `EvaluationWorkScheduler`, `ActiveWork`, and the run-writing functions in `EvaluationDatasetRepository`.

**Tests:** add Evaluation Datasets as a second `TargetKind` in `ClassificationRunsTest`. Remove the tests it replaces, including those from PR #39 that expect a restart to create a new run.

## 2. Keep long classification jobs running

**Problem:** Android normally stops a background job after about 10 minutes, and neither worker asks to run longer (there is no `setForeground` call). A Session run now resumes after a stop, but with gaps between restarts. Evaluation Runs will do the same after item 1.

**To reproduce:** run a local LLM classification that takes more than 10 minutes on a device, and check that it stops and resumes.

**Possible fix:** run the workers as foreground work with a progress notification. This needs a foreground service type and permission, and newer Android versions limit some types. Easier after item 1, because it can then be built once.

## 3. Session CSV export leaves out local LLM predictions

**Problem:** `SessionCsvExporter` reads only ONNX scores (`getLatestScoresForSession` and `getLatestScoresForAllSessions`). If a **Session** was last classified with the local LLM, its `predicted_labels` and `scores` columns are blank, although the Session screen shows the predictions.

**To reproduce:** classify a Session with the local LLM, export it as CSV, and check `predicted_labels`.

**Possible fix:** also read the latest run's local LLM predictions. `getLatestLlmPredictionsForSession` and `getLatestLlmPredictionsForAllSessions` already exist in `SessionClassificationRepository` but nothing calls them. Decide what `scores` should contain for a local LLM run, which has no probabilities.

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
- **Test prompts through the real classification path.** `LocalLlmSetupViewModel.runAdHocTest` repeats the steps in `LocalLlmBatchClassifier` instead of calling it, and skips its truncation. Small.
- **Share one model file store (speculative).** `LocalModelStore` and `LocalLlmModelStore` duplicate the import code. They rarely change.
