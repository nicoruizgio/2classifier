# Instagram Content Classifier

An academic research tool for capturing text content encountered while browsing Instagram and classifying it for political content.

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
