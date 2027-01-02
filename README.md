# Verum Omnis — Android Forensic AI

**AI Forensics for Truth.** A native Android application (Kotlin + Jetpack Compose) implementing the Verum Omnis constitutional forensic platform under the sealed Hybrid Protocol v2 (`VO-AD96C92E8278`, replacing v1 `VO-6AB34363A676`): human-collected sealed inputs, AI as paralegal under Constitution v8.0, the deterministic engine as verifier, human review by the investigator of record, findings stated as fact, and verdicts on named persons reserved for the court.

The UI theme mirrors [verumglobal.foundation](https://www.verumglobal.foundation) — gold on dark navy with Cormorant Garamond, Source Sans 3 and JetBrains Mono.

## Features

- **Evidence upload with GPS capture** — original bytes, coordinates, and SHA-512 fingerprints are preserved in the encrypted vault.
- **Nine-Brain deterministic screening** — contradiction detection, timeline reconstruction, legal-framework mapping, and financial analysis remain separate from AI-proposed findings.
- **Hybrid Protocol v2 AI extraction (seal `VO-AD96C92E8278`, replacing v1 `VO-6AB34363A676`)** — the AI is the contradiction engine under Constitution v8.0 and the engine is the confirmation engine. This describes a model that can judge; the small on-device model only picks out passages, and the nine brains do the comparing. Gate A relocates quotes byte-for-byte (including cross-page relocation with the correct PDF page noted, §07) and removes only unsupported lines to the rejection ledger while keeping and flagging/re-tiering the finding; Gate B keeps integrity claims as signals unless file structure proves alteration. Two-sided contradictions enter the verified Contradiction register only with the explicit `"cannot both be true because"` test plus antithesis `PASS` and human review `PASS`; other pairings are held as `[I]` context with reasons and never cut. Each run produces The Report (readable, never blanked by pending review) and The Ledger (complete record), both ending with `"The verdict on any named person is reserved for the court."`
- **The story of the record** — the engine alone divides the sealed bundle into its documents and gives each one's parties, main passages and signing lines in its own words, with the page, then what each of the nine brains returned.
- **Signatures and handwritten dates** — on every page that is to be signed, witnessed or dated, the engine measures the picture of the page for marks that are not print; the phone's AI, if it is on, looks as well and reads the handwritten day and month. Where they differ the report says so (section 02D). Neither says whose hand it is.
- **Guided documentary reports** — people, statements, original sealed pages, seals, quote hashes, `[D]/[I]/[E]`, reviewed local legal references, and the decision trail are presented as a guided narrative. Rejected, not-found, malformed, and unread items remain auditable.
- **No language policing** — no vocabulary filter decides whether a contradiction may be reported. Presence in the sealed bundle is verified without claiming that an allegation or verdict on a person is true.
- **One optional, shared on-device model** — off until the person turns it on in Settings; without it the forensic engine makes the report, and "Get the report from another AI" hands the sealed document and the Standard's instructions to an AI app of their choice. Pinned LFM3-VL 2B Q4_0 (LFM3 1.7B that also sees, 1.25 GB in two files) is the technical first choice, with MiniCPM5 2B Q4_K_M as the Apache-2.0 alternative. It picks out the material passages of each page, word for word, and answers in chat; the engine compares the pages and tells the story of the record (`ON_DEVICE_LLM_ARCHITECTURE.md` section 2a). Below 4 GB physical RAM, the app explicitly remains deterministic-only.
- **Cryptographic sealing** — original-file, page-text, quote, response, report-prefix, and complete-report hashes remain distinct. PDF sealing and OpenTimestamps are downstream integrity/time controls, not findings of truth or liability.
- **Evidence vault and distribution** — encrypted local storage, sealed-PDF email distribution, distribution audit trails, and anti-harassment controls.

## Build & test

```bash
./gradlew testDebugUnitTest   # unit + JVM UI (Roborazzi) tests
./gradlew lintDebug           # Android lint
./gradlew assembleDebug       # debug APK and pinned native runtime
```

Requires JDK 17+ and an Android SDK (`sdk.dir` in `local.properties`, `compileSdk 34`, `minSdk 29`). See `scripts/android-build.sh` for SDK/NDK provisioning and `AGENTS.md` for development notes.

## Architecture references

- `G3_HYBRID_REPORT_PIPELINE.md` — Hybrid Protocol v2 extraction, never-delete retention, two-document output, legal-reference, and release controls.
- `ON_DEVICE_LLM_ARCHITECTURE.md` — model artifacts, runtime pin, memory policy, and validation requirements.
- `G3_SYSTEM_PROMPT.md` — shared-model extraction, antithesis, narration, and communication contracts.
- `CONSTITUTION-v8.md` — exact governing Constitution bytes; do not edit in place.

Published edge benchmarks are not representative Android results. Real-device speed, memory, thermal, and battery measurements remain required before making broad handset-performance claims.
