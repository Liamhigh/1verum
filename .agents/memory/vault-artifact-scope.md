---
name: Vault artifact scope
description: Which artifacts the Android Evidence Vault should surface and how to treat working files.
---

The user-facing Android vault should group each scan as a case bundle and surface only:
sealed evidence, findings JSON, the forensic report PDF, seal certificates, and OpenTimestamps
proofs (`.ots`). Keep working files and original evidence available internally; do not delete
them just to simplify the vault screen.

**Why:** The user asked for these five artifacts to make the vault easier to understand, without
asking to remove underlying files needed for provenance or recovery.

**How to apply:** Filter and group the vault's UI projection while preserving stored files.
When a report PDF is missing, show the missing state and offer a retry from the saved report.
