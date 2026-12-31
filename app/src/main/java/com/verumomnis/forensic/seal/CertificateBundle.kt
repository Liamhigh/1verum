package com.verumomnis.forensic.seal

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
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

    fun build(input: Input): Output {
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
            title = "Private Certificate",
            kicker = "PERSONAL RECORD  ·  DO NOT SHARE",
            rows = privateRows,
            subject = "PRIVATE-CERT|${input.originalSha512}|${input.sealId}",
            producer = "Verum Omnis Document Sealing Service v1.2.9",
            closing = "Keep this file for your own records. Verum Omnis never accuses or issues verdicts."
        )

        val anchorPdf = otsDigest?.let { digest ->
            render(
                title = "Blockchain Anchor Certificate",
                kicker = "OPENTIMESTAMPS  ·  BITCOIN CALENDAR",
                rows = listOf(
                    "Document" to input.sourceName.ifBlank { "Sealed document" },
                    "Seal ID" to input.sealId,
                    "SHA-512 before the seal was applied" to input.originalSha512,
                    "SHA-512 of the delivered file" to input.deliveredSha512,
                    "SHA-256 of the exact delivered file bytes" to digest,
                    "Calendar status" to "Accepted. Bitcoin confirmation is pending.",
                    "What a confirmed block shows" to "A confirmed Bitcoin block shows this delivered file existed no later than that block's time.",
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
        title: String,
        kicker: String,
        rows: List<Pair<String, String>>,
        subject: String,
        producer: String,
        closing: String
    ): ByteArray {
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            val width = page.mediaBox.width
            val height = page.mediaBox.height
            PDPageContentStream(doc, page).use { cs ->
                cs.setNonStrokingColor(0.016f, 0.051f, 0.106f)
                cs.addRect(0f, 0f, width, height)
                cs.fill()
                cs.setNonStrokingColor(0.831f, 0.659f, 0.263f)
                cs.addRect(42f, height - 78f, 64f, 2f)
                cs.fill()
                var y = height - 58f
                y = line(cs, kicker, PDType1Font.HELVETICA, 8f, 0.831f, 0.659f, 0.263f, 42f, y) - 16f
                y = line(cs, title, PDType1Font.HELVETICA_BOLD, 22f, 0.973f, 0.976f, 0.980f, 42f, y) - 18f
                for ((label, value) in rows) {
                    if (y < 72f) break
                    y = line(cs, label.uppercase(Locale.US), PDType1Font.HELVETICA, 7.5f, 0.290f, 0.494f, 0.780f, 42f, y) - 3f
                    for (part in wrap(value, 86)) {
                        if (y < 64f) break
                        y = line(cs, part, PDType1Font.HELVETICA, 9f, 0.835f, 0.847f, 0.867f, 42f, y) - 2f
                    }
                    y -= 8f
                }
                if (y > 48f) {
                    line(cs, closing, PDType1Font.HELVETICA, 8f, 0.831f, 0.659f, 0.263f, 42f, 40f)
                }
            }
            doc.documentInformation.apply {
                this.title = title
                this.author = "Verum Omnis"
                this.subject = subject
                this.producer = producer
            }
            return ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
    }

    private fun wrap(value: String, width: Int): List<String> {
        val clean = sanitize(value).ifBlank { "-" }
        if (clean.length <= width) return listOf(clean)
        val lines = mutableListOf<String>()
        var rest = clean
        while (rest.isNotEmpty()) {
            if (rest.length <= width) {
                lines += rest
                break
            }
            val breakAt = rest.lastIndexOf(' ', width).takeIf { it > 24 } ?: width
            lines += rest.substring(0, breakAt).trimEnd()
            rest = rest.substring(breakAt).trimStart()
        }
        return lines
    }

    private fun line(
        cs: PDPageContentStream,
        text: String,
        font: PDType1Font,
        size: Float,
        r: Float,
        g: Float,
        b: Float,
        x: Float,
        y: Float
    ): Float {
        cs.beginText()
        cs.setFont(font, size)
        cs.setNonStrokingColor(r, g, b)
        cs.newLineAtOffset(x, y)
        cs.showText(sanitize(text))
        cs.endText()
        return y
    }

    private fun sanitize(text: String): String =
        text.replace('—', '-').replace('–', '-').replace('’', '\'')
            .map { ch -> if (ch.code in 32..126) ch else ' ' }
            .joinToString("")
}
