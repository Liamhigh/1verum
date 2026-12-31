# Hybrid Protocol v2 Constitutional AI Report Pipeline

## Status

- **System**: Verum Omnis Constitutional Forensic Platform
- **Governing method document**: **Hybrid Protocol v2** (23 December 2026, seal `VO-AD96C92E8278`, file SHA-512 `ad96c92e8278e799bccbefec1a00895aafd7ea107f1d6feac6feb9b6fa8516bacaf2ce6e64f09899600892dccc2668c694be97806ed0d85debefb42e2f6c8033`). It expressly replaces Hybrid Protocol v1 (`VO-6AB34363A676`) as the governing method document.
- **Updated**: 2026-12-24
- **Implementation**: `engine/ai/ConstitutionalExtractionEngine.kt`, `engine/ai/GemmaConstitutionalAiModel.kt`, `engine/ai/SourceStructuralInspector.kt`, `engine/ForensicService.kt`, `engine/ReportGenerator.kt`, `engine/G3ReviewPass.kt`

Hybrid Protocol v2's settled position: **the AI is the contradiction engine; the forensic engine is the confirmation engine.** Under Constitution v8.0 (SHA-512 `1170e37a9bd30530658774f6e4150ad4cff0d3146fca3cc89341c9a6d5d41880de053d1db2dfffd1d9da370ca34eeeee8a58f910436e52232b133db5daa05f9e`), AI intelligence reads the human-collected, human-sealed bundle and explains what the documents mean (the paralegal function). The deterministic engine checks source presence — byte-for-byte anchor relocation, quote hashes, arithmetic and temporal checks — and never adjudicates meaning.

Constitutional Court record honesty (§01, §10): the 528-page sealed file and 111 contradictions in CCT237/20 & CCT19/20 were acknowledged by the Registrar on 9 July 2026 and held 75 days (order 22 September 2026); the application was **dismissed on standing only, merits untouched**. The platform never states or implies that any court endorsed, validated, or approved the platform, the Constitution, or the method.

## Two mandatory gates (§03)

1. **Anti-hallucination gate (Gate A)** — every quotation, date, figure and page reference is relocated byte-for-byte in the sealed source. Cross-page rule (§07): if a quotation is absent from the cited page but occurs **exactly once on another page of the same sealed document**, the finding is **kept** and relocated there with `matchMethod = EXACT_OTHER_PAGE`, `citedPage`, and a `pageCorrectionNote` naming the correct PDF page.
2. **Forgery-claim gate (Gate B)** — an AI tampering suggestion is `INTEGRITY_SIGNAL` with a direct-examination note unless a structural inspection of the file's own structure (e.g. VO-SEAL2 self-integrity recomputation via `SourceStructuralInspector`) proves alteration, which alone yields `TAMPER_ESTABLISHED`. Neither status identifies who caused an alteration.

## False pairings and the [D] test (§06)

- A two-sided entry is `[D]` only when criterion 4 is met: B negates A and the conflict states explicitly **"cannot both be true because"** (rendered in the report as `"These cannot both be true because …"`).
- Where both quotations can be true — different occasions, different documents or subjects, or one merely adds context — or where the `[D]` sentence is not stated explicitly, the entry is held as **`[I]` context with the reason stated**.
- `[I]` entries are **never cut**. False pairings are caught by the antithesis pass plus mandatory human review, never by the engine alone; Gate A never validates the substance of a contradiction.

## Never delete a finding (§07) — "Findings in, findings out"

- An entry that fails antithesis, human review, or a gate check is **re-tiered to `[I]` context or flagged with the reason stated**, and stays in `manifest.findings`, in `ledgerReport`, and in the readable context/flagged sections of `releasedReport`.
- Only an **unsupported line** (a quotation or proposition line that cannot be relocated in the sealed source) is removed as a verified anchor/line. It is listed in the **rejection ledger with its reason** (`stage = GATE_A_UNSUPPORTED_LINE`, `citedQuotes` holds the removed line). The finding it belonged to is **kept**:
  - if Side A still relocates: kept in `manifest.findings` with `contextTier = "I"` (or `propositionVerified = false`);
  - if Side A itself cannot be relocated (so no verified `ResolvedAnchor` exists): kept in `manifest.retainedFlagged` as a `RetainedFlaggedFinding` with tier `[I]`, reason, and `removedLines`.
- Dedup merges and track/structural exclusions are each recorded in `manifest.rejections` with a reason and counted in `manifest.excludedCandidateCount`, so `rawCandidateCount = findings.size + retainedFlagged.size + excludedCandidateCount` (`ZERO_SILENT_DROPS`).

## Two-document output (§09 and page 8)

Every run produces two strings on `ConstitutionalExtractionResult` and `ForensicService` persists both alongside `constitutional_ai_*.json`:

1. **The Report — `releasedReport`** (short, readable, **always populated**). Human-review pending never blanks it. Sequence:
   - Executive synthesis (AI paralegal reading; the engine adds nothing to it);
   - `1. THE STORY THE RECORD TELLS` + `ONE CHRONOLOGY` (one consolidated, deduplicated timeline);
   - `2. WHAT THE DOCUMENTS ACTUALLY SAY` (material findings in full template + `[I]` context and retained-flagged entries with reasons);
   - `3. WHERE THE RECORD CONTRADICTS ITSELF` (side-by-side `[D]` Quote A vs Quote B: verified Contradiction register requires `[D]` test + antithesis PASS + human review PASS; `[D]`-test pairs still awaiting verification are shown separately with `ENGINE-ACCEPTED — CONSTITUTIONAL REVIEW PENDING`, never promoted);
   - `4. WHAT THE RECORD DOES NOT SHOW` (missing documents, unanswered verification questions, extraction limits and gaps);
   - Background charter or contract schedule (compact table: clause, page, one-line effect — no per-clause court questions), Duplicate map (table of repeated non-blank page texts), Tables (financial reconciliation of currency strings, missing documents, rejected or not-found register listing removed lines with reasons), Engine verification ledger (appendix relocation table), Coverage ledger (exclusions, blank/image-only pages, extraction gaps, disclaimer pages, rejected items with stage and reason).
2. **The Ledger — `ledgerReport`** (complete record). Keeps every finding, every entry and every line, whatever its tier: full template for all `findings` (including flagged/context and raw proposition text clearly labelled as unverified when flagged), all `retainedFlagged` with `removedLines`, the full rejection ledger with `citedQuotes`, statute leads (`UNVERIFIED LEAD ONLY`), complete decision trail with timestamps and response hashes, model response SHA-512 list, and document/page hash binding.

`release.completeReportSha512` equals `SHA-512(releasedReport)`; `manifest.ledgerSha512` equals `SHA-512(ledgerReport)`. `ForensicService` also persists `constitutional_report_*.txt` and `constitutional_ledger_*.txt` in the vault.

## Status discipline (§10)

- **Three states never collapse**: `engineState` (`ENGINE-ACCEPTED`), `constitutionalState` (`CONSTITUTIONALLY VERIFIED` only when antithesis PASS and human PASS on a non-context item; otherwise `ENGINE-ACCEPTED — CONSTITUTIONAL REVIEW PENDING`), `materialityState` (`LEGALLY MATERIAL` only with explicit human materiality attestation and complete verified legal references, else `NOT ATTESTED`). AI never self-promotes.
- **Release gate**: `release.authorized` is the release gate. It stays **CLOSED** until all seven release checks pass (including `REVIEW_RECORD_AND_DECISION_TRAIL` with identifiable reviewer identity, strict ISO timestamp, reasons, human PASS on released items, and hash-consistent persisted decision trail, re-verified by `ForensicService` from the vault). Membership alone never releases. A closed release gate sets `release.authorized = false`; it never blanks `releasedReport` or `ledgerReport`.
- **Anchoring**: stated only as it is. Unless an OpenTimestamps `.ots` receipt is present (`SealedDocumentInput.hasOtsReceipt`), both documents state `Anchoring: not performed`. With the receipt they state that the source document is anchored to the Bitcoin blockchain by its `.ots` receipt (`AnchorWording`). Neutral line: `Verify at verumglobal.foundation/verify.html`. Human document verification is only via `https://verumglobal.foundation/verify.html`.
- **No scores or percentages** appear in the constitutional Report or Ledger or in the sealed `ReportGenerator` body (actor `/10` scores, `Confidence:` labels, behavioural scores and tax percentages are omitted).
- **Civil and criminal tracks stay separate** in every document. Cross-track candidates are excluded with `TRACK_SEPARATION` and their quotations are not borrowed into the track's Report or Ledger. The track is chosen from the record itself (`LegalTrackChooser`), the same way for every scan; the person sealing is not asked. When a record speaks of both a civil and a criminal case, the report names the pages of the other track.
- **Anchoring fields (§08)** name real document, person and PDF page, plus sender/recipient/date/subject for emails or document type/author/date/clause for other documents. Missing fields print `Not stated in source`; they are never invented.
- **Exact final line**: both `releasedReport` and `ledgerReport` end with nothing after:
  `The verdict on any named person is reserved for the court.`

## Division of labour

`THE AI READS AND EXPLAINS. THE ENGINE CHECKS SOURCE PRESENCE. IDENTIFIABLE HUMANS REVIEW AND RELEASE. THE COURT DECIDES.`
