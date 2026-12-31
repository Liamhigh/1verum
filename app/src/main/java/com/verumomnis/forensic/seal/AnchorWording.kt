package com.verumomnis.forensic.seal

import com.verumomnis.forensic.model.OtsStatus

/**
 * How the app speaks of a document whose .ots receipt exists. Founder's ruling, 31 December 2026:
 * with the receipt the document is anchored; Bitcoin only has to process it. The word "pending" is
 * not used. The Bitcoin block is named only once it has been read.
 */
object AnchorWording {
    const val CONFIRMATION = "Bitcoin confirmation normally follows within a couple of hours of sealing."
    const val ANCHORED = "Anchored to the Bitcoin blockchain by its .ots receipt (OpenTimestamps)."
    const val ANCHORED_IN_FULL = "$ANCHORED $CONFIRMATION"

    /** What a report says about its source document. */
    const val REPORT_NOT_PERFORMED = "Anchoring: not performed"
    const val REPORT_ANCHORED = "Anchoring: the source document is anchored to the Bitcoin blockchain by its .ots receipt " +
        "(OpenTimestamps); Bitcoin confirmation normally follows within a couple of hours of sealing"

    fun report(sourceHasReceipt: Boolean) = if (sourceHasReceipt) REPORT_ANCHORED else REPORT_NOT_PERFORMED

    /** A receipt exists only when a calendar accepted the fingerprint and the proof was saved. */
    fun hasReceipt(submission: OtsStatus?, proofPath: String?) =
        !proofPath.isNullOrBlank() && (submission == OtsStatus.PENDING || submission == OtsStatus.CONFIRMED)
}
