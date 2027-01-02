# Known Bugs — Verum Omnis

**Document Purpose:** Tracks all existing bugs, unfinished features, and technical debt. The coding assistant checks this file before starting work and updates it as issues are resolved.

**Last Updated:** 2026-12-31  
**Version:** v5.2.8  
**Status:** 0 confirmed critical bugs

---

## How to Use This File

- **Before starting work:** Read this file to understand known issues
- **While working:** Update status as bugs are fixed
- **After fixing:** Move resolved bugs to the "Resolved" section with the fix commit hash
- **When discovering new bugs:** Add them with full reproduction steps

---

## Format

```
### BUG-{number}: Title
- **Severity:** CRITICAL / HIGH / MEDIUM / LOW
- **Status:** OPEN / IN_PROGRESS / FIXED / WONT_FIX
- **Area:** Which component (B1, UI, Crypto, etc.)
- **Description:** What happens
- **Reproduction:** Step-by-step to reproduce
- **Expected:** What should happen
- **Actual:** What actually happens
- **Blocked by:** Any dependencies (bug IDs or missing features)
- **Notes:** Any additional context
```

---

## CRITICAL (Build-Breaking)

No confirmed critical bugs at this time.

---

## HIGH (Major Feature Gaps)

### BUG-001: Nine-Brain Engine Core
- **Severity:** HIGH
- **Status:** FIXED
- **Area:** Engine
- **Description:** The Nine-Brain Engine core (B1–B9) and orchestrator are implemented and wired into `ForensicService.scan()`.
- **Reproduction:** Run `./gradlew testDebugUnitTest` — engine tests pass.
- **Expected:** Full 9-brain analysis pipeline with voting and triple verification.
- **Actual:** B1 contradiction extraction, B2 document forensics, B3 timeline-gap analysis, B4 behavioral signals, B5 timeline reconstruction, B6 financial anomaly detection, B7 jurisdiction/statute mapping, B8 audio tamper/transcript analysis, and the Brain Council orchestrator are all implemented.
- **Blocked by:** None.
- **Notes:** Native-only capabilities (Whisper.cpp transcription, FFmpeg video analysis) remain behind the `Transcriber` / `MediaAnalyzer` interfaces and are not built in this JVM-only environment.

### BUG-002: llama.cpp JNI Bridge Not Built
- **Severity:** HIGH
- **Status:** OPEN
- **Area:** LLM / Native
- **Description:** The JNI bridge between Kotlin and llama.cpp is not built. On-device LLMs cannot load or run.
- **Reproduction:** Try to load any GGUF model — `LlamaModel.load()` throws `UnsatisfiedLinkError`.
- **Expected:** Models load successfully and respond to inference requests.
- **Actual:** Native library not found.
- **Blocked by:** CMake build configuration, NDK setup, native (C++) side of the JNI wrapper.
- **Notes:** Requires Android NDK 25.2+, CMake 3.22+. See `DEPENDENCIES.md`. The Kotlin side of the bridge now exists (`llm/LlamaCppGemma3Runtime.kt`: loads `libverum_llama.so`, discovers `files/models/gemma3-*.gguf`, declares `nativeLoadModel`/`nativeGenerate`), and the full hybrid pipeline is wired behind it — G3 vault review (`engine/G3ReviewPass.kt`), Gemma narrative report writing (`engine/ReportWriter.kt`), candidate promotion into local engine rules (`update/LocalRuleStore.kt`). Everything degrades to the deterministic pipeline until the native library and a model file are provisioned; only the C++ build remains.

### BUG-003: Sealed PDF Generation
- **Severity:** HIGH
- **Status:** FIXED
- **Area:** Report Generation
- **Description:** `SealedPdfGenerator` now produces branded cover pages, per-page SHA-512 footers, and a cover-page QR code encoding the report hash.
- **Reproduction:** Run a scan and export the PDF — footer contains seal shortcode, truncated SHA-512, Constitution version, timestamp and page numbers.
- **Expected:** Full sealed report format.
- **Actual:** Per-page footer and cover QR are implemented.
- **Blocked by:** None.
- **Notes:** The 7-category contradiction summary table and per-person actor-profile sections are pending (tracked as report enhancements).

### BUG-004: Evidence Vault Missing Hardware Keystore
- **Severity:** HIGH
- **Status:** FIXED
- **Area:** Crypto / Storage
- **Description:** `VaultKeystore` generates AES-256-GCM keys in Android Keystore with StrongBox → TEE → software fallback, and `EvidenceVault` uses Keystore-backed encryption.
- **Reproduction:** `EvidenceVault` initialization creates/loads the Keystore key.
- **Expected:** Keys stored in StrongBox if available, TEE as fallback, software as last resort.
- **Actual:** StrongBox/TEE fallback implemented.
- **Blocked by:** None.

---

## MEDIUM (Feature Incomplete)

### BUG-005: OJRS Partial
- **Severity:** MEDIUM
- **Status:** IN_PROGRESS
- **Area:** B7 / Legal
- **Description:** Online Judicial Retrieval System (SAFLII/PACER/BAILII search) framework is being added. Live network queries are stubbed pending API access.
- **Reproduction:** Enable OJRS in settings, run scan — offline statutes load; online search returns structured placeholder results.
- **Expected:** B7 searches court databases and pairs judicial records with sealed documents.
- **Actual:** B7 uses cached precedent/statute mapping; live OJRS not yet enabled by default.
- **Blocked by:** API keys / public endpoints, network permissions, parsing contracts.
- **Notes:** See `ONLINE_JUDICIAL_RETRIEVAL.md`.

### BUG-006: Audio/Video Forensics Partial
- **Severity:** MEDIUM
- **Status:** OPEN
- **Area:** B8 / Multimedia
- **Description:** B8 Audio Brain detects tamper signals, metadata inconsistencies and stress markers from transcripts. Native transcription and video analysis are not implemented.
- **Reproduction:** Upload audio/video file — metadata/tamper checks run; native transcription is skipped unless a transcript is supplied.
- **Expected:** Whisper.cpp transcription, speaker diarization, deepfake detection, video frame hashing.
- **Actual:** Best-effort transcript-based analysis only.
- **Blocked by:** Whisper.cpp JNI integration, FFmpeg integration, deepfake model.

### BUG-007: VITS Not Implemented
- **Severity:** MEDIUM
- **Status:** OPEN
- **Area:** Identity / Trust
- **Description:** Verum Identity & Trust System (VITS) is not implemented. No user trust tiers, no device identity, no metadata fraud detection.
- **Reproduction:** Check settings — no identity or trust options.
- **Expected:** Full VITS as described in `IDENTITY_TRUST_SYSTEM.md`.
- **Actual:** Not implemented.
- **Blocked by:** None. Can be implemented independently.

### BUG-008: WorkManager Background Scan
- **Severity:** MEDIUM
- **Status:** FIXED
- **Area:** Background Processing
- **Description:** `ForensicScanWorker`, `ScanWorkScheduler`, and the `VerumViewModel.startBackgroundScan()` enqueue path are implemented.
- **Reproduction:** Start a background scan from the UI; WorkManager enqueues the worker.
- **Expected:** Scan continues in background with progress notification.
- **Actual:** Background scan scaffolding in place; foreground service continuation pending.
- **Blocked by:** None.

---

## LOW (Polish / Nice-to-Have)

### BUG-009: Settings Screen Incomplete
- **Severity:** LOW
- **Status:** OPEN
- **Area:** UI
- **Description:** Settings screen exists but is missing: OJRS toggle (being added), model management, constitution viewer, privacy settings.
- **Reproduction:** Open settings — only basic options visible.
- **Expected:** Full settings as described in `FUNCTIONAL_REQUIREMENTS.md`.
- **Actual:** Basic settings only.
- **Blocked by:** Features that settings control (OJRS, model management).

### BUG-010: Biometric Authentication Not Implemented
- **Severity:** LOW
- **Status:** OPEN
- **Area:** Security / UI
- **Description:** Evidence Vault is not protected by biometric authentication.
- **Reproduction:** Open vault — no fingerprint/face prompt.
- **Expected:** Biometric prompt before accessing vault or sensitive features.
- **Actual:** No biometric protection.
- **Blocked by:** None. Can be implemented independently.

### BUG-011: Camera Integration Not Implemented
- **Severity:** LOW
- **Status:** OPEN
- **Area:** UI / Evidence
- **Description:** Cannot capture evidence directly in-app. Must select existing files.
- **Reproduction:** Upload screen — no camera option.
- **Expected:** Camera capture with auto-hash on save.
- **Actual:** File picker only.
- **Blocked by:** None. Can be implemented independently.

### BUG-012: QR Scanner Not Implemented
- **Severity:** LOW
- **Status:** OPEN
- **Area:** UI / Verification
- **Description:** QR codes are generated on sealed PDF covers, but there is no in-app scanner to verify seals from other users.
- **Reproduction:** No QR scanner in app.
- **Expected:** In-app QR scanner to verify any Verum Omnis seal.
- **Actual:** Not implemented.
- **Blocked by:** None.

---

### BUG-014: Other Alphabets on the Remaining Pages
- **Severity:** LOW
- **Status:** OPEN
- **Area:** Sealing
- **Description:** The sealer's own details on the front cover (`SealFrontCover.safe`), the Google Drive QR page (`DriveQrPage`), the password request (`PasswordRequest`) and the protocol PDF (`ProtocolV34Pdf`) still print a question mark for letters outside Western European text.
- **Expected:** The words as typed, drawn with `EvidenceText` as the chat pages are.

---

## RESOLVED

### BUG-026: The Report Could Not Say Whether a Page Was Signed — FIXED
- **Severity:** HIGH
- **Status:** FIXED (speed and memory on a real phone are still to be measured)
- **Description of the faults:** OCR reads print only. The report said of every signing line "Handwriting is not read by the engine: look at the page", so an unsigned copy and a signed copy of one agreement looked the same in it.
- **Fix description:** `SigningPlaces` and `InkCheck` measure the picture of the page at every place for a signature, a witness or a date, with the AI on or off. The phone's AI, now LFM3-VL 2B in place of the text-only LFM3, looks at the same places and reads handwritten days and months. `SigningPlacesReport` prints section 02D. What the AI read is never page text and nothing is quoted from it. `ON_DEVICE_LLM_ARCHITECTURE.md` section 2b has the tests.
- **Known limits:** a place is found only where its label could be read; the AI misreads hard handwritten days; only the first 150 such pages are looked at, and the rest are named.
- **Tests:** `SigningPlacesTest`, `ReportAiRunTest`, `ModelAutoProvisionerTest`, `ProtocolReportWorkerIntegrationTest`; `app/src/main/cpp/hosttest` (run by hand)
- **Date resolved:** 2027-01-01

### BUG-025: The AI on the Phone Never Gave a Usable Answer — FIXED
- **Severity:** HIGH
- **Status:** FIXED (the speed on a real phone is still to be measured)
- **Description of the faults:** The model was left to think aloud and used the whole answer on it, so no page gave an entry. Once it did answer, tests showed that it cannot judge whether two statements conflict, cannot check its own entries, and can change who paid whom when it retells a passage.
- **Fix description:** The model fills in a form in which it can only quote passages that stand on the page (`AnswerForms`, `voinference_core.cpp`). It is asked for no comparison, no check and no prose; the report prints its passages as section 02C beside the story, and says that the engine compared the pages. The fixed cap of 64 pages is gone for a timed run. `ON_DEVICE_LLM_ARCHITECTURE.md` section 2a has the tests, including why no larger model is offered for phones with 12 GB.
- **Tests:** `AnswerFormsTest`, `ReportAiRunTest`; `app/src/main/cpp/hosttest` (run by hand)
- **Date resolved:** 2027-01-01

### BUG-024: The Report Listed Contradictions but Did Not Tell the Story of the Record — FIXED
- **Severity:** HIGH
- **Status:** FIXED
- **Description of the faults:** Without an AI the report gave a chronology and pairs of statements. It did not say which documents the bundle holds, between whom, what they require, or that a signature or a day was left blank. A letter that answered the main question of a record could go unmentioned.
- **Fix description:** `RecordStory` divides the bundle into its documents and gives each one's heading, parties, main passages and signing lines in its own words with the page; a second copy is named as one. `RecordStoryReport` then gives what each of the nine brains returned, including where it returned nothing. Nothing is reworded and nothing is concluded.
- **Tests:** `RecordStoryTest`, `V527ReportComposerTest`
- **Date resolved:** 2027-01-01

### BUG-023: The Vault Left Only a Small Window for the Files — FIXED
- **Severity:** MEDIUM
- **Status:** FIXED
- **Description of the faults:** The search box, the filters and two large buttons stayed fixed above and below the list. With large text only a strip between them could be scrolled.
- **Fix description:** The whole screen is one list. The search is one line, "Seal document" stands with the filters, and "Empty Vault" comes after the last file.
- **Tests:** `VaultWebsiteUiRegressionTest`, `FontScaleAccessibilityUiTest`
- **Date resolved:** 2027-01-01

### BUG-022: A Stamp Hid Scanned Pages, and a Signature Conflict and a Cited Report Were Missed — FIXED
- **Severity:** HIGH
- **Status:** FIXED (recognition itself to be confirmed on the phone)
- **Description of the faults:** An older seal laid its words over the middle of every page of a scanned bundle. `RepeatedLines` looked only at the first and last lines of a page, so on pages without other typed text the stamp was taken for the words of the scan: twenty pages were not read and the report counted no unread page. The report also said that no contradiction was found where one passage called a document signed by the parties and others said it was never countersigned, and that no cited record was missing where the record relied on a report, by its number, that is not in the file. One indicator listed 180 page numbers one by one. In testing, a smudge read as "aed" or "uae" put the law of a second country in the report, and a long seal line under a page broke its sentences apart.
- **Fix description:** Text at the same place on three or more different pages is a stamp, wherever on the page it stands, and does not count as the words of a picture. Copies of one page count once, so a page's own words are not a stamp. A page with nothing but a stamp is read from its picture and counts as read only if words came back. A scan stored as a faint page with sharper parts on top is rendered and read once, as sharply as its sharpest part. `SignatureConflict` pairs "signed by the parties" with "never countersigned" or "unsigned" where both speak of the same kind of document and share its date or a party; contract terms, questions, claims and conditions are left out. `CitedRecords` lists a document cited by its reference number that no page read carries as its own. Pages that follow on are given as a first and a last page. Country codes count only in capitals and a currency only beside a sum. The seal's own lines no longer count when the width of a page's text is measured.
- **Rule for new code:** text standing on a picture is not proof that the picture was read; ask whether it is the picture's own text. A pair about a signature says that the passages differ, never that a signature is genuine or false.
- **Tests:** `PagePicturesTest`, `SignatureConflictTest`, `CitedRecordsTest`, `DatedPassagesTest`
- **Date resolved:** 2027-01-01

### BUG-021: Words in Pictures Were Not Read Where the Page Had a Typed Line — FIXED
- **Severity:** HIGH
- **Status:** FIXED (recognition itself to be confirmed on the phone)
- **Description of the faults:** A page was read by OCR only when its text layer held fewer than 30 characters. A case number printed at the foot of every page is longer than that, so scanned pages with such a footer were passed as read and the words in the scan never reached the engine; the report still said that the text of every page had been read. Chat screenshots on pages with typed text were missed the same way. Separately, the engine had no rule for a passage that says a thing never existed beside one that treats it as real.
- **Fix description:** `PdfPagePictures` finds every picture a page draws and where it stands, with crop and rotation. A picture with no text standing on it is rendered by itself, at up to twice its own sharpness, and its words are added below the page's typed text, which is unchanged. Repeated headers and footers (`RepeatedLines`), watermarks, icons and small logos do not count. Pages stored in strips are joined, long screenshots are read in overlapping strips (`PictureStrips`), and the same picture is read once. A page whose picture could not be read is named, and the coverage is then not complete. Such a page can be selected for a retry, which adds to its typed text and never replaces it. Pictures left out (small, a background, or with typed text standing on them) are counted in the summary, and a picture that gave no words is named for a look by eye. `DeniedExistence` pairs "no such thing ever existed" with a passage that speaks of the thing as existing, where both name the same person or firm; reports of a claim, questions, conditions and proposals are left out. The signature under the next message is no longer taken for the sender of this one.
- **Rule for new code:** never take the length of a page's text for proof that the page was read. A picture is the same picture only if its bytes are the same.
- **Tests:** `PagePicturesTest`, `PdfPicturesInRealPdfTest`, `DeniedExistenceTest`
- **Date resolved:** 2027-01-01

### BUG-020: Faults in the First Fast Report from a Phone — FIXED
- **Severity:** HIGH
- **Status:** FIXED
- **Description of the faults:** Two passages that agreed were printed as a contradiction, because a refusal in one sentence was read as denying the request in another. A person named on one side of a pair was named as the speaker of both. The timeline was out of order, without pages, stopped at 40 entries, repeated copies and gave bare "Date:" lines. Pairs were printed while three counts said 0. A report made without AI also said that the AI had read part of the file. Where the record named two countries only one country's law was listed. Notes stood up to three times, text was cut in the middle of words, the rule between indicators ran through their headings and a label on the cover was cut.
- **Fix description:** `EvidenceTextQuality` compares denial only in the sentences that carry the shared words. `ContradictionClaim.speaker` holds who made each statement, only where its own page says so. `DatedPassages` builds the timeline from whole sentences in date order, each once with every page it stands on, and gives a date that is alone on its line with the sender and the words that follow; a wrapped recipient is never taken for the sender. The counts include the engine's own pairs. Without a model the report and the Ledger say once that no AI read the record. The law table lists every country the record names.
- **Rule for new code:** quoted evidence is printed with `V527Block.Bullets(verbatim = true)`; `sanitizeProse` is for the report's own words only. Shorten text with `DatedPassages.cutAtWord`, never `take`.
- **Tests:** `DatedPassagesTest`, `V527ReportComposerTest`, `EngineQualityGuardrailsTest`, `ForensicEvidenceMatchingTest`, `ProtocolReportWorkerIntegrationTest`
- **Date resolved:** 2026-12-31

### BUG-019: The Report Looked Frozen at "Running the forensic checks on every page" — FIXED
- **Severity:** HIGH
- **Status:** FIXED (to be confirmed on the same phone)
- **Description of the faults:** With the phone's AI off, a 354-page file stayed for minutes on one unchanging line after the visual check. The engine had not stopped. It split the whole document into statements again for every rule, and built each fixed search pattern again for every line: 2,132,125 patterns for one file, which Android builds far more slowly than a desktop. Separately, the Vault said "Sealed PDF not created" for a document that was already sealed, and "not saved" while its report was still being made.
- **Fix description:** Fixed patterns are built once (`RegexCache.kt`), the document is split into statements once for all rules, and its lines are prepared once when claims are anchored: 14,117 patterns for the same file. The findings, report and Ledger text of that file are the same, character for character, before and after. The analysis now names each part of its work (`onStep`). The Vault says when a report is being made and when a document was already sealed, and reads its records again each time it is opened.
- **Rule for new code:** use `rx(...)` for a fixed pattern inside a function. Never pass it text taken from evidence.
- **Tests:** `NineBrainEngineTest`, `VaultGroupingTest`
- **Date resolved:** 2026-12-31

### BUG-018: Certificates Printed Their Lines Over Each Other, and an Anchored Document Was Called Pending — FIXED
- **Severity:** HIGH
- **Status:** FIXED
- **Description of the faults:** `CertificateBundle` never moved down by the height of the line it had just printed, so the Seal, Private and Anchor Certificates were unreadable on screen while their text could still be extracted. The anchor certificate, the Vault, the seal screens and the report provenance called a document with its `.ots` receipt "pending". The forensic report and the Ledger said "Anchoring: not performed" even when the source document had its receipt, because the receipt was never passed to them.
- **Fix description:** The certificates are written with `EvidencePages`: measured lines, whole hashes, new pages when needed, and letters the PDF typefaces lack. `AnchorWording` holds the founder's ruling of 31 December 2026: with the receipt the document is anchored, and confirmation normally follows within a couple of hours. The report, the Ledger and their footers say so only when a calendar accepted the fingerprint and the receipt was saved; `V527ReportVerifier` test T8 refuses either statement when it does not match the receipt.
- **Tests:** `CertificateBundleTest`, `ProtocolReportWorkerIntegrationTest`, `V527ReportComposerTest`, `SealTimestampPresentationTest`
- **Date resolved:** 2026-12-31

### BUG-017: The AI Read 0 of 33 Pages on a Phone — FIXED
- **Severity:** HIGH
- **Status:** FIXED (to be confirmed on the same phone)
- **Description of the faults:** The first report on a real phone ended with no page read. The model's memory of its instructions lasted only while the app ran, so reading about 62,000 characters came out of each report's 30 minutes. One page could also be answered with up to 2,048 tokens, which is many minutes of writing, and an answer that was cut off was thrown away whole.
- **Fix description:** The memory is saved in the app's private storage and loaded for later reports (`voinference_core.cpp`); a first reading that is interrupted carries on from the last saved point. Only the Constitution, the Standard and the method are in it. The legal track, which can differ between reports, moved out of the kept text. Reading the instructions has its own limit of 60 minutes and takes nothing from the 30 minutes for the pages. An answer has at most 1,024 tokens; if it is cut off its complete entries are kept, checked against the page like any other, and the report says so. The finished card shows the AI's speed. The number of threads is fixed when the model is loaded: changing it part way through was found to change answers.
- **Other way out:** "Get the report from another AI" (`OtherAiShare`) gives the sealed document and the Standard's instructions to an AI app the person picks, after saying that the document leaves the phone.
- **Tests:** `ReportAiRunTest`, `OtherAiShareTest`; `app/src/main/cpp/hosttest` (run by hand) for saving, loading, carrying on and damaged files.
- **Date resolved:** 2026-12-31

### BUG-016: The Report Appeared Frozen Once the AI Model Was Loaded — FIXED
- **Severity:** HIGH
- **Status:** FIXED (the speed on a real phone is still to be measured)
- **Description of the faults:** Every AI call read the Constitution, the Standard and the rules again, about 62,000 characters, before the 3,000 characters of a page. A 353-page file needs at least 112 such calls, so the report would have taken many hours or days. The screen showed one fixed sentence all that time, and the only way out was to force-stop the app. The AI library was also built without the arithmetic instructions newer phones have, and text passed to it in a form that could end the app on an emoji.
- **Fix description:** The model keeps what it has read of the governing text and reads only what is new (`voinference_core.cpp`). Every prompt of a run starts with the same text, word for word, and nothing of a page is kept. The library is built for each generation of phone processor and the phone picks the best it can run. The AI has 30 minutes for each report (`ReportAiRun`), takes the pages with the most dates and figures first, and the report names the pages it read and the pages it did not. The other checks still cover every page. An entry the AI had no time to check is held in the [I] register. The report card shows the page, the count and the time left, with "Finish now with what the AI has read" and "Stop the report".
- **Tests:** `ReportAiRunTest`, `ProtocolReportWorkerIntegrationTest`, `SimpleSealingScreenshotTest`; `app/src/main/cpp/hosttest` (run by hand) shows that kept memory gives the same answer as a full reading.
- **Date resolved:** 2026-12-31

### BUG-015: The AI Model Download Could Not Be Seen or Refused — FIXED
- **Severity:** MEDIUM
- **Status:** FIXED
- **Description of the faults:** While the on-device AI model (about 1 GB) downloaded, the report card showed one fixed sentence and a bar held at 72%. A failed download left no word on the finished report. The download ran on mobile data without asking, and the Settings button could write to the same file as the automatic download.
- **Fix description:** The report card and Settings show the percentage and the size, or the reason for a failure. On a connection the phone counts as mobile data (`ModelDownloadPolicy`) the download waits for Wi-Fi, for a yes, or for the person to make the report without the AI; a report waits at most 30 minutes. A report tries a dropped download three more times. A report made without the AI says so, with the reason. Every download goes through `ModelAutoProvisioner`.
- **Later decision (founder, 31 December 2026):** the AI on the phone is optional and off until it is turned on in Settings (`SettingsRepository.phoneAiEnabled`). While it is off nothing is downloaded, loaded or waited for.
- **Tests:** `ModelAutoProvisionerTest`, `SimpleSealingScreenshotTest`, `ProtocolReportWorkerIntegrationTest`
- **Date resolved:** 2026-12-31

### BUG-013: Voice-Note, Photo and Chat Sealing Lost Parts of the Record — FIXED
- **Severity:** HIGH
- **Status:** FIXED
- **Description of the faults:** The recording certificate printed 96 of the 128 SHA-512 characters. The custody line printed 89 of them and lost the sealing time, the seal number and GENESIS. The custody log had one page, so recordings after the fourteenth fell off it. The Private Certificate of a recording was made and thrown away. Accented letters, other alphabets and emoji were printed as question marks. Only the first 40 files of a ZIP were read, without a word, and files with one name overwrote each other. The timestamp of a photo was over the page before sealing and its receipt was left out. A changed copy of a sealed PDF was sealed again without asking.
- **Fix description:** `EvidenceText` / `EvidencePages` write every page of these records: text is wrapped by its measured width, never cut, and continues on new pages; letters the PDF typefaces lack are drawn by the phone, with the characters recorded behind them. `AudioSeal.unpackZip` reads the whole ZIP or refuses it with the reason, and the message names every file that was not sealed. Each sealed PDF in the bundle has an `.ots` receipt over the finished file. Private Certificates are saved in the Vault and stay out of the bundle. A PDF that names a seal it does not match waits for the person to choose the original or to seal the copy as a new document.
- **Tests:** `AudioSealTest`, `SealPickedFilesTest`, `PresealedDocumentCheckTest`
- **Date resolved:** 2026-12-31

### BUG-001: Nine-Brain Engine Core — FIXED
- **Severity:** HIGH
- **Status:** FIXED
- **Fixed by:** Phase 1 implementation
- **Fix description:** Implemented `BrainCouncil` voting orchestrator, integrated `ContradictionExtractor`, `DocumentForensicsBrain`, `JurisdictionService`, `BehavioralBrain`, `AudioBrain`, timeline reconstruction and financial anomaly analysis into `NineBrainEngine`. `ForensicService.scan()` runs the full pipeline and seals the evidence set.
- **Date resolved:** 2026-07-13

### BUG-003: Sealed PDF Generation — FIXED
- **Severity:** HIGH
- **Status:** FIXED
- **Fixed by:** Phase 1 implementation
- **Fix description:** Added per-page SHA-512 footer with page numbering, Constitution version and timestamp; added ZXing QR code on the cover encoding the report hash.
- **Date resolved:** 2026-07-13

### BUG-004: Evidence Vault Hardware Keystore — FIXED
- **Severity:** HIGH
- **Status:** FIXED
- **Fixed by:** Phase 1 implementation
- **Fix description:** Added `VaultKeystore` using `KeyGenParameterSpec` with StrongBox → TEE → software fallback and wired AES-256-GCM encryption/decryption into `EvidenceVault`.
- **Date resolved:** 2026-07-13

### BUG-008: WorkManager Background Scan — FIXED
- **Severity:** MEDIUM
- **Status:** FIXED
- **Fixed by:** Phase 1 implementation
- **Fix description:** Added `ForensicScanWorker` (CoroutineWorker) with progress `Data`, notification channel and `ScanWorkScheduler`; wired `VerumViewModel.startBackgroundScan()` enqueue path.
- **Date resolved:** 2026-07-13

---

## Technical Debt

| Item | Description | Impact | Priority |
|------|-------------|--------|----------|
| TD-001 | B1 source code exists as documentation only — needs integration into Android project | Cannot run contradiction engine | P0 — resolved via `ContradictionExtractor` |
| TD-002 | llama.cpp needs Android NDK build setup | Cannot run on-device LLMs | P0 — blocked by environment |
| TD-003 | Native transcription/video libraries (Whisper.cpp, FFmpeg) need NDK build | Cannot run native AV forensics | P1 — blocked by environment |
| TD-004 | OJRS needs live API contracts / keys | Cannot perform live court searches | P1 — in progress |
