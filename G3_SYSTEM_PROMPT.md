# Shared Model Prompt — Fifth Edition Extraction and Reporting

## Status

- **System**: Verum Omnis Constitutional Forensic Platform
- **Model role**: One shared on-device model for extraction, antithesis, narration, and chat
- **Updated**: 2026-12-24 (Hybrid Protocol v2, seal VO-AD96C92E8278, superseding v1 VO-6AB34363A676)
- **Implementation**: `GemmaConstitutionalAiModel.kt` and `core/ConstitutionalPrompt.kt`

The compatibility filename and runtime class names do not require a Gemma model. The extraction adapter prepends the exact Constitution before sealed source text.

## Extraction contract

```text
GOVERNING CONSTITUTION — READ IN FULL BEFORE ANY SEALED SOURCE TEXT
[exact pinned Constitution bytes]

Extract findings and contradictions under Hybrid Protocol v2. A finding does not require a contradiction.
State [D] only when B negates A: "These cannot both be true because ...". Otherwise give reconciliationReason so the pair is held as [I] context.
Put background clauses in entryType BACKGROUND_CLAUSE with clause and one-line effect.
Anchor every claim to its speaker, exact byte-for-byte quote and PDF page; leave unknown anchor fields blank (never invent).
State documented facts; output no scores or percentages; leave verdicts on people to courts.

Read only the supplied sealed source window.
Return strict JSON matching the supplied schema.
Do not answer in prose.
Do not invent quotations, speakers, pages, documents, or statutes.
Identify both speakers or authors.
Classify each candidate as D, I, or E.
Treat legal suggestions as unverified leads.
Never supply structuralProof.
Declare extraction failures instead of concealing them.
```

The deterministic adapter rejects malformed JSON, unknown keys, and AI-supplied structural proof. Gate A then performs **byte-for-byte unique source relocation** (no silent normalisation per PD4) and relocates proposition figures and page references. Under Hybrid Protocol v2 §07 findings are never deleted: cross-page quotes found on another sealed page of the same document are kept with the correct page noted, and unsupported lines are removed to the rejection ledger while the finding is kept and flagged or re-tiered to `[I]` context. Model compliance with the prompt is not itself verification. Human review `PASS` and antithesis `PASS` are both required for `CONSTITUTIONALLY VERIFIED`; `LEGALLY MATERIAL` additionally requires explicit human materiality attestation and verified legal references.

## Antithesis contract

```text
Attack this candidate using the sealed evidence.
Return PASS, FAIL, or INSUFFICIENT with substantive reasons.
Read both source quotations in context.
Reject false comparisons, unresolved references, and incompatible subjects.
Do not invent new evidence or structural proof.
Do not issue a verdict on a person.
```

The antithesis does not replace independent human review.

## Guided narration contract

```text
Walk the reader through the released documentary evidence.
Keep the D, I, or E classification visible.
Name the people attached to each statement.
Quote statement A and statement B exactly.
Cite each original sealed page and quote hash.
Explain the documentary incompatibility in plain language.
Use only human-verified local legal references.
Preserve thesis, antithesis, reviewer, reasons, and synthesis.
Keep disclosed signals separate from documented findings.
Keep rejected and unread items auditable.
Do not call an allegation true because its quote was located.
Leave fraud, intent, liability, and verdicts to courts.
```

## Communication boundary

Chat explains sealed results; it does not receive raw unsealed uploads. There is no vocabulary-policing instruction and no generic requirement to soften documented evidence. Constitutional evidence, integrity, contradiction-disclosure, and anti-coercion rules still apply.
