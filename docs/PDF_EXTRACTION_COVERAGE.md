# PDF extraction coverage

PDF screening conclusions apply only to extracted text. An absent contradiction
indicator does not establish that the original PDF is clean, complete, or
accurately transcribed.

## Page statuses

All recorded page numbers refer to the **original PDF**, starting at 1.

- `TEXT_LAYER`: embedded text met the extraction threshold. Pictures on the page
  whose words are not in that text are read by OCR and their words added below it;
  `picturesToRead`, `picturesRead` and `pictureTextChars` record this. It is not an
  assurance that drawings, annotations, or all visible text were read.
- `OCR`: the on-device recognizer returned nonblank text.
- `UNREAD`: recognition ran but returned no text. This does not prove a page is
  blank.
- `FAILED`: parsing, rendering, or OCR could not read the page. Failures are
  recorded without including raw exception messages or document contents.
- `SKIPPED`: the page deliberately received no OCR because the attempt budget
  was exhausted. The original page remains in the coverage record.

The default policy attempts OCR when the embedded text is blank or shorter than
30 characters. A header or footer repeated on at least three pages does not count
as the text of a page that holds a picture, and neither does a stamp: text at the same
place on at least three different pages. Each PDF has a limit of **200 page
attempts, including failed attempts**, and separate limits of 600 pictures, and 12
on one page, for pages with typed text. A picture is left out when at least 40
letters stand on it, when it covers under 2% of the page, or when it is a background:
drawn on a tenth of the pages or more, with text or a less common picture standing on
it. A picture inside a larger one that is read is rendered with it, unless it is finer
than one view can show. `picturesLeftOut` counts these and the summary says on how many pages. A page
with a picture that was not read, or whose drawing could not be followed to its end,
makes the coverage incomplete, is named, and can be selected for a retry; the retry
adds to the typed text and never replaces it. A picture that was read and gave no
words is named too, because OCR cannot tell a photograph from words it missed. Rendering targets 200 dpi, capped at 2600 pixels per dimension.
Recognition may omit or misread handwriting, tables, images, low-resolution
scans, unsupported scripts, or other content. Manual review is necessary even
when every page returned text.

## Persistence and presentation

Both document ingest and seal-with-forensic-report carry coverage alongside text.
Coverage records are saved in the private vault, including when no text can be
read and the report flow stops. Findings JSON adds `extraction_coverage` and
`coverage_warnings`; each document includes its evidence identity, original name,
SHA-512 and page records. Reports retain the structured records and include
coverage warnings and page provenance in the sealed report body.

Unknown page counts remain unknown rather than becoming zero. Older/text-only
PDF extractors receive an explicit unknown-coverage warning; existing saved
reports and findings remain deserializable. Incomplete coverage cannot be counted
as a verified result on the landing screen.

## Verification boundary

The tests generate synthetic PDFs with embedded-text and raster-image pages.
They exercise the real PDFBox text-layer parser, the file and byte-array paths,
ingest, saved findings and report serialization. Recognition is substituted to
exercise no-text returns, per-page errors, initialization failures and the OCR
cap deterministically. A native Compose screenshot test checks visible warnings.

These checks do **not** establish parity with ML Kit recognition on a physical
phone, any particular real document's indicator count, or final PDF bytes written
by Android's native PDF writer. No private uploads are test fixtures.
