package com.verumomnis.forensic.seal

import android.content.Context
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Website certificate bundle for one seal.
 *
 * The shareable Seal Certificate omits sender identity, address, GPS and device.
 * Those details are written only on the Private Certificate. The Anchor
 * Certificate is produced when a calendar accepted the delivered-file digest.
 */
object CertificateBundle {

    data class Input(
        val sourceName: String,
        val sealId: String,
        val originalSha512: String,
        val originalSha256: String,
        val deliveredSha512: String,
        val deliveredSha256: String,
        val sealedAtMs: Long,
        val sealType: String,
        val org: String? = null,
        val verifyUrl: String,
        val pageCount: Int,
        val passwordProtected: Boolean,
        val identityPublishedInQr: Boolean,
        val identity: SealMetadataCodec.SealIdentity? = null,
        val gps: String? = null,
        /** Device-reported GPS accuracy in metres, printed beside the coordinates. */
        val gpsAccuracyM: Int? = null,
        val device: String? = null,
        val otsAccepted: Boolean = false,
        val otsDigest: String? = null,
        val priorChain: List<String> = emptyList()
    )

    data class Output(
        val sealCertificate: ByteArray,
        val privateCertificate: ByteArray,
        val anchorCertificate: ByteArray?
    )

    /** [context] lets the phone draw letters the PDF typefaces do not have. */
    fun build(input: Input, context: Context? = null): Output {
        val whenLabel = formatUtc(input.sealedAtMs)
        val typeLabel = if (input.sealType == "commercial" && !input.org.isNullOrBlank()) {
            "Commercial seal - ${input.org}"
        } else {
            "Private seal - free tier"
        }
        val publicRows = mutableListOf(
            "Document" to input.sourceName.ifBlank { "Sealed document" },
            "Seal ID" to input.sealId,
            "Seal type" to typeLabel,
            "Sealed" to whenLabel,
            "Pages" to input.pageCount.toString(),
            "Password protected" to if (input.passwordProtected) "Yes - delivery receipt" else "No",
            "SHA-512 before the seal" to input.originalSha512,
            "SHA-256 before the seal" to input.originalSha256,
            "SHA-512 of the delivered file" to input.deliveredSha512,
            "SHA-256 of the delivered file" to input.deliveredSha256,
            "Verify" to input.verifyUrl
        )
        if (input.priorChain.isNotEmpty()) {
            publicRows += "Earlier seals" to input.priorChain.joinToString(", ")
        }
        val privateRecorded = hasPrivateDetails(input)
        publicRows += "Sender identity and GPS" to when {
            input.identityPublishedInQr && privateRecorded ->
                "Included in the public QR because the sender opted in."
            privateRecorded ->
                "Recorded on the Private Certificate only. They are not in this certificate or the public QR."
            else -> "Not supplied."
        }
        publicRows += "Scope" to "Verum Omnis never accuses or issues verdicts. This certificate records the seal, the hashes and the time."

        val otsDigest = input.otsDigest?.takeIf { input.otsAccepted && it.isNotBlank() }
        val sealSubject = buildString {
            append("SEAL-CERT|")
            append(input.originalSha512)
            append("|")
            append(input.sealId)
            if (otsDigest != null) {
                append("|OTS:")
                append(otsDigest)
            }
        }
        val sealPdf = render(
            context,
            title = "Seal Certificate",
            kicker = "VERUM OMNIS  ·  SHAREABLE RECORD",
            rows = publicRows,
            subject = sealSubject,
            producer = "Verum Omnis Document Sealing Service v1.2.9",
            closing = "Check this seal at verumglobal.foundation/verify.html. Verum Omnis never accuses or issues verdicts."
        )

        val privateRows = mutableListOf(
            "Document" to input.sourceName.ifBlank { "Sealed document" },
            "Seal ID" to input.sealId,
            "Sealed" to whenLabel,
            "Full name" to input.identity?.n.orBlank("Not supplied"),
            "ID / passport number" to input.identity?.id.orBlank("Not supplied"),
            "Physical address" to input.identity?.a.orBlank("Not supplied"),
            "Contact email" to input.identity?.e.orBlank("Not supplied"),
            "GPS coordinates" to input.gps?.takeIf { it.isNotBlank() }?.let { g ->
                g + (input.gpsAccuracyM?.takeIf { it > 0 }?.let { " (±${it}m)" } ?: "")
            }.orBlank("Not recorded"),
            "Device" to input.device.orBlank("Not recorded"),
            "Public QR" to if (input.identityPublishedInQr) {
                "Sender opted in: identity and GPS are also in the public QR."
            } else {
                "Off. Identity and GPS stay in this Private Certificate."
            },
            "SHA-512 before the seal" to input.originalSha512,
            "Verify" to input.verifyUrl
        )
        val privatePdf = render(
            context,
            title = "Private Certificate",
            kicker = "PERSONAL RECORD  ·  DO NOT SHARE",
            rows = privateRows,
            subject = "PRIVATE-CERT|${input.originalSha512}|${input.sealId}",
            producer = "Verum Omnis Document Sealing Service v1.2.9",
            closing = "Keep this file for your own records. Verum Omnis never accuses or issues verdicts."
        )

        val anchorPdf = otsDigest?.let { digest ->
            render(
                context,
                title = "Blockchain Anchor Certificate",
                kicker = "OPENTIMESTAMPS  ·  BITCOIN BLOCKCHAIN",
                rows = listOf(
                    "Document" to input.sourceName.ifBlank { "Sealed document" },
                    "Seal ID" to input.sealId,
                    "SHA-512 before the seal was applied" to input.originalSha512,
                    "SHA-512 of the delivered file" to input.deliveredSha512,
                    "SHA-256 of the exact delivered file bytes" to digest,
                    "Blockchain anchor" to AnchorWording.ANCHORED_IN_FULL,
                    "What the block shows" to "The Bitcoin block shows this delivered file existed no later than that block's time.",
                    "Proof file" to "The matching .ots file is the detached OpenTimestamps proof over the delivered-file digest."
                ),
                subject = "ANCHOR-CERT|$digest|${input.sealId}",
                producer = "Verum Omnis Document Sealing Service v1.3.0",
                closing = "Verum Omnis never accuses or issues verdicts."
            )
        }

        return Output(sealPdf, privatePdf, anchorPdf)
    }

    private fun hasPrivateDetails(input: Input): Boolean =
        input.identity?.n != null || input.identity?.id != null || input.identity?.a != null ||
            input.identity?.e != null || !input.gps.isNullOrBlank() || !input.device.isNullOrBlank()

    private fun String?.orBlank(fallback: String): String = this?.takeIf { it.isNotBlank() } ?: fallback

    private fun formatUtc(timestampMs: Long): String {
        val fmt = SimpleDateFormat("dd MMM yyyy, HH:mm:ss 'UTC'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date(timestampMs))
    }

    private fun render(
        context: Context?,
        title: String,
        kicker: String,
        rows: List<Pair<String, String>>,
        subject: String,
        producer: String,
        closing: String
    ): ByteArray = PDDocument().use { doc ->
        EvidencePages(doc, context, PAPER, VALUE).use { page ->
            page.line(kicker, 8f, ink = GOLD, gap = 14f)
            page.line(title, 22f, PDType1Font.HELVETICA_BOLD, HEADING, 10f)
            for ((label, value) in rows) {
                // A label is never left alone at the foot of a page.
                page.keepTogether(44f)
                page.line(label.uppercase(Locale.US), 7.5f, ink = LABEL, gap = 5f)
                if (HASH.matches(value)) page.hash(value, 9.5f) else page.line(value.ifBlank { "-" }, 10f, gap = 4f)
                page.space(9f)
            }
            page.space(6f)
            page.line(closing, 8f, ink = GOLD)
        }
        doc.documentInformation.apply {
            this.title = title
            this.author = "Verum Omnis"
            this.subject = subject
            this.producer = producer
        }
        ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
    }

    private val HASH = Regex("[0-9a-fA-F]{64}|[0-9a-fA-F]{128}")
    private val PAPER = Rgb(0.016f, 0.051f, 0.106f)
    private val GOLD = Rgb(0.831f, 0.659f, 0.263f)
    private val LABEL = Rgb(0.290f, 0.494f, 0.780f)
    private val HEADING = Rgb(0.973f, 0.976f, 0.980f)
    private val VALUE = Rgb(0.835f, 0.847f, 0.867f)
}
