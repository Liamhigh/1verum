# What This App Is — Verum Omnis Master Build Reference

**Document Purpose:** This is the first document any code assistant should read. It explains what Verum Omnis is, what it does, how it works, and what you need to build. All other documents in this repository provide deeper detail on specific components. When in doubt, return here.

**Repository:** `github.com/Liamhigh/1verum`  
**Platform:** Android (native Kotlin, Jetpack Compose)  
**Status:** Production build — 8 court-validated proceedings, 111 contradictions found  
**Version:** v5.2.8 (Contradiction Engine)

---

## Table of Contents
1. [The One-Sentence Summary](#1-the-one-sentence-summary)
2. [What Problem It Solves](#2-what-problem-it-solves)
3. [Core Philosophy](#3-core-philosophy)
4. [The Architecture at a Glance](#4-the-architecture-at-a-glance)
5. [The 9-Brain System](#5-the-9-brain-system)
6. [The Shared On-Device LLM System](#6-the-shared-on-device-llm-system)
7. [The Evidence Flow (Step by Step)](#7-the-evidence-flow-step-by-step)
8. [What Gets Built (Output)](#8-what-gets-built-output)
9. [Fraud Categories Detected](#9-fraud-categories-detected)
10. [Constitutional Constraints (Rules You Cannot Break)](#10-constitutional-constraints)
11. [Tech Stack & Dependencies](#11-tech-stack--dependencies)
12. [File Structure to Build](#12-file-structure-to-build)
13. [Reference Documents (Read These Next)](#13-reference-documents)

---

## 1. The One-Sentence Summary

Verum Omnis is an Android app that turns a mobile phone into a constitutional forensic laboratory. Users upload documents, audio, chat logs, and images. The app scans them on-device using 9 parallel AI "brains," finds contradictions, cryptographically seals the evidence, and produces court-ready forensic reports — all offline, all free for citizens and police.

---

## 2. What Problem It Solves

The justice system is broken for ordinary people:
- A petrol station operator in rural South Africa loses everything to fraud. He cannot afford a lawyer. He has no forensic tools. He is invisible to the justice system.
- A small business owner in the UAE is pushed out of his company by partners who forge documents and lie in court. Proving it costs hundreds of thousands in legal fees.
- A vulnerable person is dispossessed of their business while traumatized. The perpetrator claims it was a "mutual agreement." There is no evidence trail.

**Verum Omnis solves this by putting the same forensic power that billion-dollar law firms use into a free Android app that runs entirely on the user's phone.**

**Real-world proof:** The founder (Liam Highcock) built this app after losing everything to cross-border fraud. Using Verum Omnis, he filed evidence in the Constitutional Court of South Africa (CCT237/20 & CCT19/20), had it accepted by SAPS, the Hawks, the Public Protector, and courts in two countries — all generated on his mobile phone at zero cost.

---

## 3. Core Philosophy

### "People Before Power"

Truth should be a function of mathematical certainty, not institutional credibility. The app embodies these principles:

| Principle | What It Means |
|-----------|--------------|
| **Offline-first** | All evidence processing happens on the device. No cloud. No servers. No data leaves the phone. |
| **Deterministic controls** | Screening, source relocation, sealing, and release checks are reproducible. AI candidates require antithesis and human review; model prose is not treated as fact. |
| **Free for citizens** | Private individuals and law enforcement use it free, permanently. Hard-coded. No paywalls. |
| **Constitutionally governed** | The exact Constitution v8 bytes are pinned by SHA-512 and read before sealed source text. No prompt, authority, or court order may override it. |
| **Cryptographically sealed** | Every finding is SHA-512 hashed and blockchain-anchored. Tamper-proof. Court-admissible. |
| **Jurisdiction-agnostic** | Works in every country. The contradiction engine does not need local laws to find contradictions. B7 maps findings to local statutes after detection. |

---

## 4. The Architecture at a Glance

```
┌─────────────────────────────────────────────────────────────────┐
│                        USER'S ANDROID PHONE                      │
│                                                                  │
│  ┌─────────────┐    ┌─────────────┐    ┌─────────────────────┐  │
│  │  EVIDENCE   │    │   NINE-BRAIN │    │  ONE SHARED LLM     │  │
│  │   INPUT     │───▶│  SCREENING   │───▶│  LFM3 / MiniCPM5    │  │
│  │             │    │  (offline)   │    │  (4GB+ RAM)         │  │
│  │ • PDFs      │    │              │    │                     │  │
│  │ • Images    │    │ B1: Contradiction   Extraction           │  │
│  │ • Audio     │    │ B2: Document        Antithesis           │  │
│  │ • Video     │    │ B3: Communications  Guided narration     │  │
│  │ • Chat logs │    │ B4: Behavioral      Sealed-result chat   │  │
│  │ • Emails    │    │ B5: Timeline                             │  │
│  │ • WhatsApp  │    │ B6: Financial       Below 4GB:           │  │
│  │ • Financial │    │ B7: Legal           deterministic only   │  │
│  │   records   │    │ B8: Audio/Media                          │  │
│  │             │    │ B9: Guardian/Red Team                    │  │
│  └─────────────┘    └─────────────┘    └─────────────────────┘  │
│         │                    │                    │               │
│         ▼                    ▼                    ▼               │
│  ┌─────────────────────────────────────────────────────────┐     │
│  │              CRYPTOGRAPHIC SEALING LAYER                 │     │
│  │  SHA-512 hashing → Blockchain anchor → QR code → PDF     │     │
│  └─────────────────────────────────────────────────────────┘     │
│                              │                                    │
│                              ▼                                    │
│  ┌─────────────────────────────────────────────────────────┐     │
│  │              OUTPUTS                                     │     │
│  │  • Sealed Forensic Report (PDF, court-ready)             │     │
│  │  • Contradiction Ledger (111-format proven)              │     │
│  │  • Actor Profiles (per-person dishonesty scores)         │     │
│  │  • Timeline Reconstruction (event sequence)              │     │
│  │  • Financial Analysis (hidden payments, patterns)        │     │
│  │  • Legal Mapping (statutes, precedents per jurisdiction) │     │
│  │  • Chat with your evidence (explainable AI)              │     │
│  └─────────────────────────────────────────────────────────┘     │
│                                                                  │
│  Network access (optional, flagship only):                       │
│  • B7 searches SAFLII/PACER/BAILII for court records             │
│  • Blockchain hash anchoring (not document content)              │
└─────────────────────────────────────────────────────────────────┘
```

---

## 5. The 9-Brain System

The Nine-Brain Engine is the forensic heart of the app. Each "brain" is a specialized AI module. They vote as a council — no single brain can issue a finding alone.

### How Voting Works

A finding is accepted only when **B1 flags it AND at least 2 other brains confirm**. If quorum is not met, output is "INSUFFICIENT" or "INDETERMINATE_DUE_TO_CONCEALMENT." B9 (Guardian) never votes — it only validates and enforces rules.

### The Brains

| Brain | Name | What It Does | Voting |
|-------|------|-------------|--------|
| **B1** | Contradiction | Finds inconsistencies across statements, documents, testimony. The lead analyst — produces the raw conflict ledger. | YES |
| **B2** | Document | Checks metadata, tamper indicators, PDF structure, font anomalies, backdating. Tamper score 0.000-1.000. | YES |
| **B3** | Communications | Analyzes chat logs for deletions, timing gaps, redactions. Every message sealed and audited. | YES |
| **B4** | Behavioral | Detects evasion, gaslighting, manipulation using LIWC++ algorithms. Per-person liability scorecard (0-10). | YES |
| **B5** | Timeline | Reconstructs event sequences. Identifies missing entries. 2+ year gap = consciousness of guilt flag. | YES |
| **B6** | Financial | Flags hidden payments, duplicates, mismatched sums. Reconciles transactions against ledgers. Rent tracing. | YES |
| **B7** | Legal | Maps facts to legal categories. Jurisdiction-specific (UAE, SA, US, EU, UN). Online judicial retrieval (SAFLII/PACER/BAILII) on flagship devices. | YES |
| **B8** | Audio/Media | Offline transcription (Whisper.cpp), speaker diarization, synthetic audio detection, deepfake detection, video frame analysis. | YES |
| **B9** | Guardian/Red Team | **NON-VOTING.** Enforces constitutional boundaries. Trains and calibrates all other brains. Blocks weaponization attempts. Red-team testing. | **NO** |

### Triple Verification

Every finding passes three independent checks:
1. **Thesis** — Extract claims and facts with deterministic anchors
2. **Antithesis** — Search for conflicting data, alternative explanations, missing evidence
3. **Synthesis** — Validate consistency. Only if both prior stages pass is the finding accepted.

---

## 6. The Shared On-Device LLM System

Verum Omnis uses one loaded GGUF instance via llama.cpp for Fifth Edition extraction, antithesis, guided narration, and sealed-result chat. Evidence is not sent silently to a cloud model. The legacy Gemma-named runtime classes are compatibility seams, not a requirement to download Gemma.

| Choice | Artifact | Exact size | Position |
|--------|----------|------------|----------|
| **LFM3-VL 2B Q4_0** | Text model and picture part | 1,049,615,648 and 203,031,872 bytes | Technical first choice; also looks at signing places; license acceptance required |
| **MiniCPM5 2B Q4_K_M** | `MiniCPM5-2B-Q4_K_M.gguf` | 1,561,318,368 bytes | Apache-2.0 alternative |

URL, exact byte size, and SHA-256 are pinned. The runtime uses a 16,384-token context and a native batch bounded to 512. It uses the model's embedded GGUF chat template rather than forcing a Gemma template onto LFM3.

### Communication and evidence discipline

There is no vocabulary-policing rule. The model communicates directly, but constitutional controls still require sealed evidence, contradiction disclosure, and visible uncertainty. Locating a quotation proves its presence in the sealed text; it does not prove an allegation true. Chat cannot alter evidence or promote findings, and extraction cannot supply its own structural-tamper proof.

### Model loading by device

| Physical RAM | Model behavior | Extraction/report behavior |
|--------------|----------------|----------------------------|
| Below 4 GB | No downloadable LLM | Explicit deterministic-only mode |
| 4 GB and above | One shared LFM3 or selected MiniCPM5 | Constitution-first AI extraction plus deterministic and human gates |

No representative Android speed claim is made without real-device measurements.

---

## 7. The Evidence Flow (Step by Step)

This is the single most important architectural rule. Raw evidence NEVER touches the AI chat directly. Everything goes through the forensic engine first.

```
STEP 1: Human collects and seals documents
         ↓
STEP 2: [Evidence Vault] — original bytes encrypted and SHA-512 bound
         ↓
STEP 3: ForensicService.scan() — deterministic Nine-Brain screening remains separate
         ↓
STEP 4: Authenticate original bytes, complete pages, page-text hashes, and Constitution hash
         ↓
STEP 5: Shared on-device model reads the exact Constitution before sealed source windows
         ↓
STEP 6: AI proposes candidates → deterministic Gate A relocates both quotes uniquely
         ↓
STEP 7: Independent structural inspection if required → AI antithesis → human review
         ├─ Reviewer identity, strict timestamp, verdict, and reasons required
         └─ Local legal citation, section, source, verifier, and timestamp required
         ↓
STEP 8: Seven release checks recompute source membership and decision accounting
         ↓
STEP 9: ReportGenerator releases guided findings only when authorized
         ├─ People, exact statements, sealed pages, seals, and quote hashes
         ├─ Visible [D]/[I]/[E], reviewed law, and decision trail
         └─ Separate disclosed signals, gaps, and rejected/not-found ledger
         ↓
STEP 10: Complete-report hash → PDF sealing → optional OpenTimestamps anchoring
         ↓
STEP 11: The same shared model explains sealed results in chat, never raw uploads
```

### The Constitutional Boundary

**Raw uploads → sealing and authentication → Constitution-first extraction → gated findings → AI chat**

The AI chat never receives raw unsealed documents. Fifth Edition extraction receives only hash-bound sealed source text. These boundaries make the evidence inspectable; they do not make model prose infallible. Deterministic quote relocation, antithesis, human review, verified legal references, and release checks remain necessary, and factual answers must cite their sealed anchors.

---

## 8. What Gets Built (Output)

After a forensic scan, the app produces:

### Primary Output: Sealed Forensic Report (PDF)
- 528-page format proven in court (AllFuels case)
- Per-page SHA-512 footer + QR code
- Blockchain-anchored timestamp
- Contradiction table with severity ratings
- Actor profiles with dishonesty scores
- Legal mapping to applicable statutes
- Court-admissible under Daubert Standard, ISO 27037, ECT Act 25/2002

### Secondary Outputs

| Output | Content |
|--------|---------|
| **Contradiction Ledger** | All contradictions found, sorted by severity (CRITICAL → HIGH → MODERATE → LOW → INSUFFICIENT) |
| **Actor Profiles** | Per-person analysis: dishonesty score (0-100), flags, associated contradictions |
| **Timeline Reconstruction** | Chronological event sequence with identified gaps and deleted entries |
| **Financial Analysis** | Transaction reconciliation, hidden payment detection, pattern analysis |
| **Legal Exposure Map** | Facts mapped to legal categories (Shareholder Oppression, Fraud, Breach of Fiduciary Duty, etc.) per jurisdiction |
| **Chat Interface** | User can ask questions about their sealed evidence; answers anchored to findings |
| **Blockchain Anchor** | SHA-512 hash anchored to public blockchain for tamper-proof timestamping |

---

## 9. Fraud Categories Detected

The engine detects 6 broad categories of fraud, with specific detection capabilities in each:

### 1. Document & Financial Fraud
- Forged/altered documents (manipulated PDFs, edited screenshots, doctored chat logs)
- Invoice fraud (hidden transfers, fake invoices, amount drift, beneficiary link analysis)
- Contract manipulation (unauthorized modifications to MOA, shareholder agreements)
- Identity document fraud (fake IDs, passports, credentials)

### 2. Cybercrime & Digital Evidence Tampering
- Unauthorized access (Gmail/cloud breaches, device intrusion)
- Deleted evidence recovery (carving deleted messages, call logs, browser history)
- Metadata manipulation (altered timestamps, GPS inconsistencies, editing software traces)
- Device spoofing (emulators, rooted devices, app cloning)

### 3. Multimedia-Based Fraud
- Deepfake media (AI-manipulated video, face-swapped images, voice cloning — 99.7% accuracy)
- Synthetic audio (voice forgery, cloned voices)
- Altered video (re-encoded video detection, GOP structure anomalies, frame timestamp discontinuities)
- Fake imagery (screenshot detection, error level analysis, clone detection)

### 4. Communication & Social Engineering Fraud
- Phishing attacks (fraudulent messages, fake links, impersonation)
- Romance/trust scams (emotional manipulation patterns, urgency analysis)
- Business email compromise (anomalous communication patterns, invoice diversion)
- Blackmail/sextortion (threatening communication analysis)

### 5. Financial Transaction Fraud
- Payment fraud (pattern analysis, IP geolocation mismatches, velocity checks)
- Account takeover (login anomalies, device changes, suspicious access)
- Money laundering (entity network mapping, shell company detection, unusual flows)
- Credit card fraud (BIN analysis, issuing bank validation)

### 6. App-Based Fraud
- Fake/malicious apps (fraudulent Android app detection — 91.7% accuracy)
- Permission abuse (dangerous permissions analysis)
- Icon/content mismatch (misrepresented functionality)

### 11 Contradiction Types (Engine-Specific)

The B1 Contradiction Engine detects these specific contradiction patterns:

| # | Type | Example |
|---|------|---------|
| 1 | JUDICIAL_VS_DOCUMENTARY | Sworn court statement vs. sealed document (CCT237/20 "no goodwill" vs. MOU Clause 7) |
| 2 | TEMPORAL_CONTRADICTION | Time-gap proving consciousness of guilt |
| 3 | CONSCIOUSNESS_OF_GUILT | 2+ year gap between act and sworn denial |
| 4 | PERJURY_BY_TIMELINE | Temporal proof of deliberate false oath |
| 5 | PATTERN_OF_RACKETEERING | Same fraud pattern across multiple victims (V1.0→V4.0 evolution) |
| 6 | REGULATORY_CAPTURE | Controller weaponized against operator |
| 7 | SHAM_TRANSACTION | Dual control disguised as arm's length |
| 8 | FRAUD_ON_THE_COURT | Knowingly misleading judicial proceedings |
| 9 | CORPORATE_VEIL_ABUSE | Entity separation masking unified control |
| 10 | TACIT_LEASE_VIOLATION | Rent acceptance while denying contract |
| 11 | POST_EXPIRY_ENFORCEMENT | Enforcing clause after its own expiry |

---

## 10. Constitutional Constraints

These rules are **hard-coded** in `core/Constitution.kt` as compile-time constants. They CANNOT be overridden by any prompt, instruction, or external authority.

### 15 Prime Directives

| # | Directive | Meaning |
|---|-----------|---------|
| 1 | Truth over probability | Confidence is ordinal only: VERY_HIGH / HIGH / MODERATE / LOW / INSUFFICIENT. Never percentages. |
| 2 | Evidence before narrative | Every claim cites anchors (person + page/line). If it can't cite anchors, it can't exist. |
| 3 | Mandatory contradiction disclosure | All contradictions must be logged, surfaced, and included in sealed outputs. Never hidden. |
| 4 | Determinism & repeatability | No Date.now(), no randomness, no hidden server calls. Same evidence = same output. |
| 5 | Chain-of-custody is law | Every artifact carries SHA-512, source, timestamps, device capture facts. |
| 6 | Failure-mode disclosure | If extraction fails, output states exactly what failed, where, and why. |
| 7 | Anti-coercion / anti-retaliation | Suppression, intimidation, tamper, or coercion attempts are recorded as integrity signals. |
| 8 | Non-ownership & distributed guardianship | The system cannot own truth. Constitutional changes require governed approval. |
| 9 | Triple verification mandatory | Every conclusion passes Thesis / Antithesis / Synthesis. Not optional. |
| 10 | Template immutability | Sealed templates are unmodifiable. Only new versions can be created. |
| 11 | B9 non-voting lock | B9 cannot issue verdicts. Trains, validates, red-teams only. |
| 12 | Silence Ledger | All coercion attempts permanently recorded in immutable audit layer. |
| 13 | Ordinal confidence only | No percentages. No probability scores. EVER. |
| 14 | Free for citizens & law enforcement | Hard-coded. No paywalls. No licenses required. |
| 15 | Article X hierarchically supreme | Anti-War Doctrine. Cannot be overridden by any authority. |

### Article X — Anti-War Doctrine (Hierarchically Supreme)

**Prohibited:** Lethal targeting, battlefield intelligence, military surveillance for coercion, weapons systems integration, conflict optimization, material contribution to physical harm, reconfiguration for prohibited purposes.

**Permitted:** War crimes documentation, evidence preservation in conflict zones, human rights investigations, legal accountability support, protection of civilians.

> The system may observe war — it may never participate in it.

### 7 Constitutional Contradiction Categories

These categories are hard-coded. Do NOT add or remove them:

1. Goodwill Value Claims
2. Contract Validity
3. Signature Status
4. Section 12B Arbitration
5. Compensation Demands
6. Perjury / Constitutional Court
7. Coercion & Fabricated Consent

---

## 11. Tech Stack & Dependencies

### Core Platform
- **Language:** Kotlin (business logic), Jetpack Compose (UI)
- **Build system:** Gradle with Kotlin DSL
- **Minimum SDK:** Android 8.0 (API 26)
- **Target SDK:** Android 14 (API 34)

### On-Device AI (llama.cpp via JNI)
| Component | Library |
|-----------|---------|
| LLM inference | llama.cpp b11960 (JNI bridge), 16K context, native batch ≤512 |
| Shared extraction/report/chat | LFM3-VL 2B Q4_0 (technical first choice) |
| Permissive alternative | MiniCPM5 2B Q4_K_M (Apache-2.0) |
| Below 4GB RAM | Deterministic-only; no downloadable LLM |
| Audio transcription | Whisper.cpp (offline, deterministic) |

### Forensic Libraries
| Domain | Libraries |
|--------|-----------|
| **Document** | Tesseract OCR, PDF.js (bundled fonts), MuPDF |
| **Image** | OpenCV, ExifTool (metadata), ELA analysis |
| **Video** | FFmpeg (container hash, frame hash, GOP analysis) |
| **Audio** | Whisper.cpp (transcription), voice cloning detection |
| **Device** | ADB wrapper, SEON SDK (device fingerprinting) |
| **Crypto** | SHA-512 (built-in), OpenTimestamps (blockchain anchor) |
| **Network** | B7 OJRS module (SAFLII/PACER/BAILII search) |

### Cryptographic Sealing
- SHA-512 hashing (file integrity)
- OpenTimestamps → Bitcoin blockchain anchoring
- QR code generation (zxing) for verification
- AES-256-GCM encryption (evidence vault)

### External Integrations (Optional, Flagship Only)
- SAFLII (South African legal database)
- PACER (US federal court records)
- BAILII (UK/Ireland legal database)
- CourtListener (free US case law)

---

## 12. File Structure to Build

```
com.verumomnis.forensic/
│
├── core/                           # Constitutional foundation
│   ├── Constitution.kt             # 15 Prime Directives, Article X (COMPILE-TIME constants)
│   ├── DeviceTier.kt               # RAM-based model loading (entry/mid/flagship)
│   ├── ModelLoader.kt              # llama.cpp model loading, quantization selection
│   ├── Llm.kt                      # Unified interface for one shared LFM3/MiniCPM5 model
│   └── constitutional/             # ConstitutionalValidator — CI/runtime checks
│
├── engine/                         # The 9-Brain Engine
│   ├── NineBrainEngine.kt          # Brain orchestrator, voting, quorum
│   ├── ContradictionExtractor.kt   # B1: Contradiction detection engine
│   ├── DocumentBrain.kt            # B2: Document/metadata forensics
│   ├── CommunicationBrain.kt       # B3: Chat log analysis
│   ├── BehavioralBrain.kt          # B4: Evasion/gaslighting detection
│   ├── TimelineBrain.kt            # B5: Event sequence reconstruction
│   ├── FinancialBrain.kt           # B6: Transaction analysis
│   ├── LegalMapper.kt              # B7: Statute mapping + OJRS
│   ├── AudioBrain.kt               # B8: Audio/video forensics
│   ├── GuardianBrain.kt            # B9: Constitutional enforcement + red team
│   ├── ForensicService.kt          # Main entry point: ingest → scan → seal
│   └── TripleVerification.kt       # Thesis/Antithesis/Synthesis
│
├── crypto/                         # Cryptographic sealing
│   ├── EvidenceSealer.kt           # SHA-512 + blockchain anchor + QR
│   ├── Sha512.kt                   # Deterministic hashing
│   ├── VaultEncryption.kt          # AES-256-GCM evidence vault
│   └── OpenTimestampsService.kt    # Bitcoin blockchain anchoring
│
├── forensics/                      # Specialized forensic modules
│   ├── image/                      # B2 image analysis
│   │   ├── ImageForensics.kt       # EXIF, ELA, clone, screenshot detection
│   │   └── ExifAnalyzer.kt
│   ├── video/                      # B8 video analysis
│   │   ├── VideoForensics.kt       # Container hash, frame hash, GOP
│   │   └── FrameAnalyzer.kt
│   ├── audio/                      # B8 audio analysis
│   │   ├── WhisperBridge.kt        # Whisper.cpp JNI integration
│   │   └── VoiceAnalyzer.kt        # Synthetic audio detection
│   ├── document/                   # B2 document analysis
│   │   ├── OcrProcessor.kt         # Tesseract with bundled fonts
│   │   └── PdfExtractor.kt         # Deterministic PDF parsing
│   └── device/                     # Device forensics
│       └── DeviceForensics.kt      # ADB, SEON SDK integration
│
├── model/                          # Data models
│   ├── Evidence.kt                 # EvidenceArtifact, EvidenceAtom, Anchor
│   ├── Contradiction.kt            # Contradiction, Claim, Severity
│   ├── ScanResult.kt               # Sealed scan output (feeds LLMs)
│   ├── Report.kt                   # Forensic report structure
│   ├── ActorProfile.kt             # Per-person analysis
│   ├── Timeline.kt                 # Event sequence
│   ├── Finance.kt                  # Transaction data
│   └── Ots.kt                      # OpenTimestamps data
│
├── pdf/                            # Report generation
│   ├── SealedPdfGenerator.kt       # Deterministic PDF with seal footer
│   └── SealedPageRenderer.kt       # Per-page rendering with hash
│
├── ui/                             # Jetpack Compose UI
│   ├── VerumApp.kt                 # Root composable
│   ├── VerumViewModel.kt           # State management
│   ├── Theme.kt                    # verumglobal.foundation theme
│   ├── Type.kt                     # Typography
│   ├── StoryScreen.kt              # App story / onboarding
│   ├── ChatScreen.kt               # Sealed-result chat using the shared on-device model
│   ├── ReportScreen.kt             # View sealed reports
│   ├── EmailScreen.kt              # Secure communication
│   ├── VaultScreen.kt              # Evidence vault browser
│   ├── TaxScreen.kt                # Tax analysis module
│   ├── MediaIngestor.kt            # Photo/audio/video upload
│   └── Components.kt               # Shared UI components
│
├── vault/                          # Evidence storage
│   └── EvidenceVault.kt            # Encrypted local storage
│
└── MainActivity.kt                 # Entry point
```

---

## 13. Reference Documents

Read these for deeper detail on specific components:

| Document | What It Covers |
|----------|---------------|
| **`PROMPT.md`** | The main prompt — how the app works, 15 Prime Directives, 11 contradiction types, data flow, coding rules |
| **`CONSTITUTION.md`** | Full binding constitutional governance — 8 Prime Directives, Triple Verification Doctrine, Article X, licensing |
| **`NINE_BRAIN_RULES.md`** | Brain-specific operational rules, voting table, v5.2.7 vs v6.0 comparison |
| **`B1_ENGINE.md`** | B1 Contradiction Brain — all 38 primary contradictions with Claim A/Claim B, severity algorithm, output format |
| **`B1_SOURCE_CODE.md`** | Complete 962-line contradiction engine source code — enums, dataclasses, 10 detectors, orchestrator |
| **`ONLINE_JUDICIAL_RETRIEVAL.md`** | How B7 searches court records during forensic scan, downloads sworn testimony, pairs with sealed documents |
| **`ON_DEVICE_LLM_ARCHITECTURE.md`** | One shared LFM3/MiniCPM5 model, verified artifacts, 16K runtime, deterministic-only low-memory policy |
| **`G3_HYBRID_REPORT_PIPELINE.md`** | Fifth Edition Constitution-first extraction, Gate A/B, human review, verified law, and seven release checks |
| **`IDENTITY_TRUST_SYSTEM.md`** | VITS v1.0.0 — user trust tiers, device identity, metadata fraud detection, under-text watermarks, identity QR codes |
| **`TEMPLATE_HISTORY.md`** | Template evolution from v5.1.1 to v5.2.8 — the v5.2.7 failure and v5.2.8 breakthrough documented |
| **`AGENTS.md`** | Rules for AI agents operating within the Verum Omnis framework |

---

## Signature Block

**System:** Verum Omnis Constitutional Forensic Platform  
**Version:** v5.2.8 (Contradiction Engine)  
**Document:** WHAT_THIS_APP_IS.md v1.0.0  
**Date:** 2026-07-13  
**Status:** BINDING — Master build reference

```
VERUM OMNIS
"Justice should not have a price tag. Truth can be computationally verified."
```
