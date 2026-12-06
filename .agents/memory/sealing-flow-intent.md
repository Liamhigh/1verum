---
name: Simple document sealing
description: User's intended Android sealing workflow, multi-PDF bundle provenance, and rules for previously sealed sources.
---

The user wants Android to be as simple as the website: "just seal the document
or seal the document with a forensic report." They objected to the separate
starting scan flow and to the forensic option under sealing only returning a
sealed document.

**Why:** The user said the app was "trying to do too much" and the same intended
operation behaved differently depending on where they started.

**How to apply:** Treat analysis as the explicit optional addition to sealing,
not as another primary journey. Preserve available GPS capture and saved
evidence; do not interpret simplification as permission to remove legal chat,
delete case history, or add website-style cloud uploads.

## Already-sealed documents (user rule, 2026-12-06)
A previously sealed document must never be sealed again: verify it is the
original, then produce a forensic report. New documents are sealed, and the
report must reference the sealed document(s). The user's stated aim: "this stops
back dating".

**How to apply:** "Verified original" means an exact byte match to a vault
sealed PDF or a passing VO-SEAL2 self-integrity check. Files that merely carry
seal traces (combined bundles, re-saved or edited copies, legacy seals) are new
documents; seal them and cite the earlier seal IDs without claiming they cover
the new file. Report time is always the analysis time, never the seal time.

## Multi-PDF evidence bundles
When the user selects multiple PDFs for sealing and forensic analysis, merge them
in selection order into one new PDF, seal that bundle once, and analyse the bundle
as one evidence document. Preserve each original PDF unchanged and record its
SHA-512 plus its physical page range in the bundle. Reports must identify the
bundle hash as the analysed source and map cited bundle pages back to each source
PDF. Earlier component seals or signatures apply only to those original PDFs,
not to the merged bundle. Validate that inputs are real PDFs by content; a
timestamp proof or other sidecar is not a PDF even if named with a `.pdf` suffix.

**Why:** The user wants one scan/report across selected documents without losing
source-level chain-of-custody or making earlier seals appear to attest the bundle.

**How to apply:** Keep bundle composition and page offsets with the linked vault
record and include them in report provenance. Do not alter or replace the source
files, and never classify the composite bundle as a verified original component.
