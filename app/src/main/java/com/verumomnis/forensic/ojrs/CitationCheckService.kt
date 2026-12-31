package com.verumomnis.forensic.ojrs

import com.verumomnis.forensic.model.CitationCheckReport
import com.verumomnis.forensic.model.CitationCheckResult
import com.verumomnis.forensic.model.CitationCheckStatus
import com.verumomnis.forensic.model.CitationKind
import com.verumomnis.forensic.model.ExtractedCitation
import com.verumomnis.forensic.model.GpsRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.time.Instant
import java.util.concurrent.TimeUnit

data class CitationHttpResponse(
    val statusCode: Int,
    val body: String,
    val finalUrl: String = ""
) {
    val isSuccessful: Boolean get() = statusCode in 200..299
}

fun interface CitationHttpClient {
    fun get(url: String): CitationHttpResponse
}

/**
 * Global Legal Authority Citation-Checking Service (v2.1 Paralegal Standard).
 *
 * PRIVACY GUARANTEE:
 * Only the extracted legal citation string ([ExtractedCitation.normalizedCitation]) leaves
 * the device. Document text, file names, party names, seal IDs, and personal data never
 * leave the phone.
 *
 * SEAL BOUNDARY (Alibi Lock):
 * Web citation checks verify external legal authorities only. They never alter, supplement,
 * or rewrite the sealed evidence record. Every result is labelled as an external web source
 * with URL and UTC timestamp checked.
 *
 * FREE / OPEN SOURCES ONLY (no paid APIs, no API keys):
 * - South Africa (ZA): Constitutional Court of South Africa DSpace API (collections.concourt.org.za),
 *   LawLibrary.org.za (Laws.Africa public search API).
 * - Africa (AF): AfricanLII public search API (africanlii.org).
 * - United Kingdom (UK): The National Archives Find Case Law (caselaw.nationalarchives.gov.uk),
 *   BAILII (bailii.org), legislation.gov.uk.
 * - United States (US): Cornell LII (law.cornell.edu) for U.S. Reports (SCOTUS) & U.S. Code.
 * - European Union (EU): EUR-Lex (eur-lex.europa.eu) ELI & CELEX endpoints.
 * - UAE / DIFC: Honest NOT_FOUND with official portal link (uaelegislation.gov.ae blocks automated clients).
 */
class CitationCheckService(
    private val http: CitationHttpClient = defaultHttpClient(),
    private val nowProvider: () -> Instant = { Instant.now() }
) {

    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        private const val USER_AGENT = "VerumOmnis-LegalBrain/1.0 (+https://verumglobal.foundation)"

        fun defaultHttpClient(): CitationHttpClient {
            val client = OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .followRedirects(true)
                .build()
            return CitationHttpClient { url ->
                try {
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", USER_AGENT)
                        .header("Accept", "text/html, application/json, application/xml;q=0.9, */*;q=0.8")
                        .build()
                    client.newCall(req).execute().use { resp ->
                        val body = resp.body?.string()?.take(200_000).orEmpty()
                        CitationHttpResponse(
                            statusCode = resp.code,
                            body = body,
                            finalUrl = resp.request.url.toString()
                        )
                    }
                } catch (_: Exception) {
                    CitationHttpResponse(statusCode = 0, body = "", finalUrl = url)
                }
            }
        }

        internal fun sanitizeOutboundCitation(citation: ExtractedCitation): String =
            citation.normalizedCitation
                .replace(Regex("""[\r\n\t]+"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
                .take(120)

        private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8")

        private fun stripHtml(s: String): String =
            s.replace(Regex("""<[^>]+>"""), " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&sect;", "§")
                .replace(Regex("""\s+"""), " ")
                .trim()
    }

    suspend fun checkAll(
        citations: List<ExtractedCitation>,
        gps: GpsRecord? = null,
        venueCode: String? = null,
        maxCitations: Int = 20
    ): CitationCheckReport = withContext(Dispatchers.IO) {
        val checkedAt = nowProvider().toString()
        val (startingJurisdiction, startingSource) =
            LegalCitationExtractor.resolveStartingJurisdiction(gps, venueCode)
        val engaged = LegalCitationExtractor.engagedJurisdictions(startingJurisdiction, citations)
        val results = citations.take(maxCitations).map { checkOne(it, checkedAt) }
        CitationCheckReport(
            checkedAtUtc = checkedAt,
            startingJurisdiction = startingJurisdiction,
            startingJurisdictionSource = startingSource,
            engagedJurisdictions = engaged,
            results = results
        )
    }

    fun checkOne(
        citation: ExtractedCitation,
        checkedAtUtc: String = nowProvider().toString()
    ): CitationCheckResult {
        val outbound = sanitizeOutboundCitation(citation)
        val rawResult = when (citation.jurisdiction.uppercase()) {
            "ZA" -> checkSouthAfrica(citation, outbound, checkedAtUtc)
            "AF" -> checkAfricanLii(citation, outbound, checkedAtUtc)
            "UK" -> checkUnitedKingdom(citation, outbound, checkedAtUtc)
            "US" -> checkUnitedStates(citation, outbound, checkedAtUtc)
            "EU" -> checkEuropeanUnion(citation, outbound, checkedAtUtc)
            "UAE" -> checkUae(citation, outbound, checkedAtUtc)
            "AU" -> notFoundResult(
                citation, checkedAtUtc,
                "AustLII", "https://www.austlii.edu.au/",
                "AustLII currently blocks automated clients (Cloudflare). Verify this Australian authority manually on austlii.edu.au."
            )
            "CA" -> notFoundResult(
                citation, checkedAtUtc,
                "CanLII", "https://www.canlii.org/",
                "CanLII API requires a registered API key. Verify this Canadian authority manually on canlii.org."
            )
            else -> notFoundResult(
                citation, checkedAtUtc,
                "None", "",
                "No free keyless open legal database is configured for jurisdiction '${citation.jurisdiction}'."
            )
        }
        return applyCourtMismatchCheck(citation, rawResult)
    }

    private fun checkSouthAfrica(
        citation: ExtractedCitation,
        outbound: String,
        checkedAtUtc: String
    ): CitationCheckResult {
        if (citation.kind == CitationKind.CASE_NEUTRAL && citation.courtCode == "ZACC") {
            val cc = lookupConCourtDspace(citation, outbound, checkedAtUtc)
            if (cc != null) return cc
        }

        val ll = lookupLawLibrary(
            baseUrl = "https://lawlibrary.org.za",
            dbName = "LawLibrary.org.za (Laws.Africa)",
            citation = citation,
            outbound = outbound,
            checkedAtUtc = checkedAtUtc
        )
        if (ll != null) return ll

        return notFoundResult(
            citation = citation,
            checkedAtUtc = checkedAtUtc,
            dbName = "LawLibrary.org.za",
            fallbackUrl = "https://lawlibrary.org.za/search/?q=${encode(outbound)}",
            note = "No exact match returned from LawLibrary.org.za for '$outbound'. Older reported decisions may require opening the official court roll or SAFLII in a browser."
        )
    }

    private fun checkAfricanLii(
        citation: ExtractedCitation,
        outbound: String,
        checkedAtUtc: String
    ): CitationCheckResult {
        return lookupLawLibrary(
            baseUrl = "https://africanlii.org",
            dbName = "AfricanLII",
            citation = citation,
            outbound = outbound,
            checkedAtUtc = checkedAtUtc
        ) ?: notFoundResult(
            citation = citation,
            checkedAtUtc = checkedAtUtc,
            dbName = "AfricanLII",
            fallbackUrl = "https://africanlii.org/en/search/?q=${encode(outbound)}",
            note = "No exact match returned from AfricanLII for '$outbound'."
        )
    }

    private fun lookupConCourtDspace(
        citation: ExtractedCitation,
        outbound: String,
        checkedAtUtc: String
    ): CitationCheckResult? {
        val query = encode("dc.identifier.citation:\"$outbound\"")
        val url = "https://collections.concourt.org.za/server/api/discover/search/objects?query=$query&size=3"
        val resp = http.get(url)
        if (!resp.isSuccessful || resp.body.isBlank()) return null

        return runCatching {
            val root = json.parseToJsonElement(resp.body).jsonObject
            val objs = root["_embedded"]?.jsonObject
                ?.get("searchResult")?.jsonObject
                ?.get("_embedded")?.jsonObject
                ?.get("objects")?.jsonArray
                ?: return null

            for (el in objs) {
                val item = el.jsonObject["_embedded"]?.jsonObject
                    ?.get("indexableObject")?.jsonObject ?: continue
                val uuid = item["uuid"]?.jsonPrimitive?.content.orEmpty()
                val name = item["name"]?.jsonPrimitive?.content.orEmpty()
                val meta = item["metadata"]?.jsonObject
                val citVal = meta?.get("dc.identifier.citation")?.jsonArray
                    ?.firstOrNull()?.jsonObject?.get("value")?.jsonPrimitive?.content.orEmpty()
                val dateVal = meta?.get("dc.date.issued")?.jsonArray
                    ?.firstOrNull()?.jsonObject?.get("value")?.jsonPrimitive?.content.orEmpty()

                if (citVal.equals(outbound, ignoreCase = true) ||
                    citVal.replace(Regex("""\s+"""), " ").contains(outbound, ignoreCase = true)
                ) {
                    val itemUrl = if (uuid.isNotBlank()) "https://collections.concourt.org.za/items/$uuid" else url
                    return CitationCheckResult(
                        citation = outbound,
                        kind = citation.kind,
                        jurisdiction = "ZA",
                        status = CitationCheckStatus.VERIFIED,
                        officialTitle = name,
                        officialCourt = "Constitutional Court of South Africa",
                        officialDate = dateVal,
                        sourceDatabase = "Constitutional Court of South Africa (Official Archive)",
                        sourceUrl = itemUrl,
                        pinpointRequested = citation.pinpoint,
                        sourceDocument = citation.sourceDocument,
                        sourcePage = citation.sourcePage,
                        note = "Verified against the official Constitutional Court of South Africa archive.",
                        checkedAtUtc = checkedAtUtc
                    )
                }
            }
            null
        }.getOrNull()
    }

    private fun lookupLawLibrary(
        baseUrl: String,
        dbName: String,
        citation: ExtractedCitation,
        outbound: String,
        checkedAtUtc: String
    ): CitationCheckResult? {
        val searchUrl = "$baseUrl/search/api/documents/?search=${encode(outbound)}"
        val resp = http.get(searchUrl)
        if (!resp.isSuccessful || resp.body.isBlank()) return null

        val resultsHtml = runCatching {
            json.parseToJsonElement(resp.body).jsonObject["results_html"]?.jsonPrimitive?.content
        }.getOrNull() ?: return null

        val liRegex = Regex("""<li\s+class="[^"]*hit[^"]*"[^>]*>([\s\S]*?)</li>""", RegexOption.IGNORE_CASE)
        val linkRegex = Regex("""<a[^>]+href="([^"]+)"[^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
        val spanRegex = Regex("""<span\s+class="me-3">([\s\S]*?)</span>""", RegexOption.IGNORE_CASE)
        val italicRegex = Regex("""<i>([\s\S]*?)</i>""", RegexOption.IGNORE_CASE)

        for (liMatch in liRegex.findAll(resultsHtml).take(5)) {
            val block = liMatch.groupValues[1]
            val link = linkRegex.find(block) ?: continue
            val href = link.groupValues[1].trim()
            val title = stripHtml(link.groupValues[2])
            val italics = italicRegex.findAll(block).map { stripHtml(it.groupValues[1]) }.filter { it.isNotBlank() }.toList()
            val spans = spanRegex.findAll(block).map { stripHtml(it.groupValues[1]) }.filter { it.isNotBlank() }.toList()
            val date = spans.getOrNull(0).orEmpty()
            val court = spans.getOrNull(1).orEmpty()
            val combined = (listOf(title) + italics).joinToString(" | ")

            if (matchesLawLibraryHit(citation, outbound, combined, href)) {
                val fullUrl = if (href.startsWith("http")) href else "$baseUrl$href"
                return CitationCheckResult(
                    citation = outbound,
                    kind = citation.kind,
                    jurisdiction = citation.jurisdiction,
                    status = CitationCheckStatus.VERIFIED,
                    officialTitle = title,
                    officialCourt = court.ifBlank { citation.expectedCourtName },
                    officialDate = date,
                    sourceDatabase = dbName,
                    sourceUrl = fullUrl,
                    pinpointRequested = citation.pinpoint,
                    sourceDocument = citation.sourceDocument,
                    sourcePage = citation.sourcePage,
                    note = if (italics.isNotEmpty()) {
                        "Verified on $dbName. Parallel/citation metadata: ${italics.joinToString("; ")}."
                    } else {
                        "Verified on $dbName."
                    },
                    checkedAtUtc = checkedAtUtc
                )
            }
        }
        return null
    }

    private fun matchesLawLibraryHit(
        citation: ExtractedCitation,
        outbound: String,
        combinedText: String,
        href: String
    ): Boolean {
        val normCombined = combinedText.replace(Regex("""\s+"""), " ")
        return when (citation.kind) {
            CitationKind.CASE_NEUTRAL -> {
                if (normCombined.contains(outbound, ignoreCase = true)) return true
                val m = Regex("""\[(\d{4})\]\s+([A-Za-z]+)\s+(\d+)""").find(outbound) ?: return false
                val expectedUri = "/judgment/${m.groupValues[2].lowercase()}/${m.groupValues[1]}/${m.groupValues[3]}"
                href.lowercase().contains(expectedUri)
            }
            CitationKind.CASE_REPORT -> {
                val core = outbound.replace(Regex("""\s*\([A-Z]{1,4}\)\s*$"""), "").trim()
                normCombined.contains(core, ignoreCase = true)
            }
            CitationKind.STATUTE -> {
                val m = Regex("""(\d{1,3})\s+of\s+(\d{4})""").find(outbound)
                if (m != null) {
                    val num = m.groupValues[1]
                    val year = m.groupValues[2]
                    href.lowercase().contains("/act/$year/$num") ||
                        normCombined.contains("Act $num of $year", ignoreCase = true)
                } else {
                    normCombined.contains(outbound, ignoreCase = true)
                }
            }
        }
    }

    private fun checkUnitedKingdom(
        citation: ExtractedCitation,
        outbound: String,
        checkedAtUtc: String
    ): CitationCheckResult {
        if (citation.kind == CitationKind.STATUTE) {
            return lookupUkLegislation(citation, outbound, checkedAtUtc)
        }

        val m = Regex("""\[(\d{4})\]\s+(UKSC|UKHL|UKPC|EWCA\s+(?:Civ|Crim)|EWHC|EWFC|EWCOP|UKUT|UKFTT|UKEAT|CSIH|CSOH|HCJAC)\s+(\d+)""", RegexOption.IGNORE_CASE)
            .find(outbound)
        if (m != null) {
            val year = m.groupValues[1]
            val courtRaw = m.groupValues[2].replace(Regex("""\s+"""), " ").trim()
            val num = m.groupValues[3]
            val tnaPath = when (courtRaw.uppercase()) {
                "EWCA CIV" -> "ewca/civ/$year/$num"
                "EWCA CRIM" -> "ewca/crim/$year/$num"
                else -> "${courtRaw.lowercase()}/$year/$num"
            }
            val tnaUrl = "https://caselaw.nationalarchives.gov.uk/$tnaPath"
            val tnaResp = http.get(tnaUrl)
            if (tnaResp.isSuccessful && tnaResp.body.isNotBlank()) {
                val title = extractHtmlTitle(tnaResp.body)
                    .replace(Regex("""\s*-\s*Find Case Law.*$""", RegexOption.IGNORE_CASE), "")
                    .trim()
                val pinpointFound = findPinpointInBody(tnaResp.body, citation.pinpoint)
                return CitationCheckResult(
                    citation = outbound,
                    kind = citation.kind,
                    jurisdiction = "UK",
                    status = CitationCheckStatus.VERIFIED,
                    officialTitle = title,
                    officialCourt = citation.expectedCourtName.ifBlank { courtRaw },
                    sourceDatabase = "The National Archives — Find Case Law (UK)",
                    sourceUrl = tnaResp.finalUrl.ifBlank { tnaUrl },
                    pinpointRequested = citation.pinpoint,
                    pinpointFound = pinpointFound,
                    sourceDocument = citation.sourceDocument,
                    sourcePage = citation.sourcePage,
                    note = "Verified against The National Archives Find Case Law (official UK judgment repository).",
                    checkedAtUtc = checkedAtUtc
                )
            }

            val bailiiUrl = buildBailiiUrl(courtRaw.uppercase(), year, num)
            if (bailiiUrl != null) {
                val bResp = http.get(bailiiUrl)
                if (bResp.isSuccessful && bResp.body.isNotBlank()) {
                    val title = extractHtmlTitle(bResp.body)
                    val pinpointFound = findPinpointInBody(bResp.body, citation.pinpoint)
                    return CitationCheckResult(
                        citation = outbound,
                        kind = citation.kind,
                        jurisdiction = "UK",
                        status = CitationCheckStatus.VERIFIED,
                        officialTitle = title,
                        officialCourt = citation.expectedCourtName.ifBlank { courtRaw },
                        sourceDatabase = "BAILII",
                        sourceUrl = bResp.finalUrl.ifBlank { bailiiUrl },
                        pinpointRequested = citation.pinpoint,
                        pinpointFound = pinpointFound,
                        sourceDocument = citation.sourceDocument,
                        sourcePage = citation.sourcePage,
                        note = "Verified on BAILII.",
                        checkedAtUtc = checkedAtUtc
                    )
                }
            }
        }

        return notFoundResult(
            citation = citation,
            checkedAtUtc = checkedAtUtc,
            dbName = "The National Archives Find Case Law / BAILII",
            fallbackUrl = "https://caselaw.nationalarchives.gov.uk/judgments/search?query=${encode(outbound)}",
            note = "No exact match returned from The National Archives Find Case Law or BAILII for '$outbound'."
        )
    }

    private fun buildBailiiUrl(courtUpper: String, year: String, num: String): String? = when (courtUpper) {
        "UKSC" -> "https://www.bailii.org/uk/cases/UKSC/$year/$num.html"
        "UKHL" -> "https://www.bailii.org/uk/cases/UKHL/$year/$num.html"
        "UKPC" -> "https://www.bailii.org/uk/cases/UKPC/$year/$num.html"
        "EWCA CIV" -> "https://www.bailii.org/ew/cases/EWCA/Civ/$year/$num.html"
        "EWCA CRIM" -> "https://www.bailii.org/ew/cases/EWCA/Crim/$year/$num.html"
        "CSIH" -> "https://www.bailii.org/scot/cases/ScotCS/$year/${year}_CSIH_$num.html"
        "CSOH" -> "https://www.bailii.org/scot/cases/ScotCS/$year/${year}_CSOH_$num.html"
        else -> null
    }

    private fun lookupUkLegislation(
        citation: ExtractedCitation,
        outbound: String,
        checkedAtUtc: String
    ): CitationCheckResult {
        val m = Regex("""^(.+?\bAct)\s+(\d{4})$""", RegexOption.IGNORE_CASE).find(outbound)
        val titleQuery = m?.groupValues?.get(1)?.trim() ?: outbound
        val year = m?.groupValues?.get(2).orEmpty()
        val feedUrl = "https://www.legislation.gov.uk/ukpga/data.feed?title=${encode(titleQuery)}" +
            (if (year.isNotBlank()) "&year=$year" else "")
        val resp = http.get(feedUrl)
        if (resp.isSuccessful && resp.body.contains("<entry", ignoreCase = true)) {
            val entryBlock = Regex("""<entry[^>]*>([\s\S]*?)</entry>""", RegexOption.IGNORE_CASE)
                .find(resp.body)?.groupValues?.get(1).orEmpty()
            val entryTitle = Regex("""<title[^>]*>([\s\S]*?)</title>""", RegexOption.IGNORE_CASE)
                .find(entryBlock)?.groupValues?.get(1)?.let { stripHtml(it) }.orEmpty()
            val entryHref = Regex("""<link[^>]+href="(https://www\.legislation\.gov\.uk/[^"]+)"[^>]*>""", RegexOption.IGNORE_CASE)
                .find(entryBlock)?.groupValues?.get(1).orEmpty()
            if (entryTitle.isNotBlank()) {
                return CitationCheckResult(
                    citation = outbound,
                    kind = CitationKind.STATUTE,
                    jurisdiction = "UK",
                    status = CitationCheckStatus.VERIFIED,
                    officialTitle = entryTitle,
                    officialCourt = "Parliament of the United Kingdom",
                    officialDate = year,
                    sourceDatabase = "legislation.gov.uk (The National Archives)",
                    sourceUrl = entryHref.ifBlank { feedUrl },
                    pinpointRequested = citation.pinpoint,
                    sourceDocument = citation.sourceDocument,
                    sourcePage = citation.sourcePage,
                    note = "Verified against official UK legislation feed (legislation.gov.uk).",
                    checkedAtUtc = checkedAtUtc
                )
            }
        }
        return notFoundResult(
            citation = citation,
            checkedAtUtc = checkedAtUtc,
            dbName = "legislation.gov.uk",
            fallbackUrl = "https://www.legislation.gov.uk/search?title=${encode(titleQuery)}",
            note = "No matching UK Act returned from legislation.gov.uk for '$outbound'."
        )
    }

    private fun checkUnitedStates(
        citation: ExtractedCitation,
        outbound: String,
        checkedAtUtc: String
    ): CitationCheckResult {
        if (citation.kind == CitationKind.STATUTE) {
            val m = Regex("""^(\d{1,2})\s+U\.S\.C\.?\s*§\s*(\d+[A-Za-z0-9-]*)""", RegexOption.IGNORE_CASE).find(outbound)
            if (m != null) {
                val title = m.groupValues[1]
                val section = m.groupValues[2]
                val url = "https://www.law.cornell.edu/uscode/text/$title/$section"
                val resp = http.get(url)
                if (resp.isSuccessful && resp.body.isNotBlank()) {
                    val pageTitle = extractHtmlTitle(resp.body)
                    return CitationCheckResult(
                        citation = outbound,
                        kind = CitationKind.STATUTE,
                        jurisdiction = "US",
                        status = CitationCheckStatus.VERIFIED,
                        officialTitle = pageTitle.substringBefore(" | ").trim(),
                        officialCourt = "United States Code (Congress)",
                        sourceDatabase = "Cornell Legal Information Institute (LII)",
                        sourceUrl = resp.finalUrl.ifBlank { url },
                        pinpointRequested = citation.pinpoint,
                        sourceDocument = citation.sourceDocument,
                        sourcePage = citation.sourcePage,
                        note = "Verified on Cornell LII U.S. Code.",
                        checkedAtUtc = checkedAtUtc
                    )
                }
            }
        }

        val scotus = Regex("""^(\d{1,4})\s+U\.S\.\s+(\d{1,4})$""", RegexOption.IGNORE_CASE).find(outbound)
        if (scotus != null) {
            val vol = scotus.groupValues[1]
            val page = scotus.groupValues[2]
            val url = "https://www.law.cornell.edu/supremecourt/text/$vol/$page"
            val resp = http.get(url)
            if (resp.isSuccessful && resp.body.isNotBlank()) {
                val pageTitle = extractHtmlTitle(resp.body).substringBefore(" | ").trim()
                return CitationCheckResult(
                    citation = outbound,
                    kind = citation.kind,
                    jurisdiction = "US",
                    status = CitationCheckStatus.VERIFIED,
                    officialTitle = pageTitle,
                    officialCourt = "Supreme Court of the United States",
                    sourceDatabase = "Cornell Legal Information Institute (LII)",
                    sourceUrl = resp.finalUrl.ifBlank { url },
                    pinpointRequested = citation.pinpoint,
                    sourceDocument = citation.sourceDocument,
                    sourcePage = citation.sourcePage,
                    note = "Verified on Cornell LII Supreme Court collection.",
                    checkedAtUtc = checkedAtUtc
                )
            }
        }

        return notFoundResult(
            citation = citation,
            checkedAtUtc = checkedAtUtc,
            dbName = "Cornell LII / CourtListener",
            fallbackUrl = "https://www.courtlistener.com/?q=${encode(outbound)}",
            note = "Lower US federal and state courts are not covered by Cornell LII's keyless direct lookup, and CourtListener's API requires a free API token. Verify manually on courtlistener.com."
        )
    }

    private fun checkEuropeanUnion(
        citation: ExtractedCitation,
        outbound: String,
        checkedAtUtc: String
    ): CitationCheckResult {
        val regDir = Regex("""^(Regulation|Directive)\s+(?:\(EU\)\s+)?(\d{4})/(\d+)""", RegexOption.IGNORE_CASE).find(outbound)
        if (regDir != null) {
            val typeSlug = if (regDir.groupValues[1].equals("Regulation", ignoreCase = true)) "reg" else "dir"
            val year = regDir.groupValues[2]
            val num = regDir.groupValues[3]
            val url = "https://eur-lex.europa.eu/eli/$typeSlug/$year/$num/oj"
            val resp = http.get(url)
            if (resp.isSuccessful && resp.body.isNotBlank()) {
                val title = extractHtmlTitle(resp.body)
                return CitationCheckResult(
                    citation = outbound,
                    kind = CitationKind.STATUTE,
                    jurisdiction = "EU",
                    status = CitationCheckStatus.VERIFIED,
                    officialTitle = title,
                    officialCourt = "European Union (Official Journal)",
                    officialDate = year,
                    sourceDatabase = "EUR-Lex",
                    sourceUrl = resp.finalUrl.ifBlank { url },
                    pinpointRequested = citation.pinpoint,
                    sourceDocument = citation.sourceDocument,
                    sourcePage = citation.sourcePage,
                    note = "Verified via EUR-Lex European Legislation Identifier (ELI).",
                    checkedAtUtc = checkedAtUtc
                )
            }
        }

        val cjeu = Regex("""^Case\s+([CT])-(\d+)/(\d{2})$""", RegexOption.IGNORE_CASE).find(outbound)
        if (cjeu != null) {
            val courtLetter = cjeu.groupValues[1].uppercase()
            val caseNum = cjeu.groupValues[2].padStart(4, '0')
            val yy = cjeu.groupValues[3].toInt()
            val fullYear = if (yy >= 50) 1900 + yy else 2000 + yy
            val celexType = if (courtLetter == "C") "CJ" else "TJ"
            val celex = "6${fullYear}${celexType}${caseNum}"
            val url = "https://eur-lex.europa.eu/legal-content/EN/TXT/?uri=CELEX:$celex"
            val resp = http.get(url)
            if (resp.isSuccessful && resp.body.isNotBlank()) {
                val title = extractHtmlTitle(resp.body)
                return CitationCheckResult(
                    citation = outbound,
                    kind = CitationKind.CASE_NEUTRAL,
                    jurisdiction = "EU",
                    status = CitationCheckStatus.VERIFIED,
                    officialTitle = title,
                    officialCourt = "Court of Justice of the European Union",
                    sourceDatabase = "EUR-Lex",
                    sourceUrl = resp.finalUrl.ifBlank { url },
                    pinpointRequested = citation.pinpoint,
                    sourceDocument = citation.sourceDocument,
                    sourcePage = citation.sourcePage,
                    note = "Verified via EUR-Lex CELEX $celex.",
                    checkedAtUtc = checkedAtUtc
                )
            }
        }

        return notFoundResult(
            citation = citation,
            checkedAtUtc = checkedAtUtc,
            dbName = "EUR-Lex",
            fallbackUrl = "https://eur-lex.europa.eu/search.html?text=${encode(outbound)}",
            note = "No direct ELI/CELEX record returned from EUR-Lex for '$outbound'."
        )
    }

    private fun checkUae(
        citation: ExtractedCitation,
        outbound: String,
        checkedAtUtc: String
    ): CitationCheckResult {
        if (outbound.contains("DIFC", ignoreCase = true)) {
            return notFoundResult(
                citation = citation,
                checkedAtUtc = checkedAtUtc,
                dbName = "DIFC Courts",
                fallbackUrl = "https://www.difccourts.ae/rules-decisions/judgments-orders",
                note = "DIFC Courts does not expose a keyless structured citation-lookup API. Verify '$outbound' directly on difccourts.ae."
            )
        }
        return notFoundResult(
            citation = citation,
            checkedAtUtc = checkedAtUtc,
            dbName = "UAE Official Legislation Portal",
            fallbackUrl = "https://uaelegislation.gov.ae/en/legislations",
            note = "The UAE Official Legislation Portal (uaelegislation.gov.ae) blocks automated non-browser clients (Cloudflare). Verify '$outbound' manually in a browser."
        )
    }

    private fun applyCourtMismatchCheck(
        citation: ExtractedCitation,
        result: CitationCheckResult
    ): CitationCheckResult {
        val claimed = citation.claimedCourtContext.trim()
        if (claimed.isBlank()) return result
        val actualCourt = result.officialCourt.ifBlank { citation.expectedCourtName }
        if (actualCourt.isBlank()) return result

        val claimedIsSca = claimed.equals("Supreme Court of Appeal", ignoreCase = true)
        val actualIsSca = actualCourt.contains("Supreme Court of Appeal", ignoreCase = true) ||
            actualCourt.contains("Appellate Division", ignoreCase = true)
        val claimedIsCc = claimed.equals("Constitutional Court", ignoreCase = true)
        val actualIsCc = actualCourt.contains("Constitutional Court", ignoreCase = true)
        val claimedIsUksc = claimed.equals("Supreme Court of the United Kingdom", ignoreCase = true)
        val actualIsUksc = actualCourt.contains("Supreme Court of the United Kingdom", ignoreCase = true)

        val mismatch = (claimedIsSca && !actualIsSca) ||
            (claimedIsCc && !actualIsCc) ||
            (claimedIsUksc && !actualIsUksc)

        if (!mismatch) return result

        val correctionNote =
            "Court label mismatch: the document context refers to '$claimed', but the citation '${citation.normalizedCitation}' " +
                "is a decision of $actualCourt. The sealed record is unchanged; use this wording note in future copies or submissions."
        val mergedNote = if (result.note.isBlank()) correctionNote else "$correctionNote (${result.note})"
        return result.copy(
            status = CitationCheckStatus.MISMATCH,
            officialCourt = actualCourt,
            note = mergedNote
        )
    }

    private fun notFoundResult(
        citation: ExtractedCitation,
        checkedAtUtc: String,
        dbName: String,
        fallbackUrl: String,
        note: String
    ): CitationCheckResult = CitationCheckResult(
        citation = sanitizeOutboundCitation(citation),
        kind = citation.kind,
        jurisdiction = citation.jurisdiction,
        status = CitationCheckStatus.NOT_FOUND,
        officialCourt = citation.expectedCourtName,
        sourceDatabase = dbName,
        sourceUrl = fallbackUrl,
        pinpointRequested = citation.pinpoint,
        sourceDocument = citation.sourceDocument,
        sourcePage = citation.sourcePage,
        note = note,
        checkedAtUtc = checkedAtUtc
    )

    private fun extractHtmlTitle(html: String): String =
        Regex("""<title[^>]*>([\s\S]*?)</title>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.let { stripHtml(it) }.orEmpty()

    private fun findPinpointInBody(html: String, pinpoint: String): String {
        if (pinpoint.isBlank()) return ""
        val num = Regex("""\d+""").find(pinpoint)?.value ?: return ""
        val text = stripHtml(html)
        return if (Regex("""(?:\[$num\]|\bparagraph\s+$num\b|\bpara\.?\s+$num\b)""", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
            "Paragraph $num located in official text"
        } else {
            ""
        }
    }

    fun formatReportSection(report: CitationCheckReport): String = buildString {
        appendLine("EXTERNAL LEGAL AUTHORITY CHECK (WEB SOURCES — NOT PART OF THE SEALED RECORD)")
        appendLine("Checked (UTC): ${report.checkedAtUtc}")
        appendLine("Starting jurisdiction: ${report.startingJurisdiction} (${report.startingJurisdictionSource})")
        appendLine("Jurisdictions engaged: ${report.engagedJurisdictions.joinToString(", ")}")
        appendLine("Boundary: Only legal citation strings were queried against open legal databases. No sealed document text or personal data left this device. The sealed record is unchanged.")
        appendLine()
        if (report.results.isEmpty()) {
            appendLine("No formal case or statute citations were extracted for external verification.")
        } else {
            report.results.forEachIndexed { idx, r ->
                val anchor = buildString {
                    if (r.sourceDocument.isNotBlank()) append(r.sourceDocument)
                    if (r.sourcePage > 0) append(if (isNotEmpty()) ", p.${r.sourcePage}" else "p.${r.sourcePage}")
                }
                appendLine("${idx + 1}. [${r.status.name}] ${r.citation} (${r.jurisdiction})")
                if (r.officialTitle.isNotBlank()) appendLine("   Title: ${r.officialTitle}")
                if (r.officialCourt.isNotBlank()) appendLine("   Court / Body: ${r.officialCourt}")
                if (r.officialDate.isNotBlank()) appendLine("   Date: ${r.officialDate}")
                if (r.pinpointRequested.isNotBlank()) {
                    append("   Pinpoint: ${r.pinpointRequested}")
                    if (r.pinpointFound.isNotBlank()) append(" — ${r.pinpointFound}")
                    appendLine()
                }
                if (anchor.isNotBlank()) appendLine("   Record anchor: $anchor")
                if (r.note.isNotBlank()) appendLine("   Note: ${r.note}")
                if (r.sourceUrl.isNotBlank()) appendLine("   External source (${r.sourceDatabase}, checked ${r.checkedAtUtc}): ${r.sourceUrl}")
                appendLine()
            }
        }
        appendLine("The verdict on any named person is reserved for the court.")
    }

    fun formatChatSummary(report: CitationCheckReport): String = buildString {
        val verified = report.results.count { it.status == CitationCheckStatus.VERIFIED }
        val mismatched = report.results.count { it.status == CitationCheckStatus.MISMATCH }
        val notFound = report.results.count { it.status == CitationCheckStatus.NOT_FOUND }
        appendLine("External legal authority check complete (checked ${report.checkedAtUtc}).")
        appendLine("Starting jurisdiction: ${report.startingJurisdiction} (${report.startingJurisdictionSource})")
        appendLine("Engaged jurisdictions: ${report.engagedJurisdictions.joinToString(", ")}")
        appendLine("Summary: $verified verified · $mismatched mismatch · $notFound not found.")
        appendLine("Note: These results are from external open legal databases and are NOT part of the sealed record. Only citation strings left the device.")
        appendLine()
        report.results.forEach { r ->
            append("• [${r.status.name}] ${r.citation}")
            if (r.officialCourt.isNotBlank()) append(" — ${r.officialCourt}")
            appendLine()
            if (r.officialTitle.isNotBlank()) appendLine("  ${r.officialTitle}")
            if (r.note.isNotBlank()) appendLine("  ${r.note}")
            if (r.sourceUrl.isNotBlank()) appendLine("  Source: ${r.sourceUrl}")
        }
    }.trim()
}
