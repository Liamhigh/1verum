package com.verumomnis.forensic.model

import kotlinx.serialization.Serializable

/** Explicit parent/derivative references; filenames are never used to infer identity. */
@Serializable
data class LinkedDocumentRecord(
    val id: String,
    val sourceName: String,
    val sourceSha512: String,
    val createdAt: String,
    val sourcePath: String,
    val forensicRequested: Boolean,
    val sealedPdfPath: String? = null,
    val reportPdfPath: String? = null,
    val timestampProofPath: String? = null,
    val reportReference: String? = null,
    val timestampSubmission: OtsStatus? = null,
    val timestampVerification: OtsVerifyResult? = null,
    /** True when the selected file was a verified sealed original and was NOT sealed again. */
    val sourceAlreadySealed: Boolean = false,
    /** Seal ID covering [sealedPdfPath] (new seal, or the verified existing seal). */
    val sealId: String? = null,
    /** SHA-512 of the exact sealed PDF bytes at [sealedPdfPath]. */
    val sealedSha512: String? = null,
    /** Device-clock seal time recorded in the seal metadata (not an external timestamp). */
    val sealedAt: String? = null,
    /** How the existing seal was verified, or why earlier seal traces do not cover this file. */
    val sealCheckBasis: String? = null,
    /** Earlier seal IDs detected in this file that do not cover it (e.g. a combined bundle). */
    val earlierSealIds: List<String> = emptyList(),
    /** Original component PDFs and their page positions inside a merged bundle. */
    val bundleSources: List<BundleDocumentProvenance> = emptyList(),
    /** Shareable seal certificate. Older links omit this and stay readable. */
    val sealCertificatePath: String? = null,
    /** Personal record. Identity and GPS live here unless the sender opted into the public QR. */
    val privateCertificatePath: String? = null,
    /** Written only when a calendar accepted the delivered-file digest. */
    val anchorCertificatePath: String? = null,
    val passwordProtected: Boolean = false,
    val identityInPublicQr: Boolean = false
)
