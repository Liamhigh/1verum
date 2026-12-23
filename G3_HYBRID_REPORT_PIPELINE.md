# Fifth Edition Constitutional AI Report Pipeline

## Status

- **System**: Verum Omnis Constitutional Forensic Platform
- **Successor to**: G3 Hybrid Report Pipeline 1.0
- **Updated**: 2026-12-24 (aligned to sealed Hybrid Protocol v1, seal `VO-6AB34363A676`)
- **Implementation**: `engine/ai/ConstitutionalExtractionEngine.kt`, `engine/ai/SourceStructuralInspector.kt`, and `engine/G3ReviewPass.kt`

The deterministic Nine-Brain screening engine is the verification layer, not the primary contradiction source. AI acts as paralegal under Constitution v8.0 (sealed, SHA-512 `1170e37a9bd30530658774f6e4150ad4cff0d3146fca3cc89341c9a6d5d41880de053d1db2dfffd1d9da370ca34eeeee8a58f910436e52232b133db5daa05f9e`) over human-collected, human-sealed inputs, and proposes candidate findings and chronologies anchored to exact quotes and pages. AI output is never promoted merely because the model wrote it.

### Three independent finding states (never collapsed into one)
- `ENGINE-ACCEPTED`: Gate A relocation and Gate B status handling passed, and no lane returned `FAIL`.
- `CONSTITUTIONALLY VERIFIED`: antithesis `PASS` **and** identifiable human review `PASS` (never `INSUFFICIENT`). Until then the run displays `ENGINE-ACCEPTED — CONSTITUTIONAL REVIEW PENDING`.
- `LEGALLY MATERIAL`: only an explicit human materiality attestation plus complete, human-verified legal references. AI-proposed statutes (`legalProposals`) are unverified leads and never establish materiality on their own.

### Civil / criminal track separation
`CIVIL` and `CRIMINAL` tracks are selected by the human before sealing and extraction and propagate through documents, candidates, `candidateKey`, run manifests, review records, and worker inputs. Cross-track comparisons are never run, cross-track candidates are rejected (`TRACK_SEPARATION`), and mixed-track corpora are refused.

### Seal meaning and document verification
SHA-512 plus OpenTimestamps/Bitcoin anchoring establishes integrity and a time record, not truth and not a verdict. Document authenticity verification for readers is only via `https://verumglobal.foundation/verify.html`.

## 1. Division of responsibility

- **Humans** collect and seal documents, review candidates, and verify legal references.
- **AI** reads the Constitution and sealed source text, proposes standalone material findings and paired contradictions, and attacks candidates.
- **Deterministic controls** authenticate originals and pages, relocate quotations, account for every candidate, and decide whether release is authorized.
- **An independent structural inspector** alone may establish structural tamper.
- **Courts** decide fraud, liability, intent, and verdicts on people.

There is no vocabulary-policing rule. Direct source quotations and review reasons are preserved.

## 2. Input authentication

Before model invocation:

1. Original bytes must be available from the vault and match the sealed original-file SHA-512. Originals are content-addressed, re-read, and authenticated before AI; encryption or preservation failure blocks AI rather than being swallowed. Service scans without a vault cannot invoke constitutional AI from preview text or an unpreserved in-memory byte array.
2. Every supplied page-text value must match its bound SHA-512. For PDFs, those hashes and the exact coverage record must be independently persisted in the vault against the same original-file hash; hashing caller-supplied text at scan time is not authentication.
3. PDF input must declare a total page count equal to a complete one-based page sequence.
4. Plain-text model input must decode to exactly the sealed bytes and exactly equal `EvidenceDocument.text`.
5. The exact `CONSTITUTION-v8.md` bytes must match the pinned Constitution SHA-512.
6. Every constitutional run manifest is retained with `storeFindingUnique`; same-case and same-second scans cannot overwrite an earlier AI decision record.

Unavailable bytes, altered text, incomplete pages, mismatched coverage provenance, preservation failures, and an unavailable Constitution/runtime produce explicit statuses. They are not hidden behind a deterministic success result.

## 3. Extraction and Gate A

The model receives the full Constitution before any sealed source. Extraction reads every bounded window on its own and then every unordered pair of distinct windows. The paired pass supplies both authenticated documents/pages, allowing contradictions to cross chunk, page, and document boundaries without a hidden pair cap.

A finding does not require a contradiction. A single-source finding may record a material statement, communication, contract provision, dated event, amount, role, or other documentary fact. Emails and chats retain the sender or exported account and available timestamp/message detail; contracts and affidavits retain the party/deponent and clause/paragraph detail. A paired contradiction still requires two distinct source occurrences and identified actors.

Strict JSON candidates contain:

- candidate ID, title, and material finding proposition;
- `[D]`, `[I]`, or `[E]` classification;
- one exact source anchor for a standalone finding, or two for a paired contradiction;
- identified speaker, author, or exported account for every supplied side;
- optional tampering allegation and unverified legal leads.

Gate A relocates each quote **byte-for-byte** in the declared sealed page (`matchMethod = "EXACT"`). There is no normalized fallback and no silent normalisation (PD4). Zero matches and repeated or ambiguous matches fail; the engine never takes the first ambiguous match. Gate A also relocates every numeric figure (two or more digits) and every explicit page reference (`page N`) stated in the title or contradiction text against the anchored quotes; any unrelocated proposition figure or page reference fails Gate A. Every finding's `track` must match the run track (`TRACK_SEPARATION`).

A resolved anchor preserves original text, start/end offsets, match method, and quote SHA-512. Each anchor must lie wholly inside one of the exact windows supplied to the model; relocation elsewhere in the corpus cannot manufacture visibility. Anchors are capped at 1,500 characters so they cannot bypass the bounded antithesis context. A paired contradiction's two sides must resolve to different source occurrences. A paired comparison response that omits side B is rejected rather than downgraded to a standalone finding. Deduplication uses canonical document/page/offset locations plus quote hashes, so identical wording on different pages or files remains independently auditable. Prose, malformed JSON, unknown fields, and AI-supplied `structuralProof` are rejected by the adapter.

## 4. Gate B, antithesis, and human review

An alleged integrity issue remains `INTEGRITY_SIGNAL` unless an independent `StructuralInspector` examines the original bytes and returns identified, timestamped, reasoned, hashed proof. Only then may the status be `TAMPER_ESTABLISHED`. `SourceStructuralInspector` provides the production VO-SEAL2 self-integrity recomputation check; an `INTEGRITY_SIGNAL` directs the reviewer to examine the original directly (metadata, internal file structure, and visual appearance) and never accuses a person of forgery.

Each Gate A survivor receives an antithesis pass with bounded authenticated context around every resolved anchor. A standalone finding receives exactly one authenticated context and is attacked for missing context, misattribution, alternative meaning, or extraction error. A paired contradiction receives both contexts and is attacked for reconciliation, exception, missing context, or misreading. A transport, native, empty-response, or strict-JSON failure is not a valid model `INSUFFICIENT`: it cannot participate in an accepted consensus and blocks release. A successful response hash and reasons enter the decision trail.

The report screen exposes a real human review form (Step 4 of the Hybrid Protocol). An identifiable reviewer must supply a strict ISO timestamp, verdict (`PASS`, `FAIL`, or `INSUFFICIENT`), and nonblank reasons; verified local legal references are mandatory only when the reviewer explicitly attests `legallyMaterial = true`. `ConstitutionalReviewStore` retains append-only attestations keyed to the ordered semantic candidate (track, both actor/anchor sides, classification, title, and contradiction; derived tamper fields excluded), original-file hashes, and page-text hashes. Monotonic revisions select the latest corrective decision. Applying saved reviews reruns the AI checks without synthesizing reviewer or legal fields.

Synthesis is deterministic (`CONSTITUTIONALLY VERIFIED` requires both independent reviews to pass):

| Thesis | Antithesis | Human review | Result |
|---|---|---|---|
| PASS | PASS | PASS | `CONSTITUTIONALLY VERIFIED` (and `LEGALLY MATERIAL` only with valid materiality attestation + complete verified laws) |
| Any FAIL lane | — | — | Rejected |
| Other combinations (including any `INSUFFICIENT`) | — | — | Disclosed signal: `ENGINE-ACCEPTED — CONSTITUTIONAL REVIEW PENDING`, never verified |

A missing or invalid review cannot be presented as a completed human review.

## 5. Legal-reference discipline

AI-proposed statutes are unverified leads and are printed under an explicit `UNVERIFIED LEAD ONLY` label. A finding is `LEGALLY MATERIAL` only when the human reviewer explicitly attests materiality and supplies complete verified references, each with all of:

- citation;
- exact section;
- jurisdiction;
- authoritative HTTPS source;
- verifier identity;
- strict ISO verification timestamp.

The engine checks completeness and release eligibility; it does not pretend that a URL string alone proves that a human actually read the law. The review record is the human attestation.

## 6. Guided report format

Released findings appear under **“Documented Findings — presence in sealed bundle verified.”** Each entry walks the reader through:

1. the person, people, or exported accounts anchored to the finding;
2. every statement, its document, sealed page, seal, and quote hash;
3. either the standalone material proposition or the paired incompatibility, with `[D]/[I]/[E]` visible;
4. reviewed local laws, statutes, or Acts;
5. thesis, antithesis, reviewer, reasons, and synthesis.

Disclosed signals are labelled separately. Rejected, not-found, and unread items retain an ID, title, stage, cited pages/quotes where available, and reason. Extraction gaps and malformed responses are not reduced to a silent count.

## 7. Seven release checks

1. `ALL_FINDINGS_IN_SEALED_BUNDLE`
2. `NO_DOCUMENTS_OUTSIDE_THE_SEAL`
3. `ZERO_SILENT_DROPS`
4. `TRIPLE_VERIFICATION_COMPLETE`
5. `CORPUS_MATCHES_SEAL`
6. `REVIEW_RECORD_AND_DECISION_TRAIL`
7. `VERIFIED_LEGAL_REFERENCES`

Every check must pass before the constitutional report body is released, and release additionally requires a **verified persisted decision trail**: `ForensicService` re-reads the stored `constitutional_ai_*.json` record from the vault and verifies its SHA-512 hashes (`completeReportSha512`, `reportPrefixSha512`, `decisionTrailSha512`) and release authorization. If persistence verification fails, a withheld copy of the report is retained (`releasedReport = ""`, `authorized = false`, reason recorded in `PERSISTED_VERIFICATION_RECORD`). Even when authorized, the constitutional report body states each finding's three states separately, lists chronology from anchored quotes, lists unverified statute leads separately, ends with `"The verdict on any named person is for the court."`, and prints the report SHA-512 seal line.

## 8. Hash boundaries

The run preserves distinct hashes for:

- each original file;
- each bound page text;
- each relocated source quotation;
- each recorded model response;
- the report prefix;
- the complete report.

Final PDF sealing and OpenTimestamps anchoring remain downstream. A seal proves integrity and the sealed time record; it does not prove an allegation true or decide a person’s liability.
