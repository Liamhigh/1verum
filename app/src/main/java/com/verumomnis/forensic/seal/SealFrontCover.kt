package com.verumomnis.forensic.seal

import android.graphics.Bitmap
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject

/**
 * Front cover of a sealed bundle, ported from the website's buildSealedPDF()
 * cover block (seal-document.html, founder instruction 8 Dec 2026): a navy page
 * with gold rules, the logo, "SEALED BUNDLE", the document name, the big QR
 * carrying the plain-text seal record ([CoverSealRecord]) and the printed record.
 *
 * Identity, GPS and device rows are printed ONLY when the sealer opted in; otherwise
 * the website's privacy note is printed instead.
 *
 * Coordinates: the page is the first page's size plus the footer band at the
 * bottom ([footerH]); cover coordinates are the website's, shifted up by footerH.
 */
internal object SealFrontCover {

    private val NAVY = floatArrayOf(0x0e / 255f, 0x1a / 255f, 0x2b / 255f)
    private val GOLD = floatArrayOf(0xc9 / 255f, 0xa2 / 255f, 0x27 / 255f)
    private val LIGHT = floatArrayOf(0.85f, 0.88f, 0.92f)
    private val MUTE = floatArrayOf(0.55f, 0.63f, 0.72f)

    data class CoverData(
        val sealId: String,
        val sealedAt: String,
        val sha512: String,
        val pageTotal: Int,
        val title: String,
        val sealType: String,
        val org: String?,
        val bundle: Boolean,
        val optIn: Boolean,
        val gps: String?,
        val gpsAccuracyM: Int?,
        val device: String?,
        val identity: SealMetadataCodec.SealIdentity?,
        val coverQrText: String
    )

    /** Link rectangles to add after drawing: x, y, w, h (PDF coordinates) and the URL. */
    data class LinkBox(val x: Float, val y: Float, val w: Float, val h: Float)

    /** Cover fonts: the website's families, bundled with the app. Falls back to the standard fonts. */
    class CoverFonts(
        val helv: PDFont,
        val helvBold: PDFont,
        val timesBold: PDFont,
        val timesItalic: PDFont,
        val courier: PDFont
    ) {
        companion object {
            fun standard() = CoverFonts(
                PDType1Font.HELVETICA, PDType1Font.HELVETICA_BOLD,
                PDType1Font.TIMES_BOLD, PDType1Font.TIMES_ITALIC, PDType1Font.COURIER
            )

            private fun load(doc: PDDocument, context: android.content.Context?, asset: String, fallback: PDFont): PDFont {
                if (context == null) return fallback
                return runCatching {
                    context.assets.open("fonts/$asset").use { PDType0Font.load(doc, it, true) }
                }.getOrDefault(fallback)
            }

            /**
             * Cormorant Garamond for titles and body text, JetBrains Mono for the seal ID,
             * time, hash and GPS rows, as on the website.
             */
            fun website(doc: PDDocument, context: android.content.Context?) = CoverFonts(
                helv = load(doc, context, "cormorant_garamond_medium.ttf", PDType1Font.HELVETICA),
                helvBold = load(doc, context, "cormorant_garamond_semibold.ttf", PDType1Font.HELVETICA_BOLD),
                timesBold = load(doc, context, "cormorant_garamond_semibold.ttf", PDType1Font.TIMES_BOLD),
                timesItalic = load(doc, context, "cormorant_garamond_italic.ttf", PDType1Font.TIMES_ITALIC),
                courier = load(doc, context, "jetbrains_mono_regular.ttf", PDType1Font.COURIER)
            )
        }
    }

    fun draw(
        doc: PDDocument,
        page: PDPage,
        footerH: Float,
        logo: Bitmap?,
        coverQr: Bitmap?,
        coverQrIsRecord: Boolean,
        data: CoverData,
        fonts: CoverFonts = CoverFonts.standard(),
        context: android.content.Context? = null
    ): List<LinkBox> {
        val links = mutableListOf<LinkBox>()
        val cW = page.mediaBox.width
        val cH = page.mediaBox.height - footerH
        val helv = fonts.helv
        val helvBold = fonts.helvBold
        val timesBold = fonts.timesBold
        val timesItalic = fonts.timesItalic
        val courier = fonts.courier

        fun width(t: String, f: PDFont, s: Float) = f.getStringWidth(safe(t)) / 1000f * s
        fun cx(t: String, f: PDFont, s: Float) = (cW - width(t, f, s)) / 2f

        PDPageContentStream(doc, page).use { cs ->
            fun text(t: String, f: PDFont, s: Float, c: FloatArray, x: Float, y: Float) {
                cs.beginText()
                cs.setFont(f, s)
                cs.setNonStrokingColor(c[0], c[1], c[2])
                cs.newLineAtOffset(x, y + footerH)
                cs.showText(encodable(f, safe(t)))
                cs.endText()
            }
            fun rect(x: Float, y: Float, w: Float, h: Float, c: FloatArray) {
                cs.setNonStrokingColor(c[0], c[1], c[2])
                cs.addRect(x, y + footerH, w, h)
                cs.fill()
            }

            rect(0f, -footerH, cW, cH + footerH, NAVY)
            rect(0f, cH - 6f, cW, 6f, GOLD)
            rect(0f, 0f, cW, 6f, GOLD)

            var cy = cH - 64f
            val logoImg: PDImageXObject? = logo?.let { runCatching {
                // JPEG (DCT) embedding: lossless embedding of this PNG came out with
                // red and blue swapped (a brown box) in the Android PDFBox port.
                val jpg = java.io.ByteArrayOutputStream()
                val flat = Bitmap.createBitmap(it.width, it.height, Bitmap.Config.ARGB_8888)
                android.graphics.Canvas(flat).apply {
                    drawColor(android.graphics.Color.rgb(0x0e, 0x1a, 0x2b))
                    drawBitmap(it, 0f, 0f, null)
                }
                flat.compress(Bitmap.CompressFormat.JPEG, 95, jpg)
                com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory.createFromByteArray(doc, jpg.toByteArray())
            }.getOrNull() }
            if (logoImg != null) {
                val lw = minOf(if (cW > cH) cH * 0.24f else cW * 0.30f, logoImg.width.toFloat())
                val lh = lw * logoImg.height.toFloat() / logoImg.width.toFloat()
                cs.drawImage(logoImg, (cW - lw) / 2f, cy - lh + footerH, lw, lh)
                cy -= lh + 26f
            } else {
                text("VERUM OMNIS", timesBold, 26f, floatArrayOf(1f, 1f, 1f), cx("VERUM OMNIS", timesBold, 26f), cy - 20f)
                cy -= 44f
            }
            text("SEALED BUNDLE", timesBold, 22f, GOLD, cx("SEALED BUNDLE", timesBold, 22f), cy - 18f)
            cy -= 30f
            val nameLines = wrap(data.title.ifBlank { "Document bundle" }, timesItalic, 12f, cW - 120f, ::width)
            if (safe(data.title) == data.title) {
                for (nl in 0 until minOf(nameLines.size, 2)) {
                    text(nameLines[nl], timesItalic, 12f, LIGHT, cx(nameLines[nl], timesItalic, 12f), cy - 12f)
                    cy -= 15f
                }
            } else {
                // A file name in another script, or with an emoji, is printed as it is.
                val words = EvidenceText(doc, context)
                for (nameLine in words.wrap(data.title, timesItalic, 12f, cW - 120f).take(2)) {
                    val w = words.measure(nameLine, timesItalic, 12f)
                    words.draw(cs, nameLine, timesItalic, 12f, (cW - w) / 2f, cy - 12f + footerH, rgb(LIGHT), rgb(NAVY))
                    cy -= 15f
                }
            }
            cy -= 10f
            cs.setStrokingColor(GOLD[0], GOLD[1], GOLD[2])
            cs.setLineWidth(0.8f)
            cs.moveTo(cW / 2f - 150f, cy + footerH)
            cs.lineTo(cW / 2f + 150f, cy + footerH)
            cs.stroke()
            cy -= 26f

            val hashLabel = if (data.bundle) "SHA-512 (ASSEMBLED BUNDLE)" else "SHA-512 (FILE AS UPLOADED)"
            val typeLabel = CoverSealRecord.sealTypeLabel(data.sealType, data.org)
            val rows = mutableListOf<Triple<String, String, PDFont>>()
            rows += Triple("SEAL ID", data.sealId.ifEmpty { "n/a" }, courier)
            rows += Triple("SEALED", data.sealedAt, courier)
            rows += Triple(hashLabel, data.sha512.take(64), courier)
            rows += Triple("", data.sha512.drop(64), courier)
            rows += Triple("PAGES", "${data.pageTotal} (this cover is page 1)", helv)
            if (typeLabel != null) rows += Triple("SEAL TYPE", typeLabel, helv)
            if (data.optIn) {
                if (!data.gps.isNullOrEmpty()) {
                    rows += Triple(
                        "GPS (as entered by the sealer)",
                        data.gps + (if (data.gpsAccuracyM != null && data.gpsAccuracyM != 0) " (accuracy ${data.gpsAccuracyM}m)" else ""),
                        courier
                    )
                }
                if (!data.device.isNullOrEmpty()) rows += Triple("DEVICE (sealer-reported)", data.device, helv)
                data.identity?.let { id ->
                    id.n?.takeIf { it.isNotEmpty() }?.let { rows += Triple("SEALER", it, helv) }
                    id.id?.takeIf { it.isNotEmpty() }?.let { rows += Triple("ID NUMBER", it, courier) }
                    id.e?.takeIf { it.isNotEmpty() }?.let { rows += Triple("EMAIL", it, helv) }
                }
            }
            var sideQr = if (cW > cH) minOf(cW * 0.30f, cy - 90f) else 0f
            if (sideQr < 110f) sideQr = 0f
            val rowX = 64f
            val rowMax = cW - 128f - (if (sideQr > 0f) sideQr + 52f else 0f)
            val rowLines = rows.map { wrap(it.second, it.third, 8.5f, rowMax, ::width) }
            var rowsH = 0f
            for (l in rowLines) rowsH += 13f + l.size * 10f
            val privNote = "Identity, GPS and device details are not printed on a shareable cover. Tick \"include my details in the QR\" before sealing to add them."
            val pnLines = if (data.optIn) emptyList() else wrap(privNote, timesItalic, 7.5f, rowMax, ::width).take(3)
            val noteH = pnLines.size * 9f

            val padQ = 16f
            var qrImg = coverQr?.let { runCatching { LosslessFactory.createFromImage(doc, it) }.getOrNull() }
            val qrAvail = cy - padQ - 50f - rowsH - noteH - 36f
            var qrSide = minOf(cW * 0.66f, cH * 0.40f, qrAvail)
            if (qrSide < 40f && sideQr == 0f) { qrSide = 0f; qrImg = null }
            if (qrImg != null && sideQr > 0f) {
                val sqX = cW - 64f - sideQr
                rect(sqX - padQ, cy - sideQr - padQ, sideQr + padQ * 2, sideQr + padQ * 2, floatArrayOf(1f, 1f, 1f))
                cs.drawImage(qrImg, sqX, cy - sideQr + footerH, sideQr, sideQr)
                links += LinkBox(sqX, cy - sideQr + footerH, sideQr, sideQr)
                val capS = if (coverQrIsRecord) "Scan with a phone camera to read the seal" else "Scan to open the verification page"
                text(capS, helv, 8f, LIGHT, sqX + (sideQr - width(capS, helv, 8f)) / 2f, cy - sideQr - padQ - 12f)
                cy -= 4f
            } else if (qrImg != null) {
                val qx = (cW - qrSide) / 2f
                rect(qx - padQ, cy - qrSide - padQ, qrSide + padQ * 2, qrSide + padQ * 2, floatArrayOf(1f, 1f, 1f))
                cs.drawImage(qrImg, qx, cy - qrSide + footerH, qrSide, qrSide)
                links += LinkBox(qx, cy - qrSide + footerH, qrSide, qrSide)
                cy -= qrSide + padQ + 16f
                val capC = if (coverQrIsRecord) "Scan with any phone camera - the seal details are inside this code"
                    else "Scan with a phone camera to open the verification record"
                text(capC, helv, 9f, LIGHT, cx(capC, helv, 9f), cy)
                cy -= 12f
                val capU = "Online check: verumglobal.foundation/verify.html"
                val ux = cx(capU, helv, 9f)
                text(capU, helv, 9f, GOLD, ux, cy)
                links += lineLink(capU, helv, 9f, ux, cy + footerH, ::width)
                cy -= 22f
            } else {
                val noQr = "QR omitted for this run - the printed record below and the seal footer remain the seal"
                text(noQr, helv, 9f, MUTE, cx(noQr, helv, 9f), cy)
                cy -= 20f
            }

            for (rw in rows.indices) {
                text(rows[rw].first, helvBold, 7.5f, GOLD, rowX, cy)
                val ls = rowLines[rw]
                for (vl in ls.indices) {
                    text(ls[vl], rows[rw].third, 8.5f, LIGHT, rowX, cy - 11f - vl * 10f)
                }
                cy -= 13f + ls.size * 10f
            }
            for (pn in pnLines) {
                text(pn, timesItalic, 7.5f, MUTE, rowX, cy)
                cy -= 9f
            }
        }
        return links
    }

    /** Link box over the "verumglobal.foundation/verify.html" part of a printed line (website voLinkInLine). */
    fun lineLink(
        line: String,
        font: PDFont,
        size: Float,
        x: Float,
        y: Float,
        width: (String, PDFont, Float) -> Float = { t, f, s -> f.getStringWidth(safe(t)) / 1000f * s }
    ): LinkBox {
        val part = "verumglobal.foundation/verify.html"
        val at = line.indexOf(part)
        if (at < 0) return LinkBox(x, y - 3f, width(line, font, size), size + 5f)
        return LinkBox(x + width(line.substring(0, at), font, size), y - 3f, width(part, font, size), size + 5f)
    }

    private fun wrap(
        t: String,
        font: PDFont,
        size: Float,
        maxW: Float,
        width: (String, PDFont, Float) -> Float
    ): List<String> {
        val words = safe(t).split(Regex("\\s+")).filter { it.isNotEmpty() }
        val lines = mutableListOf<String>()
        var cur = ""
        for (w in words) {
            val trial = if (cur.isNotEmpty()) "$cur $w" else w
            if (width(trial, font, size) > maxW && cur.isNotEmpty()) { lines += cur; cur = w } else cur = trial
        }
        if (cur.isNotEmpty()) lines += cur
        return lines.ifEmpty { listOf("") }
    }

    /** Drops characters an embedded font cannot encode, so the cover never fails on a stray glyph. */
    private fun encodable(font: PDFont, text: String): String {
        if (font !is PDType0Font) return text
        val sb = StringBuilder()
        for (ch in text) {
            val ok = runCatching { font.encode(ch.toString()); true }.getOrDefault(false)
            sb.append(if (ok) ch else '?')
        }
        return sb.toString()
    }

    private fun rgb(c: FloatArray) = Rgb(c[0], c[1], c[2])

    /** WinAnsi-safe text, keeping the Latin-1 and typographic characters the website keeps. */
    fun safe(t: String): String {
        val sb = StringBuilder()
        for (ch in t) {
            val c = ch.code
            sb.append(
                if ((c in 0x20..0x7e) || (c in 0xa0..0xff) || c == 0x2013 || c == 0x2014 || c == 0x2018 ||
                    c == 0x2019 || c == 0x201c || c == 0x201d || c == 0x2022 || c == 0x2026
                ) ch else '?'
            )
        }
        return sb.toString()
    }
}
