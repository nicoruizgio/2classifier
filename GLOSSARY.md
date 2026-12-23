# Instagram Content Classifier

An academic research tool for capturing text content encountered while browsing Instagram and classifying it under researcher-defined schemes.

## Language

**Session**:
A continuous period during which Instagram is in the foreground on the device, starting immediately when Instagram opens or enters the foreground and ending immediately when it closes or moves to the background (no grace period).
_Avoid_: Visit, run, capture window

**Content Unit**:
A single piece of text encountered on Instagram during a **Session**—either a **Feed Post**, a **Reel**, or a **Comment**—deduplicated within that **Session** and updated in place if truncated text is later expanded.
_Avoid_: Item, entry, node, record

**Feed Post**:
A **Content Unit** representing the caption text of a post in the Instagram feed, including sponsored posts.
_Avoid_: Post description

**Reel**:
A **Content Unit** representing the caption text of an Instagram Reel.
_Avoid_: Reel description, video caption

**Comment**:
A standalone **Content Unit** representing a single user comment or reply on Instagram, tracked without parent linkage to its **Feed Post** or **Reel**.
_Avoid_: Reply, thread

**Evaluation Dataset**:
A named collection of text units—either imported from an externally labeled CSV or assembled from one or more **Sessions**—used on the Evaluate tab to label ground truth and benchmark classifier performance (TP, FP, TN, FN, precision, recall, and F1).
_Avoid_: Test set, CSV, ground truth file

**Classification Prompt**:
A reusable researcher-defined configuration for local LLM classification, consisting of prompt instructions and a mutually exclusive mapping of class labels to output codes (for example, `political: 1, non-political: 2`).
_Avoid_: Codebook, prompt template, prompt profile

**Decision Model**:
A local LLM, such as d1-2B, that classifies by scoring every class of a **Classification Prompt**, giving a **Class Probability** for each.
_Avoid_: Scoring model, classifier model

**Generative Model**:
A local LLM, such as Qwen3, that classifies by writing an output code of a **Classification Prompt**. It gives no **Class Probabilities**.
_Avoid_: Chat model, text model

**Class Probability**:
The probability a **Decision Model** gives to one class for one text.
_Avoid_: Confidence, certainty

**Classification Run**:
A single execution of a classifier (either ONNX zero-shot or local LLM with a **Classification Prompt**) over the units of a **Session** or an **Evaluation Dataset**. It exists from the moment the researcher requests it, and its classifier configuration is fixed from then on.
_Avoid_: Job, classification job, session run

**Evaluation Run**:
A **Classification Run** against an **Evaluation Dataset**, storing its own predictions so multiple runs can be compared without overwriting one another.
_Avoid_: Benchmark attempt, score snapshot
