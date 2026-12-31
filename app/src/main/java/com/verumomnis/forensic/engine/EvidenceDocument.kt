package com.verumomnis.forensic.engine

import com.verumomnis.forensic.model.GpsRecord

/** Raw input to the forensic engine: an ingested document plus capture context. */
data class EvidenceDocument(
    val evidenceId: String,
    val fileName: String,
    val type: String,
    val text: String,
    val sha512: String,
    val gps: GpsRecord? = null,
    /** Optional structured financials parsed from the document. */
    val revenue: Double? = null,
    val expenses: Double? = null,
    /** Optional document metadata for B2 tamper detection. */
    val creatorTool: String? = null,
    val documentKind: String? = null,
    val extractionCoverage: com.verumomnis.forensic.model.PdfExtractionCoverage? = null,
    /** Original uploaded bytes retained for sealed-source AI extraction and independent inspection. */
    val originalBytes: ByteArray? = null,
    val sealId: String? = null,
    /** Null inherits the run's legal track explicitly; non-null tracks are enforced. */
    val track: String? = null,
    /** B2 visual/pixel, OCR cross-check and PDFBox structural integrity signals (never proof of forgery). */
    val visualForensicSignals: List<String> = emptyList(),
    /** Explicit B2 coverage counts and scope notes for report disclosure. */
    val visualForensicSummary: List<String> = emptyList(),
    /** The sealed document has an .ots receipt, so the report says it is anchored. */
    val hasOtsReceipt: Boolean = false
)
