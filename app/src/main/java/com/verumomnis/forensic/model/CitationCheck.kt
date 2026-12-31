package com.verumomnis.forensic.model

import kotlinx.serialization.Serializable

/**
 * Verification outcome for an external legal authority check.
 * No scores, percentages, confidence bands, or verdicts.
 */
@Serializable
enum class CitationCheckStatus {
    /** Citation matched an official or open legal database record with consistent court metadata. */
    VERIFIED,
    /** Citation was located or parsed, but the court label or metadata differs from what the document stated. */
    MISMATCH,
    /** No matching record was returned from the configured free open legal databases. */
    NOT_FOUND
}

@Serializable
enum class CitationKind {
    CASE_NEUTRAL,
    CASE_REPORT,
    STATUTE
}

/**
 * A legal authority citation extracted strictly on-device from sealed evidence or a user query.
 *
 * PRIVACY BOUNDARY: Only [normalizedCitation] (never [sourceDocument], [claimedCourtContext],
 * or any document text) is permitted to leave the device during an online citation lookup.
 */
@Serializable
data class ExtractedCitation(
    val rawCitation: String,
    val normalizedCitation: String,
    val kind: CitationKind,
    /** ISO-style jurisdiction code: ZA, UK, US, EU, UAE, AU, CA, AF, INT. */
    val jurisdiction: String,
    val courtCode: String = "",
    val expectedCourtName: String = "",
    /** C = constitutional/final, A = appeal, H = high/trial, S = special, "" = statute/unknown. */
    val expectedCourtLevel: String = "",
    /** On-device context only: court name claimed in the surrounding text (never transmitted). */
    val claimedCourtContext: String = "",
    /** Optional pinpoint (paragraph, page, section, article) mentioned next to the citation. */
    val pinpoint: String = "",
    /** On-device anchor only: file name or evidence ID (never transmitted). */
    val sourceDocument: String = "",
    /** On-device anchor only: 1-based page number, 0 if unknown (never transmitted). */
    val sourcePage: Int = 0
)

/**
 * Result of checking one legal authority against an external open legal database.
 *
 * Always an external web source — never part of the sealed evidence record.
 */
@Serializable
data class CitationCheckResult(
    val citation: String,
    val kind: CitationKind = CitationKind.CASE_NEUTRAL,
    val jurisdiction: String = "",
    val status: CitationCheckStatus = CitationCheckStatus.NOT_FOUND,
    val officialTitle: String = "",
    val officialCourt: String = "",
    val officialDate: String = "",
    val sourceDatabase: String = "",
    val sourceUrl: String = "",
    val pinpointRequested: String = "",
    val pinpointFound: String = "",
    val sourceDocument: String = "",
    val sourcePage: Int = 0,
    val note: String = "",
    val checkedAtUtc: String = "",
    val isExternalWebSource: Boolean = true
)

/**
 * Bundle of external legal authority verification results for a matter or chat query.
 * Deliberately kept outside any sealed report body.
 */
@Serializable
data class CitationCheckReport(
    val checkedAtUtc: String,
    val startingJurisdiction: String,
    val startingJurisdictionSource: String,
    val engagedJurisdictions: List<String> = emptyList(),
    val results: List<CitationCheckResult> = emptyList()
)
