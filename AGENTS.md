# Verum Omnis — Android Forensic AI

> **System context (read first):** this repository is ONE SURFACE of the Verum Omnis
> system. The cross-repo AI code-assistant system prompt —
> [`VERUM_OMNIS_SYSTEM_PROMPT.md`](./VERUM_OMNIS_SYSTEM_PROMPT.md) — is identical in
> every Verum Omnis repository and governs how all surfaces fit together (models,
> Nine-Brain architecture, Triple Verification, the 16 Prime Directives, sealing).
> The **legal chat interface is a required feature of this app**.

**UI design (binding):** [`VERUM_UI_TOKENS.md`](./VERUM_UI_TOKENS.md) is the canonical
design specification for EVERY Verum Omnis surface — website, Android app, Fraud
Firewall and Windows Lite. It was extracted verbatim from the production site and it
is not a suggestion: any new screen or page must use its palette (dark navy #040D1B,
gold #D4A843, blue #4A7EC7), its type scale (Cormorant Garamond serif headings, mono
uppercase kicker labels, sans body) and its component anatomy (cards with id-field
rows, gold CTAs, honesty-note callouts, seal-footer strips). Web surfaces import
[`verum-ui.css`](./verum-ui.css) directly; native surfaces port the same tokens.
Document verification is ALWAYS a link to the Verification Hub
(verumglobal.foundation/verify.html) — no surface verifies locally.

Native Android app (Kotlin + Jetpack Compose) implementing the Verum Omnis
forensic platform: SHA-512 evidence sealing, the deterministic Nine-Brain engine,
GPS-anchored evidence, court-ready report generation, sealed-PDF email
distribution with anti-harassment monitoring, and an evidence vault. UI theme
matches www.verumglobal.foundation (gold `#D1A547` on dark navy `#050C15`,
Cormorant Garamond / Source Sans 3 / JetBrains Mono).

## Module layout
- `app/src/main/java/com/verumomnis/forensic/core` — Constitution constants, device-tier LLM loading.
- `.../crypto` — `Sha512`, `EvidenceSealer` (seal + verify).
- `.../engine` — `NineBrainEngine`, `TaxModule`, `ReportGenerator`, `EmailModule`, `AntiHarassmentMonitor`, `ForensicService`, `FindingsJsonEmitter`.
- `.../engine/ai` — Fifth Edition constitutional extraction contracts, strict model adapter, Gate A/B, antithesis, human review, verified legal references, rejection ledger, and seven release checks.
- `.../engine/contradiction` — Hybrid contradiction engine v5.3.1c (rule + deterministic semantic embeddings + confidence calibration), kept separate from AI-proposed findings.
- `.../seal` — VO-DSS-1.2 website-compatible sealer (`verumglobal.foundation/verify.html` QR format).
- `.../model` — serializable data models (evidence atoms, contradictions, seals, reports, emails).
- `.../vault` — `EvidenceVault` local storage layout.
- `.../ui` — Compose screens (Dashboard, Report, Chat, Email, Vault) + theme.
- Business logic is pure Kotlin/JVM so it is unit-testable without a device.

## DSS-12 integration notes (2026-07-14)
- The hybrid contradiction engine from `1verum-dss-12-android.zip` is wired as B1's primary detection path inside `NineBrainEngine`. Legacy `engine/v531c/` is kept as a reference but deprecated.
- Report QR codes and the new "Seal Document (website format)" action emit `https://verumglobal.foundation/verify.html?h=...&m=...` URLs, matching the web sealer.
- Every `ForensicService.scan()` writes a `findings.json` artefact into the vault following the deterministic findings contract (`FINDINGS_JSON_SCHEMA.json`).
- Fifth Edition AI extraction is a separate path. The shared on-device model reads the exact Constitution before authenticated sealed source text. Gate A uniquely relocates both quotes; Gate B never accepts AI-authored tamper proof; antithesis and identifiable human review precede release.
- There is no vocabulary/language-policing gate. Rejected, not-found, malformed, and unread items retain reasons and cited anchors where available.
- AI legal suggestions are unverified leads. Released guided findings require a human-verified citation, section, jurisdiction, authoritative HTTPS source, verifier, and strict timestamp.
- Withheld AI findings must not leak into the ordinary report. Only status, withholding reasons, coverage warnings, and accounting may be printed when any of the seven release checks fails.

## Workspace coexistence
- The native Gradle project stays at the workspace root; `artifacts/` is reserved
  for independent web surfaces. Do not run JavaScript migration copy scripts on
  Kotlin sources or convert the Compose UI.
- On Replit, use `bash scripts/android-build.sh [Gradle tasks...]` to provision
  the local Android SDK and build. See `replit.md` for outputs and signing.
- Android compilation is a one-shot shell operation, never an HTTP workflow or
  deployment run command. Only a web artifact may own its web server.
- Native sources, private inputs, signing materials, and internal reports must
  stay outside every web artifact's public directory and deployment image.

## Common commands (standard Gradle with a configured SDK; run from repo root)
- Unit tests: `./gradlew testDebugUnitTest`
- Lint: `./gradlew lintDebug`
- Debug APK: `./gradlew assembleDebug` (output `app/build/outputs/apk/debug/app-debug.apk`)

## App UX model (important)
- The front **Story** screen leads to a home with **Seal document** and **Check document**.
  Sealing offers **Seal document** or **Seal document with forensic report** in one flow.
  Do not put a separate scan dashboard between home and these choices. The report
  option runs the same Nine-Brain engine and must expose a real saved report PDF,
  not just a sealed input or an unrelated previous report. Seal-only does not analyse content.
- The **legal chat interface remains required**, but is a secondary tool alongside
  the vault. The action sheet keeps specialist tools under **More tools** rather than
  presenting every capability as a competing starting point. Optional identity,
  password and commercial fields are collapsed in the seal form.
- Check document opens the website Verification Hub. Keep existing saved vault
  artifacts intact when starting another document.
- Constitutional boundary (enforced by design): anything the user adds goes to the **forensic engine only**
  (`ForensicService`/`NineBrainEngine`) → SHA-512 sealed + GPS-anchored + vaulted with findings JSON + report.
  The chat AI (`VerumViewModel.respond`) reads ONLY the sealed `scanResult`/report — never raw uploads. Keep
  it that way: never feed un-sealed evidence bytes/text into the chat context.

## Cursor Cloud specific instructions
- Java 17+ is required (VM has JDK 21); the Android Gradle Plugin toolchain targets JVM 17.
- The Android SDK is provisioned by the startup update script into `$HOME/android-sdk`, and
  `local.properties` (git-ignored) is (re)written with `sdk.dir=$HOME/android-sdk`. If Gradle
  reports a missing SDK, recreate it: `echo "sdk.dir=$HOME/android-sdk" > local.properties`.
- No KVM is available, so the Android emulator cannot run here. Do NOT try to boot an AVD.
- UI is verified via JVM screenshot tests (Roborazzi + Robolectric native graphics), not an emulator.
  Run `./gradlew testDebugUnitTest --tests "com.verumomnis.forensic.UiScreenshotTest"`; PNGs are
  written to `app/build/screenshots/`. `roborazzi.test.record=true` is set in `app/build.gradle.kts`.
- Stock Compose `captureToImage()` hangs under Robolectric (forceRedraw never completes) — use
  Roborazzi's `captureRoboImage()` for screenshots instead.
- Brand fonts are variable TTFs committed under `app/src/main/res/font`; `Type.kt` opts in to
  `ExperimentalTextApi` for `FontVariation`.
- Deterministic screening and sealing are reproducible by design; tests rely on fixed inputs, so pass
  a fixed `Instant` to `ForensicService.scan` / `ReportGenerator.generate`. Fifth Edition AI candidates
  are not treated as deterministic facts: source relocation, antithesis, human review, legal verification,
  and release gates decide their status.
- Sealed PDFs are produced by `pdf/SealedPdfGenerator` (Android `PdfDocument`); each page is painted by
  `pdf/SealedPageRenderer`, which draws the portrait watermark (`res/drawable-nodpi/watermark_portrait.png`)
  as a low-opacity, page-centred background underlay before the text and per-page seal footer.
- `android.graphics.pdf.PdfDocument.writeTo` is a native API that Robolectric cannot run off-device, so the
  PDF-bytes test self-skips there (JUnit `Assume`). Verify the visual output via `SealedPageRenderer` drawn to
  a `Bitmap` instead (see `SealedPdfTest.rendersSealedPageWithWatermarkToArtifact`).
- The watermark asset was extracted from a real sealed report and made transparent; to swap in an exact
  brand file, replace `app/src/main/res/drawable-nodpi/watermark_portrait.png` (transparent background).
- Bitcoin anchoring is real (`blockchain/OpenTimestampsService`): it POSTs the SHA-256 of the evidence
  SHA-512 bytes to the OpenTimestamps calendars and assembles a standards-compliant detached `.ots`
  proof (`MAGIC|0x01|0x08|digest|calendar-timestamp`) verifiable by the `ots` client. It needs network;
  offline it returns an OFFLINE result. Anchoring is a separate step from the deterministic seal — call
  `VerumViewModel.anchorSealToBitcoin()` (runs on `Dispatchers.IO`); never anchor inside `EvidenceSealer`
  (keeps sealing deterministic for tests). Unit tests cover the digest/proof/offline paths; the live
  calendar submission is validated manually (see PR), not in CI.
- Photo/video evidence (`ui/MediaIngestor` + `engine/MediaEvidence`): images/videos are picked via
  `ActivityResultContracts.OpenMultipleDocuments`; the ORIGINAL bytes are preserved unaltered in the vault
  (`evidence/raw`), SHA-512 fingerprinted, and GPS-anchored (EXIF `latLong` if present, else device GPS at
  upload) with the capture timestamp. The sealed, watermarked EXHIBIT is a derivative rendered onto its own
  PDF page (`SealedPageRenderer.drawExhibit`) so originals stay pristine for chain of custody. EXIF/GPS/video
  metadata extraction is device-only; unit tests drive the deterministic parts via `ForensicService.ingestMedia`.
- B8 audio (`engine/AudioBrain` + `Transcriber`): tamper/voice-stress/diarization run on `AudioEvidence`.
  Transcription is pluggable — `ProvidedTranscriptTranscriber` parses an imported `[mm:ss] Speaker: text`
  transcript (which is folded into the doc set so B1 cross-references it); a real on-device Whisper model
  implements `Transcriber` for live STT, and `NoModelTranscriber` returns INSUFFICIENT when absent.
