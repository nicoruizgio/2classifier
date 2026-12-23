# Coding standards

Judgement calls to check at review, which no tool in this repo detects.

- **Native handle teardown is synchronised with in-flight native calls.** Freeing a handle waits for, or excludes, any native call still using it, including on cancellation.
- **A Room schema bump tests every earlier upgrade path.** Each older version migrates to the new one in a test, not only the version just before it.
- **Starting a new Evaluation Run clears a pinned run selection**, so the screen follows the new **Evaluation Run**.
- **Model and binary downloads default to the official publisher.** An exception needs the maintainer's approval, linked or quoted in the PR.
