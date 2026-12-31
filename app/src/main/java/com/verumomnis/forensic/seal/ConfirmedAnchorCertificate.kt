package com.verumomnis.forensic.seal

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Updated Blockchain Anchor Certificate written after a receipt has been upgraded
 * and its Bitcoin block checked. It keeps the sealing time and the Bitcoin block
 * time separate. It states timestamp facts only and gives no verdict.
 */
object ConfirmedAnchorCertificate {
    fun build(
        sourceName: String,
        sealId: String,
        sealedAt: String?,
        receiptDigestHex: String,
        deliveredSha256: String?,
        height: Long,
        blockTime: Long?
    ): ByteArray {
        val zone = ZoneId.systemDefault()
        val fmt = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss", Locale.UK)
        val sealedLabel = sealedAt?.let {
            runCatching { Instant.parse(it).atZone(zone).format(fmt) + " " + zone.id }.getOrDefault(it)
        } ?: "Not recorded"
        val blockLabel = blockTime?.let { Instant.ofEpochSecond(it).atZone(zone).format(fmt) + " " + zone.id }
            ?: "Not reported (the block explorers did not agree on a time)"
        val rows = mutableListOf(
            "Document" to sourceName.ifBlank { "Sealed document" },
            "Seal ID" to sealId.ifBlank { "Not recorded" },
            "Sealing time (the sealing device's clock)" to sealedLabel,
            "Receipt digest (SHA-256)" to receiptDigestHex
        )
        if (deliveredSha256 != null) {
            rows += "SHA-256 of the delivered sealed file" to deliveredSha256
            rows += "Receipt matches the delivered file" to
                if (deliveredSha256.equals(receiptDigestHex, ignoreCase = true)) "Yes - the receipt commits to this file's SHA-256."
                else "No - this receipt commits to a different digest (it may be a legacy receipt)."
        }
        rows += "Bitcoin block" to height.toString()
        rows += "Bitcoin block time" to blockLabel
        rows += "Block check" to "mempool.space and blockstream.info agree that block $height carries this receipt's merkle root."
        rows += "What the block shows" to "The sealed file existed no later than that block's time. The sealing time and the Bitcoin block time are separate."
        rows += "Check it yourself" to "Open the sealed PDF and its .ots receipt at opentimestamps.org, look up block $height at mempool.space, and verify the sealed file at verumglobal.foundation/verify.html."

        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            val width = page.mediaBox.width
            val height2 = page.mediaBox.height
            PDPageContentStream(doc, page).use { cs ->
                cs.setNonStrokingColor(0.016f, 0.051f, 0.106f)
                cs.addRect(0f, 0f, width, height2)
                cs.fill()
                var y = height2 - 58f
                fun line(t: String, font: PDType1Font, size: Float, r: Float, g: Float, b: Float) {
                    cs.beginText(); cs.setFont(font, size); cs.setNonStrokingColor(r, g, b)
                    cs.newLineAtOffset(42f, y); cs.showText(t.replace(Regex("[^\\x20-\\x7e]"), " ")); cs.endText()
                }
                line("OPENTIMESTAMPS  ·  BITCOIN BLOCK CONFIRMED", PDType1Font.HELVETICA, 8f, 0.831f, 0.659f, 0.263f); y -= 24f
                line("Blockchain Anchor Certificate", PDType1Font.HELVETICA_BOLD, 22f, 0.973f, 0.976f, 0.980f); y -= 28f
                for ((label, value) in rows) {
                    if (y < 80f) break
                    line(label.uppercase(Locale.US), PDType1Font.HELVETICA, 7.5f, 0.290f, 0.494f, 0.780f); y -= 12f
                    var rest = value
                    while (rest.isNotEmpty()) {
                        val cut = if (rest.length <= 86) rest.length else (rest.lastIndexOf(' ', 86).takeIf { it > 24 } ?: 86)
                        line(rest.substring(0, cut), PDType1Font.HELVETICA, 9f, 0.835f, 0.847f, 0.867f)
                        rest = rest.substring(cut).trimStart()
                        y -= 11f
                    }
                    y -= 8f
                }
                y = 40f
                line("Verum Omnis never accuses or issues verdicts.", PDType1Font.HELVETICA, 8f, 0.831f, 0.659f, 0.263f)
            }
            doc.documentInformation.apply {
                title = "Blockchain Anchor Certificate (Bitcoin block confirmed)"
                author = "Verum Omnis"
                subject = "ANCHOR-CERT-CONFIRMED|$receiptDigestHex|$sealId|BLOCK:$height"
            }
            return ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
    }
}
