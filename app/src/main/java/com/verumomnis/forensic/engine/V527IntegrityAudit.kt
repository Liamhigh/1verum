package com.verumomnis.forensic.engine

import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.util.Locale

/**
 * v5.2.7 integrity audit (AI Rules v5.2.7, v3-4 aligned): multi-layer seal audit,
 * hidden OCR overlays, duplicated timestamps, missing WhatsApp media, weekday/date
 * mismatches, re-ordered embedded page counters and signature placeholders.
 *
 * Every indicator is an [E] observation ending in Recommended examination naming
 * the right expert; indicators never assert forgery as established fact.
 */
object V527IntegrityAudit {
    @Serializable
    data class SealRangeAudit(
        val pageRange: String,
        val startPage: Int,
        val endPage: Int,
        val sealIds: String,
        val sealTimestamp: String,
        val pageCounters: String,
        val description: String
    )

    data class AuditResult(
        val sealRanges: List<SealRangeAudit>,
        val indicators: List<String>,
        val summaryLines: List<String>,
        val outerSealId: String?,
        val counterSummary: String
    )

    data class PageSignals(
        val page: Int,
        val text: String,
        val fontNames: List<String>,
        val hasInvisibleTextOp: Boolean,
        val largeImageCount: Int,
        val totalImageCount: Int
    )

    private val sealIdRegex = Regex("""VO-[0-9A-Fa-f]{10,14}""")
    private val sealTimestampRegex = Regex("""\b\d{2}/\d{2}/\d{4}\s+\d{2}:\d{2}:\d{2}\b""")
    private val counterRegex = Regex("""(?<![\d/])(?:\|\s*(\d{1,4})/(\d{1,4})|(?i:\bpage\s+(\d{1,4})/(\d{1,4})))(?![\d/])""")
    private val dupTimestampRegex = Regex("""(\d{4}/\d{2}/\d{2},\s*\d{1,2}:\d{2})\s+(\d{4}/\d{2}/\d{2},\s*\d{1,2}:\d{2})""")
    private val mediaRegex = Regex("""IMG-\d{8}-WA(\d{4})\.jpg""", RegexOption.IGNORE_CASE)
    private val placeholderRegex = Regex("""\[(?:Date|Company Registration Number|Full Name|ID Number|Signature)\]""")
    private val weekdayRegex = Regex(
        """\b(Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday|Mon|Tue|Tues|Wed|Thu|Thur|Thurs|Fri|Sat|Sun)\.?,?\s+(January|February|March|April|May|June|July|August|September|October|November|December|Jan|Feb|Mar|Apr|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)\.?\s+(\d{1,2})(?:st|nd|rd|th)?[\.,]?\s+(\d{4})\b""",
        RegexOption.IGNORE_CASE
    )

    fun audit(
        pages: List<PageSignals>,
        producer: String?,
        creator: String?,
        creationText: String?,
        modificationText: String?,
        eofCount: Int,
        subject: String?
    ): AuditResult {
        val n = pages.size
        val indicators = mutableListOf<String>()
        val summary = mutableListOf<String>()
        val allSeals = mutableSetOf<String>()
        val outerFromSubject = subject?.let { Regex("""VO-[0-9A-Fa-f]{12}""").findAll(it).lastOrNull()?.value }

        data class RawRow(val p: Int, val key: String, val seals: List<String>, val ts: String?, val counters: List<Pair<Int, Int>>, val desc: String)
        val raw = pages.map { pg ->
            val seals = sealIdRegex.findAll(pg.text).map { it.value.uppercase() }.distinct().sorted().toList()
            allSeals += seals
            val ts = sealTimestampRegex.findAll(pg.text).map { it.value }.firstOrNull()
            val counters = counterRegex.findAll(pg.text).map { m ->
                val a = m.groupValues[1].ifBlank { m.groupValues[3] }.toIntOrNull() ?: 0
                val b = m.groupValues[2].ifBlank { m.groupValues[4] }.toIntOrNull() ?: 0
                a to b
            }.filter { it.first in 1..it.second && it.second >= 2 }.distinct().toList()
            val desc = pg.text.lineSequence()
                .map { it.trim() }
                .firstOrNull { l ->
                    l.length in 12..160 &&
                        !l.startsWith("VERUM OMNIS SEALED ORIGINAL") &&
                        !l.startsWith("SEAL ID") &&
                        !l.startsWith("PRIVATE SEAL") &&
                        !l.contains("verumglobal.foundation/verify") &&
                        !sealIdRegex.containsMatchIn(l)
                }?.replace(Regex("\\s+"), " ")?.take(110) ?: "Seal/footer or raster content page"
            RawRow(pg.page, seals.joinToString(","), seals, ts, counters, desc)
        }

        val ranges = mutableListOf<SealRangeAudit>()
        var i = 0
        while (i < raw.size) {
            val start = i
            val key = raw[i].key
            var j = i + 1
            while (j < raw.size && raw[j].key == key) j++
            val slice = raw.subList(start, j)
            val sPage = slice.first().p
            val ePage = slice.last().p
            val rangeLabel = if (sPage == ePage) "PDF page: $sPage" else "PDF pages: $sPage–$ePage"
            val sealIdsLabel = slice.first().seals.takeIf { it.isNotEmpty() }?.joinToString(" / ") ?: "Unsealed sub-page (no page-level seal ID)"
            val ts = slice.mapNotNull { it.ts }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: "Not stated on page footer"
            val firstCounter = slice.firstNotNullOfOrNull { it.counters.lastOrNull()?.let { c -> "${c.first}/${c.second}" } }
            val lastCounter = slice.asReversed().firstNotNullOfOrNull { row -> row.counters.lastOrNull()?.let { c -> "${c.first}/${c.second}" } }
            val countersLabel = when {
                firstCounter == null -> "None visible"
                firstCounter == lastCounter -> firstCounter
                else -> "$firstCounter to $lastCounter"
            }
            val desc = if (sPage != ePage) "Content span: ${slice.first().desc} ... ${slice.last().desc}".take(150) else slice.first().desc
            ranges += SealRangeAudit(rangeLabel, sPage, ePage, sealIdsLabel, ts, countersLabel, desc)
            i = j
        }

        // Non-sequential embedded counters for inner seal layers (denominator != outer bundle page count).
        val byDenominator = mutableMapOf<Int, MutableList<Pair<Int, Int>>>()
        pages.forEach { pg ->
            counterRegex.findAll(pg.text).forEach { m ->
                val a = m.groupValues[1].ifBlank { m.groupValues[3] }.toIntOrNull() ?: 0
                val b = m.groupValues[2].ifBlank { m.groupValues[4] }.toIntOrNull() ?: 0
                if (a in 1..b && b >= 2 && b != n) {
                    val list = byDenominator.getOrPut(b) { mutableListOf() }
                    if (list.lastOrNull()?.first != a) list.add(pg.page to a)
                }
            }
        }
        val counterJumps = mutableListOf<String>()
        byDenominator.forEach { (den, seq) ->
            for (k in 1 until seq.size) {
                val prev = seq[k - 1].second
                val cur = seq[k].second
                if (cur < prev - 1) counterJumps.add("PDF page ${seq[k].first} counter $cur/$den follows ${prev - 1}/$den sequence end (expected ${seq[k - 1].second + 1}/$den or later, found $cur/$den)")
            }
        }
        if (counterJumps.isNotEmpty()) {
            val pagesHit = counterJumps.mapNotNull { Regex("""PDF page (\d+)""").find(it)?.groupValues?.get(1)?.toInt() }.distinct().sorted()
            indicators += formatIndicator(
                "REORDERED_EMBEDDED_COUNTERS", pagesHit,
                "Embedded seal page counters run non-sequentially or re-append earlier counters: ${counterJumps.take(4).joinToString("; ")}",
                "Digital forensics / PDF structure examiner to verify the assembly chain against the unmerged component sealed PDFs and native export files"
            )
        }

        val hiddenFontPages = pages.filter { pg -> pg.fontNames.any { f -> "hiddenhorzocr" in f.lowercase() || "hiddenocr" in f.lowercase() } || pg.hasInvisibleTextOp }.map { it.page }
        if (hiddenFontPages.isNotEmpty()) {
            val names = pages.flatMap { it.fontNames }.filter { "hidden" in it.lowercase() && "ocr" in it.lowercase() }.distinct()
            indicators += formatIndicator(
                "HIDDEN_OCR_TEXT_OVERLAY", hiddenFontPages,
                "Pages carry invisible text-rendering overlays (hidden OCR text layer${if (names.isNotEmpty()) " via font(s) ${names.take(4).joinToString(", ")}" else ""}), which can diverge from the visible page image",
                "Forensic document examiner / PDF analyst to compare the hidden text layer byte-for-byte against the underlying raster pixels and native screenshots"
            )
        }

        val dupPages = mutableListOf<Int>()
        val dupExamples = mutableListOf<String>()
        val mediaMissingPages = mutableListOf<Int>()
        val mediaMissingDetails = mutableListOf<String>()
        val weekdayPages = mutableListOf<Int>()
        val weekdayDetails = mutableListOf<String>()
        val placeholderPages = mutableListOf<Int>()
        val placeholderNames = mutableSetOf<String>()

        pages.forEach { pg ->
            dupTimestampRegex.findAll(pg.text).forEach { m ->
                if (m.groupValues[1] == m.groupValues[2]) {
                    dupPages += pg.page
                    if (dupExamples.size < 5) dupExamples += "duplicated timestamp prefix \"${m.groupValues[1]} ${m.groupValues[2]}\"".trim()
                }
            }
            val mediaRefs = mediaRegex.findAll(pg.text).toList()
            if (mediaRefs.size >= 2) {
                val nums = mediaRefs.map { it.groupValues[1].toIntOrNull() ?: 0 }
                val outOfOrder = nums != nums.sorted() && nums != nums.sortedDescending()
                val refs = mediaRefs.map { it.value }.distinct()
                if (refs.size > pg.largeImageCount) {
                    val missing = (refs.size - pg.largeImageCount).coerceAtLeast(1)
                    mediaMissingPages += pg.page
                    mediaMissingDetails.add("PDF page ${pg.page} lists ${refs.size} WhatsApp image attachment reference(s) (${refs.take(7).joinToString(", ")}) but only ${pg.largeImageCount} large raster image(s) are rendered on that page${if (outOfOrder) "; attachment order is non-sequential (${nums.joinToString(", ")})" else ""} ($missing or more referenced media item(s) not visible on page)")
                } else if (outOfOrder) {
                    mediaMissingDetails.add("PDF page ${pg.page} lists WhatsApp media references in non-sequential order (${nums.joinToString(", ")})")
                    mediaMissingPages += pg.page
                }
            }
            weekdayRegex.findAll(pg.text).forEach { m ->
                val wd = parseWeekday(m.groupValues[1]) ?: return@forEach
                val mon = parseMonth(m.groupValues[2]) ?: return@forEach
                val day = m.groupValues[3].toIntOrNull() ?: return@forEach
                val yr = m.groupValues[4].toIntOrNull() ?: return@forEach
                val dt = runCatching { LocalDate.of(yr, mon, day) }.getOrNull() ?: return@forEach
                if (dt.dayOfWeek != wd) {
                    weekdayPages += pg.page
                    if (weekdayDetails.size < 6) {
                        weekdayDetails.add("\"${m.value.trim()}\" on PDF page ${pg.page} — ${day} ${mon.name.lowercase().replaceFirstChar { it.uppercase() }} $yr was a ${dt.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }}, not ${wd.name.lowercase().replaceFirstChar { it.uppercase() }}")
                    }
                }
            }
            placeholderRegex.findAll(pg.text).forEach { m ->
                placeholderPages += pg.page
                placeholderNames += m.value
            }
        }

        if (dupPages.isNotEmpty()) {
            indicators += formatIndicator(
                "DUPLICATED_CHAT_TIMESTAMP", dupPages.distinct().sorted(),
                "Repeated identical WhatsApp-style timestamp prefix inconsistent with standard unmodified export formatting: ${dupExamples.distinct().take(3).joinToString("; ")}",
                "Qualified digital forensics examiner to inspect the native WhatsApp database or unedited .txt export and original media files on the exporting handset"
            )
        }
        if (mediaMissingPages.isNotEmpty()) {
            indicators += formatIndicator(
                "WHATSAPP_MEDIA_OMITTED_OR_UNORDERED", mediaMissingPages.distinct().sorted(),
                mediaMissingDetails.take(3).joinToString("; ") + "; referenced native media content cannot be verified from this PDF alone",
                "Digital forensics examiner to obtain the unedited WhatsApp .txt export and the original media folder from the exporting handset and verify every referenced attachment"
            )
        }
        if (weekdayPages.isNotEmpty()) {
            indicators += formatIndicator(
                "WEEKDAY_DATE_MISMATCH", weekdayPages.distinct().sorted(),
                "Impossible or mismatched Gregorian weekday-date pairing: ${weekdayDetails.distinct().take(4).joinToString("; ")}",
                "Forensic document and image examiner against native bank statements, original .eml files with DKIM headers and unedited source graphics"
            )
        }
        if (placeholderPages.isNotEmpty()) {
            indicators += formatIndicator(
                "UNFILLED_SIGNATURE_OR_FORM_PLACEHOLDER", placeholderPages.distinct().sorted(),
                "Unfilled bracketed form placeholders remain on page(s) where execution details would be expected (${placeholderNames.sorted().take(5).joinToString(", ")})",
                "Forensic document examiner and, if signature authenticity is disputed, a forensic handwriting examiner to inspect the original wet-signed or registry-issued instrument"
            )
        }

        val counterSummary = when {
            counterJumps.isNotEmpty() -> "${counterJumps.size} non-sequential counter transition(s) flagged (see FI indicators)"
            byDenominator.isEmpty() -> "No embedded fractional seal counters detected"
            else -> "Embedded page counters sequential within each seal layer (${byDenominator.keys.sorted().joinToString(", ")} page layer denominators checked)"
        }
        summary += "B2 SEAL AUDIT: $n PDF page(s) audited — ${allSeals.size} distinct page-level/component seal ID(s) observed${if (allSeals.isEmpty()) "" else allSeals.take(12).joinToString(", ", " (", ")")}; end-of-file markers: $eofCount; Producer \"${producer ?: "not stated"}\"; Creator \"${creator ?: "not stated"}\"; CreationDate ${creationText ?: "not stated"}; ModDate ${modificationText ?: "not stated"}."
        summary += "B2 SEAL RANGE COUNT: ${ranges.size} contiguous seal-range row(s) recorded for the report integrity table; $counterSummary."
        return AuditResult(ranges, indicators, summary, outerFromSubject ?: allSeals.firstOrNull(), counterSummary)
    }

    private fun formatIndicator(code: String, pages: List<Int>, observation: String, examination: String): String {
        val anchor = if (pages.size == 1) "PDF page: ${pages.first()}" else pages.joinToString(", ") { "PDF page: $it" }
        return "$code [E] — $observation. Pages: $anchor. Recommended examination: $examination"
    }

    private fun parseWeekday(raw: String): DayOfWeek? = when (raw.take(3).lowercase()) {
        "mon" -> DayOfWeek.MONDAY
        "tue" -> DayOfWeek.TUESDAY
        "wed" -> DayOfWeek.WEDNESDAY
        "thu" -> DayOfWeek.THURSDAY
        "fri" -> DayOfWeek.FRIDAY
        "sat" -> DayOfWeek.SATURDAY
        "sun" -> DayOfWeek.SUNDAY
        else -> null
    }

    private fun parseMonth(raw: String): Month? {
        val key = raw.uppercase(Locale.ROOT)
        return runCatching {
            Month.valueOf(
                when (key.take(4)) {
                    "SEPT" -> "SEPTEMBER"
                    else -> key.take(3).let { p ->
                        Month.values().firstOrNull { it.name.startsWith(p) }?.name ?: ""
                    }
                }
            )
        }.getOrNull()
    }
}
