# Live Session references with shared ground truth and dataset-owned scores for Evaluation Datasets

A **Session**-backed **Evaluation Dataset** references its selected **Sessions** live rather than copying their **Content Units** into standalone rows, shares ground-truth labels on the underlying **Content Units**, and stores its own dataset-scoped classifier scores. This prevents researchers from having to re-label the same **Content Units** when combining **Sessions** into overlapping **Evaluation Datasets** (such as an individual **Session** and an "All Sessions" benchmark), while keeping evaluation runs with different candidate labels or models isolated from classification scores on the Sessions tab.

## Considered Options

- **Frozen snapshot (copying Content Units into `evaluation_units`)**: Rejected because labeling a **Content Unit** in one **Evaluation Dataset** would not carry over to another **Evaluation Dataset** containing the same **Session**, forcing duplicate manual labeling.
- **Sharing live Session classification scores directly**: Rejected because re-running classification with new candidate labels or a swapped model in the Evaluate tab would overwrite ad-hoc scores on the Sessions tab and prevent comparing multiple runs over the same **Sessions**.
- **Dynamic "All Sessions" mode that auto-includes future Sessions**: Rejected because newly captured **Sessions** would silently alter existing benchmark metrics; instead, **Session** membership is explicit at creation and editable later.

## Consequences

- Deleting a **Session**-backed **Evaluation Dataset** removes the dataset and its evaluation scores while preserving the underlying **Sessions** and their shared ground-truth labels.
- Deleting a **Session** removes its **Content Units** from any referencing **Evaluation Dataset**; if all referenced **Sessions** are deleted, the **Evaluation Dataset** remains visible with zero units until edited or deleted.
- Metrics evaluate only **Content Units** that have both a ground-truth label (positive or explicit negative) and a dataset-scoped classifier score, excluding unlabeled or unscored units.
