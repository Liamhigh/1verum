# On-Device LLM Architecture

## Status

- **System**: Verum Omnis Constitutional Forensic Platform
- **Architecture**: Fifth Edition hybrid extraction, one shared on-device model
- **Runtime**: llama.cpp `b11960` (`8642541b255bfb5dc39cd351a178be09013a55d6`)
- **Updated**: 2027-01-01
- **Authority**: `CONSTITUTION-v8.md`; the exact Constitution bytes are pinned by SHA-512

This document describes the code as implemented. It does not invent device benchmarks or make a legal verdict part of AI output.

## 1. Privacy and evidence boundary

Model inference is local. Evidence text is never sent silently to a cloud model. Network operations such as model download, judicial retrieval, and OpenTimestamps are separate, visible operations; they do not authorize uploading a sealed bundle.

Humans collect and seal documents. The AI may read only authenticated, hash-bound source text from those sealed documents. Original file bytes remain in the encrypted vault. The AI cannot alter evidence, install rules, write the authoritative ledger, promote its own candidates, or supply its own structural-tamper proof.

The on-device model is **optional and off by default** (founder's decision, 31 December 2026; `SettingsRepository.phoneAiEnabled`). While it is off nothing is downloaded or loaded, the forensic engine makes the report, and the report says that no AI took part. The person can instead hand the sealed document to an AI app of their choice (`OtherAiShare`); the app says first that the document leaves the phone, and sends nothing by itself.

## 2. One shared model

A single loaded GGUF instance serves:

1. picking out the material passages of each sealed page (section 2a);
2. legal-chat explanations over sealed results.

It does not compare pages, attack entries or write prose for a report. The engine's nine brains compare, and `RecordStory` tells the story of the record in the documents' own words.

There is no separate flagship communicator and no three-model download. `MainActivity` does not open a second native model. `VerumViewModel` owns and shares the model between extraction, narration, and chat.

### 2a. The form, and what the model is not asked (1 January 2027)

`AnswerForms` and `Session::begin/add/write/choose` (`voinference_core.cpp`) have the model fill in a form. The app writes the fixed parts. Where a quotation belongs, only the next words of a passage that stands once on the page are open to it, so it cannot misquote. It gives each passage a label of a few words and names the speaker only if the name stands in the quotation. Its turn opens with the thought already closed, because both catalogue models otherwise think aloud until the answer's limit is used up and never answer.

Tests on a desktop (four cores, greedy decoding, the app's own code and prompts, small samples):

| Question | Result |
|---|---|
| Can these two statements both be true? 24 pairs, half of them conflicts | LFM3 1.7B: 12 right in each of three wordings (chance), and no better with 120 tokens to think. LFM2.5 8B, first 12 pairs only, answering at once: 3 to 6 right in three wordings. MiniCPM5 2B: 18 right with no false conflict in the best of three wordings, 12 in the other two |
| Is this entry wrong? Three true entries and three false ones | LFM3 gave all six the same verdict |
| What does this passage say, in your own words? | LFM3 made the buyer who pays into the seller who pays |
| Which passages of this page are material? Six pages (three invented, three from a real record) | LFM3 picked two or three of the main passages on every page, each exact |
| MiniCPM5 2B with the full governing text | Reads at under half the speed of LFM3 and found nothing on any of six questions |
| MiniCPM5 15B (Q3_K_S) | Better at comparing pages, but 8.4 GB of memory, about 15 minutes to read its instructions and 3 to 8 minutes a question: too much for a phone with 12 GB |

So `ConstitutionalAiModel.judges` is false for the on-device model, and the time goes to reading: about 30 seconds a page on that desktop, against nearly two minutes with the checks. A larger model for phones with 12 GB waits until one does better in this test within the memory a phone can spare. There is no fixed number of pages; the 30 minutes of `ReportAiRun` are the limit, so a faster phone reads more. These are desktop figures, not phone benchmarks.

The legacy names `Gemma3Runtime`, `GemmaConstitutionalAiModel`, and `LlamaCppGemma3Runtime` remain compatibility seams; they do not require a Gemma artifact or impose a Gemma chat template on another model.

## 3. Model artifacts

### Technical first choice: LFM3 1.7B QAD Q4_0

| Field | Pinned value |
|---|---|
| File | `LFM3-1.7B-QAD-Q4_0.gguf` |
| Publisher | `LiquidAI/LFM3-1.7B-GGUF` |
| Exact size | `1,049,615,680` bytes |
| SHA-256 | `43a7d09a0e9cba91b63eb7052488b9564569bddfd65754d2e426465e572a7452` |
| Distribution condition | The LFM license must be reviewed and accepted before distribution |

### Permissive alternative: MiniCPM5 2B Q4_K_M

| Field | Pinned value |
|---|---|
| File | `MiniCPM5-2B-Q4_K_M.gguf` |
| Publisher | `openbmb/MiniCPM5-2B-GGUF` |
| Exact size | `1,561,318,368` bytes |
| SHA-256 | `ec2d5801640099e97d8d7e8003ad4d81f336e757811f03a26173dddf386602fd` |
| License position | Apache-2.0 alternative; verify the bundled license at release |

`core/Constitution.kt` pins each URL, exact byte size, and SHA-256. `ModelCatalog` exposes only these two downloadable choices. A side-loaded legacy GGUF may be discovered for compatibility, but it is not a new default and receives no unverified claim of integrity.

A model that is absent, unsupported, malformed, or hash-mismatched must produce an explicit unavailable state. It must never trigger a silent cloud fallback or be represented as a successful AI extraction.

## 4. Device policy

| Physical RAM | Behavior |
|---|---|
| Below 4 GB | Deterministic-only mode; no downloadable LLM is offered |
| 4 GB and above | One shared LFM3 instance, or the explicitly selected MiniCPM5 alternative |

This is a support gate, not a promise of equal speed on every phone. Storage space, memory pressure, SoC, thermals, quantization support, and sustained throttling affect real use. Representative Android devices must be benchmarked before publishing tokens-per-second, load-time, battery, or “most Android phones” claims.

## 5. Runtime configuration

| Setting | Implementation |
|---|---|
| Context | 24,576 tokens |
| Native batch | Bounded to `min(nCtx, 512)` |
| Native interface | JNI/CMake through llama.cpp |
| llama.cpp pin | `b11960`, commit `8642541b255bfb5dc39cd351a178be09013a55d6` |
| Source archive SHA-256 | `1688a167a8edd9499cdd0c19b8bd044f0fa184b466981977bbf2222d884953a4` |
| Chat template | Generic embedded GGUF template; no model-specific Gemma template forced onto LFM3 |

A bounded native batch does not make an oversized evidence bundle fit. Extraction remains page/window based. A model that `judges` gets a second pass over pairs of distinct windows; the on-device model does not (section 2a). No pair cap is silently imposed; coverage gaps and unread comparisons stay visible. Large bundles can therefore require substantial on-device work.

## 6. Fifth Edition processing order

```text
Human collection and sealing
        ↓
Authenticate content-addressed original bytes and independently persisted page-text binding
        ↓
AI reads the exact Constitution in full
        ↓
AI reads each sealed window (and pairs of windows, if the model judges)
        ↓
Deterministic Gate A relocates two distinct quotations uniquely
        ↓
Independent structural inspection if tamper is alleged
        ↓
AI antithesis attacks each survivor (if the model judges; otherwise recorded as not run)
        ↓
Append-only, source-bound human review and verified local legal references
        ↓
Seven deterministic release checks
        ↓
Release guided findings, disclosed signals, gaps, and rejection ledger
        ↓
Hash the complete report; PDF sealing and OpenTimestamps remain downstream
```

The exact Constitution text precedes `BEGIN SEALED SOURCE` in the extraction prompt. Model output is strict JSON. Prose, malformed JSON, unknown fields, invented structural proof, missing anchors, and ambiguous quotations are rejected or disclosed rather than repaired silently. Each anchor must lie wholly inside a window actually supplied to the model and fit the 1,500-character antithesis budget. Antithesis transport/parse failures are not valid model `INSUFFICIENT` verdicts and cannot produce an accepted or authorized finding. Human review/legal attestations are persisted append-only against the ordered semantic candidate, original-file, and page-text identities; monotonic revisions preserve corrective decision order. Constitutional service scans require vault-preserved originals and never substitute preview text.

## 7. Findings and legal references

The report walks the reader through the evidence: the people, statement A, statement B, sealed pages, seals, quote hashes, the conflict, reviewed law, and the decision trail. `[D]`, `[I]`, and `[E]` remain visible so documentary statements, inference, and extraction status are not confused.

AI legal suggestions are leads only. A released finding requires a human-verified citation, exact section, jurisdiction, authoritative HTTPS source, verifier identity, and strict ISO verification timestamp. The heading is **“Documented Findings — presence in sealed bundle verified”**; this does not mean that an allegation or a verdict on a person has been proved true.

There is no vocabulary or language-policing release gate. Source quotations, antithesis reasons, reviewer reasons, extraction failures, and rejected/not-found items remain auditable.

## 8. Verification and performance validation

Before release:

1. Run the complete JVM test suite.
2. Compile the pinned native runtime and JNI bridge.
3. Verify model URL, byte size, and SHA-256 against the publisher artifact.
4. Test extraction with no model, malformed output, altered bytes, missing pages, missing review, and incomplete law.
5. Benchmark representative low-memory, mid-tier, and flagship Android devices separately.
6. Record device, Android version, SoC, RAM, thermal state, prompt size, generation size, load time, time to first token, and sustained tokens per second.

Published non-Android edge measurements are not a substitute for step 6.
