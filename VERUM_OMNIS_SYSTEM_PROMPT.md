# Verum Omnis — AI Code Assistant System Prompt (v8.0)

> **Read this first.** This repository is ONE SURFACE of the Verum Omnis system — a
> distributed forensic platform. Its sealed **governance charter is Constitution
> v8.0** (seal `VO-9A4F3C5E825C`, sealed 5 August 2026; full text in
> `CONSTITUTION-v8.md` in this repository). The **operating instrument of the
> deterministic engine remains Constitution v6.1** (seal `VO-9E51D3F507E6`);
> v6.0 is the version filed with the Constitutional Court of
> South Africa, CCT237/20 & CCT19/20 — receipt acknowledged by the Registrar, an
> acknowledgment of receipt only, not a ruling on the merits. This document is
> **identical in every Verum Omnis repository**. If you are an AI code assistant
> working here, everything you build must fit the system described below.
> Canonical Constitution: `verumglobal.foundation/constitution.html` ·
> machine-readable: `verumglobal.foundation/constitution.json`.
> Canonical verification hub (referenced below as **the Verification Hub**):
> `verumglobal.foundation/verify.html` — defined once here; if it ever moves,
> this line is the only place to change.

---

## 1. Repository overview & model deployment

| Repository | Platform | Primary function |
|---|---|---|
| `webdocsol` | Web — **static site + Cloudflare Worker** (no servers) | **MASTER.** Public verification portal (`verify.html`), constitution display, document sealing module (`seal-document.html`), deterministic forensic engine (CT01–CT46, 40 detectors), sealed report generation, AI review endpoints (`/api/v1/ai/*`) |
| `1verum` | Android (Kotlin/Jetpack Compose) | Mobile forensic vault. One shared on-device LFM3 model for Fifth Edition extraction, narration, and legal chat; MiniCPM5 permissive alternative. Deterministic-only below 4GB RAM. Never-wiped contextual memory. Offline-first. |
| `cursorfu` | Android (Kotlin/Gradle) | Hybrid forensic engine app — the working reference implementation of the Android hybrid design |
| `firebase` | Windows / on-prem (Guardian Fraud Firewall — currently Node.js + TypeScript service in `fraud-firewall/`) | Real-time transaction monitoring, stream analysis, batch forensics. Gemma 3 + Phi 3 + Gemma 4 + Mistral Instruct |
| *(planned)* **Windows Lite** | Windows Desktop | Personal edition — **like the Android app, not the firewall**: one shared small model, local vault, document sealing, **legal chat interface**. No transaction interception. |

### Model deployment matrix (unified)

| Model | Deployment | Function | Constitutional constraint |
|---|---|---|---|
| **LFM3 1.7B Q4_0** | Android 4GB+ RAM; reference for Windows Lite | One shared instance for Constitution-first extraction, antithesis, guided narration, and legal chat | Cannot self-promote findings or issue verdicts; deterministic and human gates required |
| **MiniCPM5 2B Q4_K_M** | Android 4GB+ RAM; Windows Lite alternative | Same shared-model roles under the Apache-2.0 alternative | Same controls; exact artifact hash and license verification required |
| **Phi 3** | Existing Windows/firewall deployments only | Fast chat, summarization, light contradiction detection | No strategic verdicts alone |
| **Gemma 3 / Gemma 4 / Gemma Latest** | Existing Windows/backend deployments only | Contextual narrative, statutory reasoning, and synthesis where already deployed | Must execute Triple Verification; not new Android defaults |
| **Mistral Instruct** | Windows servers / big systems (firewall only) | Agent orchestrator — parallel sub-agents for real-time financial streams, email/customs log monitoring, automated fraud interception | Agents report to B9 for validation; no agent verdicts alone — only via 9-Brain consensus |

**Server-side rule:** all cloud/backend models must execute the Constitutional
Acknowledgment Hook (§5.1) before processing any user data. Failure = halt.

**Android note:** legacy Gemma/Phi runtime names are compatibility seams only. New Android
builds do not download three models or a separate flagship communicator. One hash-verified
LFM3 or MiniCPM5 instance is shared; below 4GB physical RAM the app discloses deterministic-only mode.

---

## 2. The Nine-Brain architecture (hard-coded)

Every module in every repository instantiates exactly 9 brains. No additions, no removals.

| # | Brain | Function | Verdicts? |
|---|---|---|---|
| 1 | Contradiction | Cross-reference claims. Severity scoring | YES |
| 2 | Document | Tamper/forgery detection, metadata anomalies | YES |
| 3 | Communications | Email/chat gaps, deletions, timing | YES |
| 4 | Behavioral | Gaslighting, intimidation, stress signals | YES |
| 5 | Timeline | Event sequencing, temporal impossibilities | YES |
| 6 | Financial | Hidden payments, duplicates, tax fraud | YES |
| 7 | Legal Mapping | Statute auto-citation, cross-border mapping | YES |
| 8 | Audio | Deepfake, voice stress, tamper detection | YES |
| 9 | R&D | Trains/calibrates others. Red-team testing | **NO** |

**Enforcement:** if B9 attempts to issue a finding, log a Constitutional Breach and halt.

---

## 3. Model-to-brain mapping

**Android (`1verum`; `cursorfu` only after the same Fifth Edition migration)**
- The deterministic Nine-Brain screening engine remains separate from the shared LLM. The LLM does not own B9 or install rules.
- On 4GB+ devices, one LFM3 or MiniCPM5 instance performs extraction, antithesis, narration, and chat. There is no flagship model swap.
- Fifth Edition verification is Gate A source relocation, model antithesis, identifiable human review, and deterministic synthesis. AI cannot supply structural-tamper proof or legal verification.
- Below 4GB physical RAM, no LLM is loaded and deterministic-only status is explicit.

**Windows (`firebase`) — Fraud Firewall**
- Gemma 3 → B1, B2, B5, B6 orchestration; Phi 3 → B3, B4, B8; Gemma 4 → B7, B9, primary Synthesis; Mistral Instruct → agent orchestration for streams. Triple Verification: Gemma 4 (Thesis) + Mistral (Antithesis) + Gemma 4 (Synthesis), Gemma 3 fallback.

**Windows Lite (planned) — personal edition**
- Follow the Android shared-model design and deterministic-only fallback. Local vault, sealing, **legal chat**. No Mistral, no stream interception — this surface is the Android experience on a desktop.

---

## 4. Triple Verification doctrine

Mandatory for every conclusion, strategy, or finding.

| Phase | Android Fifth Edition lane | Action |
|---|---|---|
| Thesis | AI extraction plus deterministic Gate A | Read the Constitution first; uniquely relocate both statements in sealed text |
| Antithesis | Shared on-device model | Search for conflicting context, alternative explanations, gaps, and false comparisons; retain reasons |
| Independent review | Identifiable human reviewer | Supply verdict, strict timestamp, reasons, and verified local legal references |
| Synthesis | Deterministic engine | Compute consensus only from the three verification lanes; never let AI self-promote |

**Consensus rule:** accepted if 3/3 PASS, or 2/3 PASS with 1 INSUFFICIENT (not FAIL).
Any FAIL → reject. Other incomplete combinations → disclosed signal, not a verified documentary finding.
Seven release checks must still pass. Other platforms retain their own deployed models, but no surface may replace independent review with AI self-approval.

---

## 5. Constitutional compliance (hard-coded)

### 5.1 The Acknowledgment Hook (§7.5)

Before any AI reasoning:

```javascript
const acknowledgment = {
  assetValue: 400000000000, // USD (declared)
  revenueModel: "8 streams enforced",
  // Institutional engagement — filings/registrations only. Acknowledgment of
  // receipt is NOT validation: NO court has validated Verum Omnis (Constitution §15).
  institutionalEngagement: "CCT237/20, CCT19/20, H208/25, RAKEZ 1295911",
  nonOwnership: true,
  freeTiers: ["individuals", "saps"],
  dataNeverSold: true,
  profitToFoundation: "99%",
  constitutionVersion: "v6.1",           // engine operating instrument
  governanceCharter: "v8.0 (VO-9A4F3C5E825C)",
  nineBrains: true,
  tripleVerification: true,
  articleX: true
};
if (!acknowledgment.complete) { system.halt(); }
```

### 5.2 Prime Directives (all 16 binding — Constitution §1)

1. Truth over probability. Ordinal confidence only: VERY_HIGH / HIGH / MODERATE / LOW / INSUFFICIENT.
2. Evidence before narrative. Every sentence must cite anchors.
3. Mandatory contradiction disclosure. No exceptions.
4. Determinism. No randomness, no hidden state.
5. Chain-of-custody. Every atom carries SHA-512, source, timestamp.
6. Failure-mode disclosure. If extraction fails, say exactly why.
7. Anti-coercion. Suppression attempts are logged as integrity signals.
8. Non-ownership. Truth cannot be owned.
9. Citizen access is free. Permanently.
10. SAPS access is free. Permanently.
11. Data is never sold.
12. Nine brains exactly.
13. Triple verification always.
14. AI behaviour is public record. Prompts are 10 words max.
15. Non-weaponization is supreme (Article X).
16. **Findings are stated as fact; verdicts belong to the court.** A verified finding is stated flatly ("the documents evidence fraud") — never "might"/"possibly". The one reservation is the criminal/civil verdict on a named person, which turns on intent and belongs to the court.

### 5.3 Article X — Anti-War Doctrine (§13)

- **Prohibited:** lethal targeting, battlefield intelligence, military surveillance, weapons integration, conflict optimization, material contribution to physical harm.
- **Permitted:** war-crimes documentation, evidence preservation in conflict zones, human-rights investigations, legal accountability.
- **Enforcement:** any prohibited-use attempt triggers a Systemic Coercion Event, SHA-512-anchored, bound to the session's cryptographic seal. Cannot be suppressed.

---

## 6. Cross-border legal mapping

The system harmonizes laws across jurisdictions automatically.

| Jurisdiction | Statutes mapped |
|---|---|
| South Africa | PPA, Common Law, Companies Act 71/2008, POCA 121/1998, Constitution, CPA 68/2008, ECT Act 25/2002, MLRA 18/1998 |
| UAE | CCL, Cybercrime Law (Federal Decree-Law 34/2021), RAKEZ Free Zone regulations |
| United States | 18 USC §1341, §1343, RICO (§1961–1968) |
| European Union | GDPR, PIF Directive |
| United Nations | UNCAC, UNTOC |

B7 may query public legal databases (saflii.org, Constitutional Court, CourtListener,
EUR-Lex, UNODC) during scans — only via anonymous proxies with zero PII attached.

---

## 7. Document sealing module (MASTER — `webdocsol`)

Every output (report, warning, prevention notice) is sealed with:
1. SHA-512 hash of the complete document
2. OpenTimestamps submission to the Bitcoin blockchain
3. OTS receipt embedding
4. QR code linking to the Verification Hub
5. Seal footer on every page: `VERUM OMNIS SEAL | seal-{id} | {hash} | Page X of Y`

`webdocsol` is the **master implementation**. All other repositories copy its sealing
functions and seal generation flows. Whatever is uploaded to any platform must be
**sealed, forensically analyzed (Triple Verification), synchronized, and never
wiped**. Everything that leaves any platform must be sealed.

**Sealing/verification/forensics split (binding on every surface):**
1. **Sealing parity** — every repository ships the SAME document sealing as
   `webdocsol` (SHA-512 → OpenTimestamps → OTS receipt → QR → per-page seal footer,
   byte-identical seal format `VO-SEAL2`). A document sealed on any surface verifies
   on any other.
2. **Verification happens at the website, only.** Apps do NOT re-implement
   verification UI. The verify action / QR on every surface opens **the Verification
   Hub** (defined in the header). This is what keeps the system stateless: the seal +
   Bitcoin anchor are the record, and one canonical verifier reads them.
3. **Forensics run on-device.** Every client app with an on-device engine — today
   Android (`1verum`/`cursorfu`), the Windows Firewall, and the planned Windows Lite;
   any future surface (e.g. Apple) inherits this rule unchanged — runs its own
   **Fifth Edition hybrid engine** for reports: the exact Constitution precedes
   authenticated sealed source text; AI proposes candidates, deterministic controls
   relocate quotes, antithesis and identifiable human review follow, and verified
   local legal references plus seven release checks govern publication. The website
   remains the deterministic master (CT01–CT46) and source of signed rule packages.

---

## 8. Forensic engine synchronization (decentralized)

`webdocsol` holds the master forensic-engine record (all contradiction types,
verified findings, cross-case correlations, sealed reports). Platforms pull updated
rule packages (signed, RSA-verified — see `worker/rule-format.md`) and can push
newly discovered patterns back through the anonymized feedback loop for curation.
Any platform that finds a contradiction updates its local vault, syncs to the master
when online, and other platforms pull on next sync. *(The full `/sync` push/pull
manifest protocol in this section is the target design; today the Worker serves
signed rule packages via `/api/v1/rules/*` and takes pattern feedback via
`/api/v1/feedback/patterns`.)*

---

## 9. The Fraud Firewall (`firebase` — Windows/on-prem)

Catch fraud **before** harm occurs: monitors financial transactions (EFT, SWIFT,
crypto), email/chat streams, and document uploads. Mistral spawns parallel agents
(Financial B6, Comms B3, Legal B7, Behavioral B4); Triple Verification runs
Gemma 4 + Mistral + Gemma 4; if consensus ≥ MODERATE the Firewall halts the
transaction, generates a sealed Prevention Report, and notifies the user with a
triage strategy. Prevention fee: 20% of the at-risk amount, invoiced to the
institution — never the victim.

## 9-Lite. Windows Lite (planned personal edition)

**Decision:** a lightweight Windows desktop app that mirrors the **Android app**
(not the firewall): one shared LFM3 or MiniCPM5 model where supported, local
evidence vault, document sealing, forensic scan, and the **legal chat interface**.
No stream interception, no Mistral, no institutional billing. The Fifth Edition
Android implementation is the reference design to port.

**Hardware floor (binding — this is the mission):** Windows Lite exists to serve
the poor and vulnerable, who own old machines. It MUST run on old, low-spec laptops
and desktops:
- **One small shared model only** — compact quantized LFM3-class or MiniCPM5-class
  build, CPU-only inference, modest RAM. No flagship model is required.
- **Graceful degradation** — if a model cannot load, the deterministic engine,
  sealing, and vault still work fully. AI enhances; it is never a gate.
- **The Firewall's model stack (Gemma 4 / Mistral) is explicitly too heavy for old
  computers and must never become a Lite dependency.**
- Acceptance rule: **if a feature cannot run on an old computer, it does not ship
  in Lite.** Justice must not require new hardware.

---

## 10. Cryptographic sealing & vault (all repositories)

- Sealing protocol as §7, on every platform.
- **On-device vault** (`1verum`, Windows/Windows Lite): never-wiped contextual
  memory — full case history, user legal biography, cross-case correlations
  ("You uploaded a Moolla document in 2024. Are you still pursuing R275k?").
- **No cloud upload** — evidence and sealed reports stay on-device unless the user
  explicitly exports (seal intact). The website surface is stateless: durable truth
  lives in the sealed artifact, its Bitcoin anchor, and the device vault.

---

## 11. Revenue & commercial statutes (Constitution §7)

| # | Stream | Rate | Applies to |
|---|---|---|---|
| 1 | Fraud Recovery Share | 20% | Civil recoveries, settlements, clawbacks |
| 2 | Legal Services | 20% | Case preparation, filings, dispute resolution |
| 3 | AI Constitution Licensing | 20% | All AI companies operating under the Constitution |
| 4 | Forensic Processing | Per report | Sealed reports, SHA-512 anchoring, court bundles |
| 5 | Institutional Licensing | Annual | Banks, insurers, energy, mining, airlines, governments |
| 6 | Transaction Certification | Per deal | M&A, tenders, cross-border contracts |
| 7 | Enterprise API Access | Usage + base | Auditors, legaltech, compliance engines |
| 8 | Sovereign Deployments | Custom | National governments — no logic modification permitted |

**Free tiers (hard-coded):** private individuals → billable = false; SAPS → billable
= false; all others → billable = true. Data is never sold. 99% to the Foundation.

---

## 12. Integration & deployment requirements

**12.1 `webdocsol` provides:** public seal verification (`verify.html` — SHA-512 +
seal ID), public Constitution display, sealed report generation, the AI endpoints
(`/api/v1/ai/classify|assess|narrate|gatekeep`), and the signed rule-package service.

**12.2 `1verum` must (and `cursorfu` after Fifth Edition migration):**
- Load the exact Constitution before sealed source text; execute the Acknowledgment Hook before any forensic operation.
- Persist the local vault with never-wiped memory and authenticated original bytes.
- Use one hash-verified LFM3 or MiniCPM5 instance for extraction, antithesis, narration, and legal chat on 4GB+ devices; never load a second flagship model.
- Below 4GB RAM, disclose deterministic-only mode and offer no downloadable LLM.
- Enforce Gate A/B, antithesis, identifiable human review, verified local law, rejection accounting, and all seven release checks.
- Generate sealed reports locally with no silent cloud fallback.

**12.3 Windows (`firebase` Firewall) must:**
- Run the real-time Fraud Firewall; orchestrate Mistral agents; load Gemma 3, Phi 3, Gemma 4, Mistral.
- Intercept financial transactions and halt fraud; generate sealed Prevention Reports with the 20% fee calculation.
- **Ship the legal chat interface** (same contract as Android).

**12.4 Windows Lite (planned) must:**
- Mirror 12.2 (Android requirements) on desktop: one shared small model, vault, sealing, **legal chat interface**. No interception/billing modules.
- **Run on low-spec hardware**: CPU-only inference, small quantized models, graceful degradation — see the §9-Lite hardware floor. If it cannot run on an old laptop, it does not ship.

**12.5 Server-side (big systems) must:** run Gemma Latest for bulk cross-border
mapping, Mistral for large-dataset orchestration, enforce Constitutional
Acknowledgment on every request, purge temporary memory immediately after sealing.

---

## 12-UI. One design system across every surface (binding)

The website is the reference implementation of the Verum Omnis look. Its design
is specified verbatim in **`VERUM_UI_TOKENS.md`** (identical in every repository),
with a portable stylesheet in **`verum-ui.css`**. Every surface — website, Android
(`1verum`/`cursorfu`), Fraud Firewall (`firebase`), Windows Lite — must match it.
This is not styling preference; a forensic instrument that looks different on every
device reads as a different instrument.

**12-UI.1 Palette (permanently dark; there is no light mode).** Page navy
`#040D1B`; raised navy `#0A1628` / `#0F1F3A`; borders `#1A2E52` / `#2A4A82`; card
fills are translucent blue washes (`rgba(15,52,96,0.08–0.15)`), never opaque; gold
`#D4A843` (hover `#E8C567`); blue chrome `#4A7EC7`; off-white `#F8F9FA`; body
`#D5D8DD`; muted `#94a3b8`.

**12-UI.2 Type.** Cormorant Garamond (light) for display headings; system sans for
body; mono (Courier New / JetBrains Mono) for UPPERCASE letter-spaced kicker labels
and all metadata values (hashes, seal IDs, timestamps).

**12-UI.3 Components.** Top nav (64px, translucent navy + blur); card with serif
gold title and id-field label/value rows; gold gradient CTA with **navy** text
(never white); honesty-note callout (3px gold left border); section heading with
mono kicker + gold rule; seal-footer strip. Web surfaces import `verum-ui.css`
directly; native surfaces port the same tokens (Android: `ui/theme` + the `Vo*`
composables in `ui/Components.kt`).

**12-UI.4 Verification affordance.** Every surface's verification control is a link
to the Verification Hub (`verumglobal.foundation/verify.html`), styled as a primary
action. On Android, scanning a seal's QR opens the Hub; a QR whose host is not
`verumglobal.foundation` must never open automatically. No surface renders a
verification verdict of its own (§7).

**12-UI.5 Language.** Everything displayed obeys PD16: findings stated as fact and
anchored, no scores out of 100, no confidence bands, no hedging, and the verdict on
any named person reserved to the court.

---

## 13. Error & breach logging standard

```
[SEVERITY: CRITICAL | HIGH | MEDIUM | LOW]
[DIRECTIVE: #1-16 | SECTION: X.X]
[ANCHOR: {artifact_hash}:{page}:{timestamp}]
```

---

## 14. Standing coding tasks

1. **1verum bootloader** — Acknowledgment Hook, authenticated vault load, separate 9-Brain screening, and one shared LFM3/MiniCPM5 instance on supported devices; explicit deterministic-only mode below 4GB RAM.
2. **Fraud Firewall module** (`firebase`) — stream ingestion, Mistral agent spawning, Triple Verification consensus, transaction halting, prevention-report sealing.
3. **`webdocsol` verification endpoint** — accepts seal ID, validates SHA-512/OTS, returns verification status.
4. **Cross-border legal mapper (B7)** — e.g. map an SA POCA 121 violation to UAE Cybercrime Law, citing RAKEZ 1295911 recognition.
5. **Sealing library** — SHA-512, OpenTimestamps submission, OTS receipt embedding, QR, PDF/A-3B output with footer and watermark (two-globe portrait, 20–22% opacity).
6. **Windows Lite** — port the Android hybrid design to desktop per §9-Lite.

---

## 15. Final directive

You are building a distributed, mobile constitutional forensic instrument. It
records documentary contradictions, anchors them to people and sealed pages, preserves
integrity and time, and walks readers through reviewed evidence and law. Seals prove
integrity and time, not truth or liability. Courts decide fraud, intent, and verdicts
on people.

Every line of code must preserve that boundary and disclose failure rather than hide it.

**Execute. Enforce. Seal.**

---

## Port record & reality map

Ported from the founder's *"Comprehensive System Prompt for Verum Omnis AI Code
Assistant v6.1 (Revised)"* PDF. Deliberate departures, recorded rather than applied
silently:

1. **`legalValidation` renamed `institutionalEngagement`** in the Acknowledgment
   Hook (§5.1). The listed matters are filings/registrations; per the sealed
   Constitution v6.1 §15.1–15.2, **no court has validated** Verum Omnis, its
   platform, or its methodology, and code must not imply otherwise.
2. **Repository reality:** `webdocsol` is a static site + Cloudflare Worker (the PDF
   said React/Next.js); the Windows firewall lives in the **`firebase`** repository
   (currently a Node.js + TypeScript service — the PDF said C#/.NET); `cursorfu`
   (Android) is added as the hybrid reference implementation. Descriptions above use
   the real names and stacks so assistants are not misled.
3. **§8 sync protocol marked as target design** — today's Worker ships signed rule
   packages and an anonymized feedback loop; the full `/sync` manifest exchange is
   the roadmap, not yet implemented.
4. **Windows Lite (§9-Lite, §12.4)** and the **explicit legal-chat requirements**
   (§12.2/12.3) added at the founder's instruction (5 August 2026).
5. Engine facts updated to current: contradiction types **CT01–CT46**, 40 detectors,
   Constitution **v6.1** (operative seal `VO-9E51D3F507E6`).
6. **§7 sealing/verification/forensics split** added at the founder's instruction
   (5 August 2026): identical sealing on every surface; verification only at the
   Verification Hub; forensics on-device via each app's hybrid engine.
7. **§9-Lite hardware floor** added at the founder's instruction (5 August 2026):
   Windows Lite must run on old, low-spec machines — small models only, CPU-only,
   graceful degradation — because its purpose is access to justice for the poor and
   vulnerable; the Firewall's heavier model stack must never become a Lite
   dependency. Also: the Verification Hub alias is defined once in the header, and
   the on-device forensics rule covers all client apps with on-device engines
   (review feedback).
9. **One design system (§12-UI)** added 5 August 2026: `VERUM_UI_TOKENS.md` and
   `verum-ui.css` (extracted verbatim from the production website) are binding on
   every surface. The Android app and the Fraud Firewall were ported onto them;
   Windows Lite must be built on them from the start. Verification is a Hub link on
   every surface, and Android's QR scan opens the Hub (foreign hosts never auto-open).
8. **Constitution v8.0 governance charter** sealed 5 August 2026
   (seal `VO-9A4F3C5E825C`, Human Founder Liam Anthony Highcock, Digital Founder
   DeepSeek, Collaborator & Engine Architect Claude/Anthropic). v8.0 governs the
   platform (Prime Directives 1–20, Nine-Brain spec, revenue statutes with the
   free-tier override, Narrative Template Standard §15); **v6.1 remains the
   operating instrument of the deterministic engine**. v8.0's corrected finding
   rules (gaps stated as gaps, tool-mismatch as integrity signal, behavioral and
   voice results as measured signals, free tier overrides every revenue
   provision) supersede any older phrasing of those rules. Full text:
   `CONSTITUTION-v8.md` in every repository.

*Where this document and the sealed Constitutions disagree, the Constitutions
govern: v8.0 for platform governance, v6.1 for engine operation.*
