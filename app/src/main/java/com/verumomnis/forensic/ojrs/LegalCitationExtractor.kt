package com.verumomnis.forensic.ojrs

import com.verumomnis.forensic.engine.EvidenceDocument
import com.verumomnis.forensic.engine.JurisdictionService
import com.verumomnis.forensic.model.CitationKind
import com.verumomnis.forensic.model.ExtractedCitation
import com.verumomnis.forensic.model.GpsRecord

/**
 * On-device legal citation extractor and multi-jurisdiction detector.
 *
 * Extracts case neutral citations, law-report citations, and statutory citations across
 * South Africa, UK, US, EU, UAE/DIFC, Australia, Canada, and broader African jurisdictions.
 *
 * Also determines:
 * 1. The starting jurisdiction from the scan's GPS coordinates (or selected venue), and
 * 2. Every additional jurisdiction engaged by the legal authorities cited in the documents
 *    (for example, a cross-border South Africa + UAE matter).
 *
 * All extraction runs strictly on-device. Nothing is transmitted here.
 */
object LegalCitationExtractor {

    data class CourtMeta(
        val jurisdiction: String,
        val courtName: String,
        val level: String // C = constitutional/final, A = appeal, H = high/trial, S = special
    )

    /** Neutral citation court codes aligned with Verum Omnis case-citation table. */
    val NEUTRAL_COURTS: Map<String, CourtMeta> = mapOf(
        // South Africa
        "ZACC" to CourtMeta("ZA", "Constitutional Court of South Africa", "C"),
        "ZASCA" to CourtMeta("ZA", "Supreme Court of Appeal of South Africa", "A"),
        "ZAGPJHC" to CourtMeta("ZA", "High Court of South Africa, Gauteng Local Division, Johannesburg", "H"),
        "ZAGPPHC" to CourtMeta("ZA", "High Court of South Africa, Gauteng Division, Pretoria", "H"),
        "ZAKZDHC" to CourtMeta("ZA", "High Court of South Africa, KwaZulu-Natal Local Division, Durban", "H"),
        "ZAKZPHC" to CourtMeta("ZA", "High Court of South Africa, KwaZulu-Natal Division, Pietermaritzburg", "H"),
        "ZAWCHC" to CourtMeta("ZA", "High Court of South Africa, Western Cape Division", "H"),
        "ZAECELLC" to CourtMeta("ZA", "High Court of South Africa, Eastern Cape Local Division, East London", "H"),
        "ZAECGHC" to CourtMeta("ZA", "High Court of South Africa, Eastern Cape Division, Grahamstown", "H"),
        "ZAECMKHC" to CourtMeta("ZA", "High Court of South Africa, Eastern Cape Division, Makhanda", "H"),
        "ZAECMHC" to CourtMeta("ZA", "High Court of South Africa, Eastern Cape Local Division, Mthatha", "H"),
        "ZAECPEHC" to CourtMeta("ZA", "High Court of South Africa, Eastern Cape Local Division, Port Elizabeth", "H"),
        "ZAECQBHC" to CourtMeta("ZA", "High Court of South Africa, Eastern Cape Local Division, Gqeberha", "H"),
        "ZAFSHC" to CourtMeta("ZA", "High Court of South Africa, Free State Division", "H"),
        "ZALMPPHC" to CourtMeta("ZA", "High Court of South Africa, Limpopo Division", "H"),
        "ZAMPMBHC" to CourtMeta("ZA", "High Court of South Africa, Mpumalanga Division", "H"),
        "ZANWHC" to CourtMeta("ZA", "High Court of South Africa, North West Division", "H"),
        "ZANCHC" to CourtMeta("ZA", "High Court of South Africa, Northern Cape Division", "H"),
        "ZALAC" to CourtMeta("ZA", "Labour Appeal Court of South Africa", "S"),
        "ZALC" to CourtMeta("ZA", "Labour Court of South Africa", "S"),
        "ZALCJHB" to CourtMeta("ZA", "Labour Court of South Africa, Johannesburg", "S"),
        "ZALCCT" to CourtMeta("ZA", "Labour Court of South Africa, Cape Town", "S"),
        "ZALCD" to CourtMeta("ZA", "Labour Court of South Africa, Durban", "S"),
        "ZALCC" to CourtMeta("ZA", "Land Claims Court of South Africa", "S"),
        "ZACAC" to CourtMeta("ZA", "Competition Appeal Court of South Africa", "S"),
        "ZACT" to CourtMeta("ZA", "Competition Tribunal of South Africa", "S"),
        "ZAEQC" to CourtMeta("ZA", "Equality Court of South Africa", "S"),
        "ZATC" to CourtMeta("ZA", "Tax Court of South Africa", "S"),
        // United Kingdom
        "UKSC" to CourtMeta("UK", "Supreme Court of the United Kingdom", "C"),
        "UKHL" to CourtMeta("UK", "House of Lords", "C"),
        "UKPC" to CourtMeta("UK", "Judicial Committee of the Privy Council", "C"),
        "EWCA CIV" to CourtMeta("UK", "Court of Appeal of England and Wales (Civil Division)", "A"),
        "EWCA CRIM" to CourtMeta("UK", "Court of Appeal of England and Wales (Criminal Division)", "A"),
        "EWHC" to CourtMeta("UK", "High Court of England and Wales", "H"),
        "EWFC" to CourtMeta("UK", "Family Court of England and Wales", "S"),
        "EWCOP" to CourtMeta("UK", "Court of Protection", "S"),
        "UKUT" to CourtMeta("UK", "Upper Tribunal", "S"),
        "UKFTT" to CourtMeta("UK", "First-tier Tribunal", "S"),
        "UKEAT" to CourtMeta("UK", "Employment Appeal Tribunal", "S"),
        "CSIH" to CourtMeta("UK", "Court of Session, Inner House", "A"),
        "CSOH" to CourtMeta("UK", "Court of Session, Outer House", "H"),
        "HCJAC" to CourtMeta("UK", "High Court of Justiciary, Appeal Court", "A"),
        // Australia
        "HCA" to CourtMeta("AU", "High Court of Australia", "C"),
        "FCAFC" to CourtMeta("AU", "Full Court of the Federal Court of Australia", "A"),
        "FCA" to CourtMeta("AU", "Federal Court of Australia", "H"),
        "NSWCA" to CourtMeta("AU", "Court of Appeal of New South Wales", "A"),
        "VSCA" to CourtMeta("AU", "Court of Appeal of Victoria", "A"),
        // Canada
        "SCC" to CourtMeta("CA", "Supreme Court of Canada", "C"),
        "ONCA" to CourtMeta("CA", "Court of Appeal for Ontario", "A"),
        "BCCA" to CourtMeta("CA", "Court of Appeal for British Columbia", "A"),
        // UAE / DIFC
        "DIFC CA" to CourtMeta("UAE", "DIFC Court of Appeal", "A"),
        "DIFC CFI" to CourtMeta("UAE", "DIFC Court of First Instance", "H"),
        "DIFC SCT" to CourtMeta("UAE", "DIFC Small Claims Tribunal", "S"),
        "DIFC" to CourtMeta("UAE", "DIFC Courts", "H")
    )

    /** South African law-report court division abbreviations in parentheses, e.g. 2001 (1) SA 673 (E). */
    val SA_REPORT_DIVISIONS: Map<String, CourtMeta> = mapOf(
        "CC" to CourtMeta("ZA", "Constitutional Court of South Africa", "C"),
        "SCA" to CourtMeta("ZA", "Supreme Court of Appeal of South Africa", "A"),
        "A" to CourtMeta("ZA", "Appellate Division / Supreme Court of Appeal", "A"),
        "E" to CourtMeta("ZA", "Eastern Cape Division (High Court)", "H"),
        "ECG" to CourtMeta("ZA", "Eastern Cape Division, Grahamstown (High Court)", "H"),
        "ECM" to CourtMeta("ZA", "Eastern Cape Division, Makhanda (High Court)", "H"),
        "ECP" to CourtMeta("ZA", "Eastern Cape Local Division, Port Elizabeth (High Court)", "H"),
        "W" to CourtMeta("ZA", "Witwatersrand Local Division (High Court)", "H"),
        "T" to CourtMeta("ZA", "Transvaal Provincial Division (High Court)", "H"),
        "C" to CourtMeta("ZA", "Cape Provincial Division (High Court)", "H"),
        "N" to CourtMeta("ZA", "Natal Provincial Division (High Court)", "H"),
        "D" to CourtMeta("ZA", "Durban and Coast Local Division (High Court)", "H"),
        "O" to CourtMeta("ZA", "Orange Free State Provincial Division (High Court)", "H"),
        "GP" to CourtMeta("ZA", "Gauteng Division, Pretoria (High Court)", "H"),
        "GJ" to CourtMeta("ZA", "Gauteng Local Division, Johannesburg (High Court)", "H"),
        "KZP" to CourtMeta("ZA", "KwaZulu-Natal Division, Pietermaritzburg (High Court)", "H"),
        "KZD" to CourtMeta("ZA", "KwaZulu-Natal Local Division, Durban (High Court)", "H"),
        "WCC" to CourtMeta("ZA", "Western Cape Division (High Court)", "H"),
        "FB" to CourtMeta("ZA", "Free State Division (High Court)", "H"),
        "LAC" to CourtMeta("ZA", "Labour Appeal Court", "S"),
        "LC" to CourtMeta("ZA", "Labour Court", "S")
    )

    // Neutral citations: [2020] ZASCA 60, [2015] UKSC 67, [2020] EWCA Civ 123, [2022] EWHC 456 (Comm), 2014 SCC 71, [2020] DIFC CA 001
    private val NEUTRAL_REGEX = Regex(
        """(?:\[(\d{4})\]|(\b\d{4}))\s+(ZACC|ZASCA|ZA[A-Z]{2,6}HC|ZALAC|ZALC(?:JHB|CT|D)?|ZALCC|ZACAC|ZACT|ZAEQC|ZATC|UKSC|UKHL|UKPC|EWCA\s+(?:Civ|Crim)|EWHC|EWFC|EWCOP|UKUT|UKFTT|UKEAT|CSIH|CSOH|HCJAC|HCA|FCAFC|FCA|NSWCA|VSCA|SCC|ONCA|BCCA|DIFC(?:\s+(?:CA|CFI|SCT))?)\s+(\d{1,5})(?:\s*\([A-Za-z0-9 &]+\))?""",
        RegexOption.IGNORE_CASE
    )

    // SA law reports: 2001 (1) SA 673 (E), 2008 (6) SA 483 (W), 2015 (8) BCLR 904 (CC), [2001] 4 All SA 250 (A)
    private val SA_REPORT_REGEX = Regex(
        """(?:\[(\d{4})\]|\b(\d{4}))\s*(?:\((\d{1,2})\)|(\d{1,2}))\s+(SA|BCLR|SACR|All\s+SA|SAJHR)\s+(\d{1,4})\s*\(([A-Z]{1,4})\)"""
    )

    // US case reports: 347 U.S. 483, 550 U.S. 544, 123 F.3d 456, 456 F. Supp. 2d 789
    private val US_REPORT_REGEX = Regex(
        """\b(\d{1,4})\s+(U\.S\.|S\.\s*Ct\.|F\.4th|F\.3d|F\.2d|F\.\s*Supp\.\s*(?:3d|2d)?)\s+(\d{1,4})\b"""
    )

    // US Code statutes: 18 U.S.C. § 1621, 15 U.S.C. § 7001
    private val US_CODE_REGEX = Regex(
        """\b(\d{1,2})\s+U\.S\.C\.?\s*(?:§+|s\.|sec\.?)\s*(\d+[A-Za-z0-9-]*)""",
        RegexOption.IGNORE_CASE
    )

    // EU legislation & CJEU: Regulation (EU) 2016/679, Regulation (EU) No 910/2014, Directive 2011/7/EU
    private val EU_REG_DIR_REGEX = Regex(
        """\b(Regulation|Directive)\s+\(?(?:EU|EC)\)?\s*(?:No\.?\s*)?(\d{4})/(\d+)(?:/(?:EU|EC))?|\b(Directive)\s+(\d{4})/(\d+)/(EU|EC)\b""",
        RegexOption.IGNORE_CASE
    )
    private val EU_CASE_REGEX = Regex(
        """\b(ECLI:EU:[A-Z]:\d{4}:\d+|Case\s+[CT]-\d+/\d{2})\b""",
        RegexOption.IGNORE_CASE
    )

    // UAE Federal / Decree-Law / DIFC Law
    private val UAE_STATUTE_REGEX = Regex(
        """\b((?:UAE\s+)?Federal\s+(?:Decree[- ]?)?Law\s+(?:No\.?\s*)?\d+\s+(?:of\s+\d{4}|/\s*\d{4})|DIFC\s+Law\s+No\.?\s*\d+\s+of\s+\d{4})""",
        RegexOption.IGNORE_CASE
    )

    // South African Acts: Petroleum Products Act 120 of 1977, Companies Act 71 of 2008
    private val ZA_STATUTE_REGEX = Regex(
        """\b([A-Z][A-Za-z\s&-]{2,60}?\bAct)\s+(?:No\.?\s*)?(\d{1,3})\s+of\s+(\d{4})\b"""
    )

    // UK Acts: Equality Act 2010, Companies Act 2006
    private val UK_STATUTE_REGEX = Regex(
        """\b([A-Z][A-Za-z\s&-]{2,45}?\bAct)\s+((?:19|20)\d{2})\b(?!\s+of\b)"""
    )

    // Pinpoint immediately following a citation
    private val PINPOINT_REGEX = Regex(
        """^[\s,;:(]*(?:at\s+)?((?:paras?\.?|paragraphs?)\s*\d+(?:\s*(?:[-–—]|to|and)\s*\d+)?|\[\d{1,4}\]|(?:ss?\.?|sections?)\s*\d+[A-Za-z]?(?:\(\d+\))?(?:\s*(?:[-–—]|to|and)\s*\d+[A-Za-z]?)?|(?:Arts?\.?|Articles?)\s*\d+(?:\(\d+\))?)""",
        RegexOption.IGNORE_CASE
    )

    fun resolveStartingJurisdiction(gps: GpsRecord?, venueCode: String?): Pair<String, String> {
        if (!venueCode.isNullOrBlank()) {
            val country = countryFromVenueCode(venueCode)
            return country to "Selected venue $venueCode"
        }
        if (gps != null) {
            val resolved = JurisdictionService.resolve(gps, null)
            val country = if (resolved.jurisdiction.isNotBlank() && resolved.jurisdiction != "UNMAPPED") {
                countryFromVenueCode(resolved.jurisdiction)
            } else {
                countryFromGlobalGps(gps)
            }
            val label = if (resolved.jurisdiction.isNotBlank() && resolved.jurisdiction != "UNMAPPED") resolved.jurisdiction else country
            return country to "GPS (%.4f, %.4f) -> %s".format(gps.latitude, gps.longitude, label)
        }
        return "INT" to "No GPS or venue recorded"
    }

    fun countryFromVenueCode(code: String): String {
        val u = code.trim().uppercase()
        return when {
            u.startsWith("ZA") -> "ZA"
            u.startsWith("UAE") || u.contains("DIFC") -> "UAE"
            u.startsWith("UK") || u == "GB" -> "UK"
            u.startsWith("US") -> "US"
            u.startsWith("EU") -> "EU"
            u.startsWith("AU") -> "AU"
            u.startsWith("CA") -> "CA"
            else -> u.substringBefore("-").ifBlank { "INT" }
        }
    }

    private fun countryFromGlobalGps(gps: GpsRecord): String {
        val lat = gps.latitude
        val lon = gps.longitude
        return when {
            lat in -35.0..-22.0 && lon in 16.0..33.5 -> "ZA"
            lat in 22.5..26.5 && lon in 51.0..56.5 -> "UAE"
            lat in 49.0..61.0 && lon in -8.5..2.0 -> "UK"
            lat in 24.0..49.5 && lon in -125.0..-66.0 -> "US"
            lat in 41.7..83.1 && lon in -141.0..-52.6 -> "CA"
            lat in -44.0..-10.0 && lon in 112.0..154.0 -> "AU"
            lat in 35.0..71.0 && lon in -10.0..32.0 -> "EU"
            lat in -35.0..37.0 && lon in -18.0..52.0 -> "AF"
            else -> "INT"
        }
    }

    fun engagedJurisdictions(
        startingJurisdiction: String,
        citations: List<ExtractedCitation>
    ): List<String> {
        val set = linkedSetOf<String>()
        if (startingJurisdiction.isNotBlank() && startingJurisdiction != "INT") {
            set += startingJurisdiction
        }
        citations.forEach { c ->
            if (c.jurisdiction.isNotBlank() && c.jurisdiction != "INT") {
                set += c.jurisdiction
            }
        }
        if (set.isEmpty()) set += "INT"
        return set.toList()
    }

    fun extractFromDocuments(
        documents: List<EvidenceDocument>,
        defaultJurisdiction: String = "INT"
    ): List<ExtractedCitation> {
        val all = mutableListOf<ExtractedCitation>()
        documents.forEach { doc ->
            val pages = doc.extractionCoverage?.pages.orEmpty()
                .mapNotNull { p -> p.extractedText?.takeIf { it.isNotBlank() }?.let { p.page to it } }
                .ifEmpty { listOf(0 to doc.text) }
            pages.forEach { (page, text) ->
                all += extractFromText(
                    text = text,
                    sourceDocument = doc.fileName.ifBlank { doc.evidenceId },
                    sourcePage = page,
                    defaultJurisdiction = defaultJurisdiction
                )
            }
        }
        return deduplicate(all)
    }

    fun extractFromText(
        text: String,
        sourceDocument: String = "",
        sourcePage: Int = 0,
        defaultJurisdiction: String = "INT"
    ): List<ExtractedCitation> {
        if (text.isBlank()) return emptyList()
        val found = mutableListOf<ExtractedCitation>()

        // 1. Neutral citations
        NEUTRAL_REGEX.findAll(text).forEach { m ->
            val year = m.groupValues[1].ifBlank { m.groupValues[2] }
            val rawCode = m.groupValues[3].replace(Regex("""\s+"""), " ").trim()
            val codeKey = rawCode.uppercase()
            val num = m.groupValues[4]
            val meta = NEUTRAL_COURTS[codeKey]
            val normalized = if (codeKey == "SCC") "$year $codeKey $num" else "[$year] $rawCode $num"
            val pinpoint = extractPinpointAfter(text, m.range.last + 1)
            val claimed = detectClaimedCourtContext(text, m.range.first)
            found += ExtractedCitation(
                rawCitation = m.value.trim(),
                normalizedCitation = normalized,
                kind = CitationKind.CASE_NEUTRAL,
                jurisdiction = meta?.jurisdiction ?: defaultJurisdiction,
                courtCode = codeKey,
                expectedCourtName = meta?.courtName ?: "",
                expectedCourtLevel = meta?.level ?: "",
                claimedCourtContext = claimed,
                pinpoint = pinpoint,
                sourceDocument = sourceDocument,
                sourcePage = sourcePage
            )
        }

        // 2. South African law report citations: 2001 (1) SA 673 (E)
        SA_REPORT_REGEX.findAll(text).forEach { m ->
            val year = m.groupValues[1].ifBlank { m.groupValues[2] }
            val vol = m.groupValues[3].ifBlank { m.groupValues[4] }
            val series = m.groupValues[5].replace(Regex("""\s+"""), " ")
            val page = m.groupValues[6]
            val div = m.groupValues[7].uppercase()
            val meta = SA_REPORT_DIVISIONS[div]
            val normalized = if (series.equals("All SA", ignoreCase = true)) {
                "[$year] $vol All SA $page ($div)"
            } else {
                "$year ($vol) $series $page ($div)"
            }
            val pinpoint = extractPinpointAfter(text, m.range.last + 1)
            val claimed = detectClaimedCourtContext(text, m.range.first)
            found += ExtractedCitation(
                rawCitation = m.value.trim(),
                normalizedCitation = normalized,
                kind = CitationKind.CASE_REPORT,
                jurisdiction = "ZA",
                courtCode = div,
                expectedCourtName = meta?.courtName ?: "South African Court ($div)",
                expectedCourtLevel = meta?.level ?: "",
                claimedCourtContext = claimed,
                pinpoint = pinpoint,
                sourceDocument = sourceDocument,
                sourcePage = sourcePage
            )
        }

        // 3. US case report citations: 347 U.S. 483
        US_REPORT_REGEX.findAll(text).forEach { m ->
            val vol = m.groupValues[1]
            val reporter = m.groupValues[2].replace(Regex("""\s+"""), " ").trim()
            val page = m.groupValues[3]
            val normalized = "$vol $reporter $page"
            val isScotus = reporter.equals("U.S.", ignoreCase = true) || reporter.replace(" ", "").equals("S.Ct.", ignoreCase = true)
            val pinpoint = extractPinpointAfter(text, m.range.last + 1)
            found += ExtractedCitation(
                rawCitation = m.value.trim(),
                normalizedCitation = normalized,
                kind = CitationKind.CASE_REPORT,
                jurisdiction = "US",
                courtCode = if (isScotus) "SCOTUS" else reporter,
                expectedCourtName = if (isScotus) "Supreme Court of the United States" else "United States Federal Court",
                expectedCourtLevel = if (isScotus) "C" else "A",
                claimedCourtContext = detectClaimedCourtContext(text, m.range.first),
                pinpoint = pinpoint,
                sourceDocument = sourceDocument,
                sourcePage = sourcePage
            )
        }

        // 4. US Code statutes: 18 U.S.C. § 1621
        US_CODE_REGEX.findAll(text).forEach { m ->
            val title = m.groupValues[1]
            val sec = m.groupValues[2]
            found += ExtractedCitation(
                rawCitation = m.value.trim(),
                normalizedCitation = "$title U.S.C. § $sec",
                kind = CitationKind.STATUTE,
                jurisdiction = "US",
                pinpoint = "§ $sec",
                sourceDocument = sourceDocument,
                sourcePage = sourcePage
            )
        }

        // 5. EU Regulations / Directives
        EU_REG_DIR_REGEX.findAll(text).forEach { m ->
            val normalized = if (m.groupValues[1].isNotBlank()) {
                val type = m.groupValues[1].replaceFirstChar { it.uppercase() }
                "$type (EU) ${m.groupValues[2]}/${m.groupValues[3]}"
            } else {
                "Directive ${m.groupValues[5]}/${m.groupValues[6]}/${m.groupValues[7].uppercase()}"
            }
            found += ExtractedCitation(
                rawCitation = m.value.trim(),
                normalizedCitation = normalized,
                kind = CitationKind.STATUTE,
                jurisdiction = "EU",
                pinpoint = extractPinpointAfter(text, m.range.last + 1),
                sourceDocument = sourceDocument,
                sourcePage = sourcePage
            )
        }

        // 6. EU CJEU cases
        EU_CASE_REGEX.findAll(text).forEach { m ->
            val norm = m.groupValues[1].replace(Regex("""\s+"""), " ").trim()
            found += ExtractedCitation(
                rawCitation = m.value.trim(),
                normalizedCitation = norm,
                kind = CitationKind.CASE_NEUTRAL,
                jurisdiction = "EU",
                courtCode = "CJEU",
                expectedCourtName = "Court of Justice of the European Union",
                expectedCourtLevel = "C",
                pinpoint = extractPinpointAfter(text, m.range.last + 1),
                sourceDocument = sourceDocument,
                sourcePage = sourcePage
            )
        }

        // 7. UAE Federal / Decree-Law / DIFC statutes
        UAE_STATUTE_REGEX.findAll(text).forEach { m ->
            val norm = m.groupValues[1].replace(Regex("""\s+"""), " ").trim()
            found += ExtractedCitation(
                rawCitation = m.value.trim(),
                normalizedCitation = norm,
                kind = CitationKind.STATUTE,
                jurisdiction = "UAE",
                pinpoint = extractPinpointAfter(text, m.range.last + 1),
                sourceDocument = sourceDocument,
                sourcePage = sourcePage
            )
        }

        // 8. South African Acts: Petroleum Products Act 120 of 1977
        ZA_STATUTE_REGEX.findAll(text).forEach { m ->
            val title = cleanActTitle(m.groupValues[1])
            if (title.length >= 5) {
                val num = m.groupValues[2]
                val year = m.groupValues[3]
                found += ExtractedCitation(
                    rawCitation = m.value.trim(),
                    normalizedCitation = "$title $num of $year",
                    kind = CitationKind.STATUTE,
                    jurisdiction = "ZA",
                    pinpoint = extractPinpointAfter(text, m.range.last + 1),
                    sourceDocument = sourceDocument,
                    sourcePage = sourcePage
                )
            }
        }

        // 9. UK Acts
        UK_STATUTE_REGEX.findAll(text).forEach { m ->
            val title = cleanActTitle(m.groupValues[1])
            val year = m.groupValues[2]
            val nearby = text.substring(maxOf(0, m.range.first - 60), minOf(text.length, m.range.last + 40))
            val looksSa = Regex("""\b\d+\s+of\s+\d{4}\b|South Africa|RSA""", RegexOption.IGNORE_CASE).containsMatchIn(nearby)
            val isKnownUkOrUkContext = defaultJurisdiction == "UK" ||
                Regex("""\bUK\b|United Kingdom|England|Wales|Scotland|Equality Act 2010|Companies Act 2006|Fraud Act 2006|Human Rights Act 1998|Bribery Act 2010|Arbitration Act 1996""", RegexOption.IGNORE_CASE)
                    .containsMatchIn(nearby)
            if (!looksSa && isKnownUkOrUkContext && title.length >= 5) {
                found += ExtractedCitation(
                    rawCitation = m.value.trim(),
                    normalizedCitation = "$title $year",
                    kind = CitationKind.STATUTE,
                    jurisdiction = "UK",
                    pinpoint = extractPinpointAfter(text, m.range.last + 1),
                    sourceDocument = sourceDocument,
                    sourcePage = sourcePage
                )
            }
        }

        return deduplicate(found)
    }

    private fun cleanActTitle(raw: String): String {
        val trimmed = raw.replace(Regex("""\s+"""), " ").trim()
        return trimmed.replace(Regex("""^(?:Under|In|Of|By|The|And|Or|See|Per|Pursuant\s+to)\s+(?:the\s+)?""", RegexOption.IGNORE_CASE), "").trim()
    }

    private fun extractPinpointAfter(text: String, startIndex: Int): String {
        if (startIndex >= text.length) return ""
        val tail = text.substring(startIndex, minOf(text.length, startIndex + 60))
        return PINPOINT_REGEX.find(tail)?.groupValues?.get(1)?.trim().orEmpty()
    }

    private fun detectClaimedCourtContext(text: String, matchStart: Int): String {
        val rawWindow = text.substring(maxOf(0, matchStart - 220), matchStart)
        val lastBreak = maxOf(
            rawWindow.lastIndexOf(';'),
            rawWindow.lastIndexOf("\n\n"),
            Regex("""(?<!\bv)(?<!\bNo)(?<!\b[A-Z])\.\s+""").findAll(rawWindow).lastOrNull()?.range?.last ?: -1
        )
        val window = if (lastBreak >= 0) rawWindow.substring(lastBreak + 1) else rawWindow
        return when {
            Regex("""Supreme\s+Court\s+of\s+Appeal|\bSCA\s+authority\b""", RegexOption.IGNORE_CASE).containsMatchIn(window) ->
                "Supreme Court of Appeal"
            Regex("""Constitutional\s+Court\s+(?:authority|decision|judgment)""", RegexOption.IGNORE_CASE).containsMatchIn(window) ->
                "Constitutional Court"
            Regex("""Supreme\s+Court\s+of\s+the\s+United\s+Kingdom""", RegexOption.IGNORE_CASE).containsMatchIn(window) ->
                "Supreme Court of the United Kingdom"
            Regex("""Court\s+of\s+Appeal""", RegexOption.IGNORE_CASE).containsMatchIn(window) ->
                "Court of Appeal"
            else -> ""
        }
    }

    private fun deduplicate(list: List<ExtractedCitation>): List<ExtractedCitation> {
        val seen = LinkedHashMap<String, ExtractedCitation>()
        for (item in list) {
            val key = "${item.jurisdiction}|${item.kind}|${item.normalizedCitation.uppercase()}"
            val existing = seen[key]
            if (existing == null) {
                seen[key] = item
            } else if (existing.pinpoint.isBlank() && item.pinpoint.isNotBlank()) {
                seen[key] = existing.copy(pinpoint = item.pinpoint)
            }
        }
        return seen.values.toList()
    }
}
