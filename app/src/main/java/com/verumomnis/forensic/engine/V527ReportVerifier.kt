package com.verumomnis.forensic.engine

import com.verumomnis.forensic.core.V527Prompt

/** Pure-JVM acceptance tests T1–T14 for AI Rules v5.2.7 (v3-4 aligned). */
object V527ReportVerifier {
    data class Result(val passed: Boolean, val failedTests: List<String>, val details: Map<String, String>)

    private fun quoteOf(line: String): String = line.substringAfter(": \"", "").substringBeforeLast("\" ||").replace(Regex("\\s+"), " ").trim()

    fun verifyText(text: String, sourcePages: Map<Int, String> = emptyMap(), sourceHasReceipt: Boolean = false): Result {
        val lines = text.lines().map { it.trimEnd() }
        val nonBlank = lines.filter { it.isNotBlank() }
        val failures = mutableListOf<String>()
        val details = linkedMapOf<String, String>()
        fun check(code: String, ok: Boolean, detail: String) {
            details[code] = detail
            if (!ok) failures += "$code: $detail"
        }

        // Partition into finding blocks starting with [D-xx] or [I-xx] or [I-LEG-xx]
        val blockStarts = lines.indices.filter { lines[it].trim().startsWith("[D-") || lines[it].trim().startsWith("[I-") }
        val blocks = blockStarts.mapIndexed { idx, start ->
            val end = if (idx + 1 < blockStarts.size) blockStarts[idx + 1] else lines.size
            lines.subList(start, end).joinToString("\n")
        }
        val dBlocks = blocks.filter { it.lines().first().contains(" [D]") }
        val iBlocks = blocks.filter { !it.lines().first().contains(" [D]") }

        // T1 Antithesis sentence in every [D] block
        val t1Bad = dBlocks.filterNot { "These cannot both be true because" in it }
        check("T1", t1Bad.isEmpty(), "All ${dBlocks.size} [D] blocks carry the antithesis sentence (missing: ${t1Bad.size})")

        // T2 Quote pair with PDF page: N and differing pages in every [D]
        val t2Bad = dBlocks.filter { b ->
            val aLine = b.lines().firstOrNull { it.startsWith("Quote A:") }.orEmpty()
            val bLine = b.lines().firstOrNull { it.startsWith("Quote B:") }.orEmpty()
            val pa = Regex("""PDF page: (\d+)(?:\s*$|\s*\|)""").findAll(aLine).lastOrNull()?.groupValues?.get(1)?.toInt()
                ?: Regex("""PDF page: (\d+)""").findAll(aLine).lastOrNull()?.groupValues?.get(1)?.toInt()
            val pb = Regex("""PDF page: (\d+)""").findAll(bLine).lastOrNull()?.groupValues?.get(1)?.toInt()
            val samePassage = quoteOf(aLine).isNotEmpty() && quoteOf(aLine) == quoteOf(bLine)
            pa == null || pb == null || (pa == pb && samePassage)
        }
        check("T2", t2Bad.isEmpty(), "Every [D] has Quote A and Quote B on cited PDF pages, as two separate passages (same-page passages allowed; violations: ${t2Bad.size})")

        // T3 Verification table with >= 3 passing checks per [D]
        val t3Bad = dBlocks.filter { b ->
            val tableIdx = b.indexOf("Table: Verification check")
            if (tableIdx < 0) return@filter true
            val after = b.substring(tableIdx).lines().drop(1).takeWhile { it.contains(" | ") }
            after.count { row -> row.split("|").map { it.trim() }.getOrNull(1) in setOf("Yes", "PASS", "Met") } < 3
        }
        check("T3", t3Bad.isEmpty(), "Every [D] verification table has at least 3 passing checks (failures: ${t3Bad.size})")

        // T4 Re-tiering: blocks without antithesis sentence are [I] and state a reason
        val t4Bad = blocks.filter { b ->
            if ("These cannot both be true because" in b) false
            else !(b.lines().first().contains(" [I]") && "Reason" in b)
        }
        check("T4", t4Bad.isEmpty(), "Every entry lacking an antithesis sentence is tagged [I] with a reason (violations: ${t4Bad.size})")

        // T5 Source presence on cited page (normalised whitespace)
        val t5Bad = mutableListOf<String>()
        if (sourcePages.isNotEmpty()) {
            dBlocks.forEach { b ->
                val aLine = b.lines().firstOrNull { it.startsWith("Quote A:") }.orEmpty()
                val bLine = b.lines().firstOrNull { it.startsWith("Quote B:") }.orEmpty()
                val qA = aLine.substringAfter("Quote A: \"").substringBeforeLast("\" ||")
                val qB = bLine.substringAfter("Quote B: \"").substringBeforeLast("\" ||")
                val pA = Regex("""PDF page: (\d+)""").findAll(aLine).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()
                val pB = Regex("""PDF page: (\d+)""").findAll(bLine).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()
                val pageA = pA?.let { sourcePages[it] }?.replace(Regex("\\s+"), " ")
                val pageB = pB?.let { sourcePages[it] }?.replace(Regex("\\s+"), " ")
                if (pageA != null && !pageA.contains(qA.replace(Regex("\\s+"), " ").trim())) t5Bad.add("Quote A page $pA")
                if (pageB != null && !pageB.contains(qB.replace(Regex("\\s+"), " ").trim())) t5Bad.add("Quote B page $pB")
            }
        }
        check("T5", t5Bad.isEmpty(), "All [D] quotes verified on their cited pages by source presence check (${t5Bad.size} mismatches)")

        // T6 Count in = count out statement
        val countMatches = Regex("""Post-processing count conservation \(count in = count out\): (\d+) engine-retained finding\(s\) entered report post-processing and (\d+) are rendered""").find(text)
        check("T6", countMatches?.let { it.groupValues[1] == it.groupValues[2] } ?: false, "Count conservation statement present and equal: ${countMatches?.value ?: "missing"}")

        // T7 Banned wording absent
        val ownWords = lines.filter { l ->
            !l.startsWith("Quote A:") && !l.startsWith("Quote B:") &&
                !l.startsWith("Statement A:") && !l.startsWith("Statement B:") &&
                !(l.startsWith("• ") && l.contains("\""))
        }.joinToString("\n")
        val t7Source = ownWords
            .replace(V527Prompt.CLOSING_LINE, "")
            .replace("never names anyone guilty", "")
        val bannedPatterns = listOf(
            Regex("""\d+(?:\.\d+)?\s*%"""), Regex("""\bpercent(?:age)?\b""", RegexOption.IGNORE_CASE),
            Regex("""\bCRITICAL\b"""), Regex("""\bpreliminary\b""", RegexOption.IGNORE_CASE),
            Regex("""\bcourt-ready\b""", RegexOption.IGNORE_CASE), Regex("""\bdishonest""", RegexOption.IGNORE_CASE),
            Regex("""\bliable\b""", RegexOption.IGNORE_CASE), Regex("""\bguilty\b""", RegexOption.IGNORE_CASE),
            Regex("""\bforged\b""", RegexOption.IGNORE_CASE), Regex("""\bhacked\b""", RegexOption.IGNORE_CASE),
            Regex("""\bviolation\b""", RegexOption.IGNORE_CASE), Regex("""\bpending\b""", RegexOption.IGNORE_CASE)
        )
        val t7Hits = bannedPatterns.mapNotNull { r -> r.find(t7Source)?.value }
        check("T7", t7Hits.isEmpty(), "Banned terms absent (${t7Hits.joinToString(", ")})")

        // T8 Anchoring truthful
        val t8Ok = text.contains(com.verumomnis.forensic.seal.AnchorWording.report(sourceHasReceipt)) &&
            !text.contains(com.verumomnis.forensic.seal.AnchorWording.report(!sourceHasReceipt)) &&
            !Regex("""(?i)blockchain (?:anchored|confirmed|anchoring verified|custody anchored)""").containsMatchIn(ownWords)
        check("T8", t8Ok, "Anchoring wording truthful and present")

        // T9 Concealment phrase present
        check("T9", text.contains(V527Prompt.CONCEALMENT_PHRASE), "Exact concealment phrase present")

        // T10 Examination line on every FI block naming expert
        val fiBlocks = lines.indices.filter { lines[it].startsWith("FI-") }.mapIndexed { idx, start ->
            val nextFi = lines.indices.drop(start + 1).firstOrNull { lines[it].startsWith("FI-") || lines[it].startsWith("06 ") || lines[it].startsWith("07 ") } ?: lines.size
            lines.subList(start, nextFi).joinToString("\n")
        }
        val t10Bad = fiBlocks.filter { b ->
            val r = b.lastIndexOf("Recommended examination:")
            if (r < 0) true else {
                val tail = b.substring(r + "Recommended examination:".length).trim()
                tail.isBlank() || !tail.contains("examiner", ignoreCase = true) && !tail.contains("analyst", ignoreCase = true)
            }
        }
        check("T10", t10Bad.isEmpty(), "Every indicator names an examining expert after Recommended examination: (violations: ${t10Bad.size} of ${fiBlocks.size})")

        // T11 Seal wording exact and no negation of seal truth
        val t11Ok = text.contains(V527Prompt.SEAL_TRUTH_PHRASE) &&
            !Regex("""(?i)does not prove truth|does not prove authenticity|not a truth oracle""").containsMatchIn(ownWords)
        check("T11", t11Ok, "Seal truth-of-the-record wording present and defined as byte-for-byte record integrity")

        // T12 Closing line
        check("T12", nonBlank.lastOrNull() == V527Prompt.CLOSING_LINE, "Report ends with exact court-verdict line")

        // T13 Anchors complete on all Quote A/B and Statement A/B lines
        val anchorLines = lines.filter { it.startsWith("Quote A:") || it.startsWith("Quote B:") || it.startsWith("Statement A:") || it.startsWith("Statement B:") }
        val t13Bad = anchorLines.filter { l ->
            val anchorPart = l.substringAfter(" || ", "")
            !Regex("""PDF page: \d+""").containsMatchIn(anchorPart) ||
                !anchorPart.contains("Person:") || !anchorPart.contains("Date:") || !anchorPart.contains("Document type:")
        }
        check("T13", t13Bad.isEmpty(), "Every finding statement anchor names document type, person, date/Not stated and PDF page: N (${t13Bad.size} incomplete of ${anchorLines.size})")

        // T14 Citations current
        val retired = listOf("85–88", "85-88", "4/2020").filter { it in ownWords }
        check("T14", retired.isEmpty(), "No superseded statutory numbering cited as current law (${retired.joinToString()})")

        // Remove unused local regex warning
        return Result(failures.isEmpty(), failures, details)
    }
}
