package com.verumomnis.forensic.seal

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLDecoder

/**
 * A one-page PDF with a QR code for a file on the sender's own Google Drive.
 * Only a Google Drive link is accepted, and it is rewritten from its parts.
 * The page does not open the link and does not judge the file.
 * Sharing still goes through [SealedExportGateway], which seals this page before it leaves.
 */
object DriveQrPage {
    data class Parsed(val ok: Boolean, val url: String = "", val kind: String = "", val error: String = "")

    private val id = Regex("[A-Za-z0-9_-]{10,}")

    fun parseDriveLink(input: String?): Parsed {
        val text = input?.trim().orEmpty()
        if (text.isEmpty()) return Parsed(false, error = "Paste the Google Drive link first.")
        val found = Regex("(?:https?://)?(?:drive|docs)\\.google\\.com/[^\\s<>\"']+", RegexOption.IGNORE_CASE).find(text)
        val before = if (found != null && found.range.first > 0) text[found.range.first - 1] else null
        if (found == null || (before != null && before !in " \t<(\"'[:")) {
            return Parsed(false, error = "This is not a Google Drive link. In Google Drive, open the file's menu, tap Share, then Copy link.")
        }
        val address = found.value.replace(Regex("[^A-Za-z0-9_/=-]+$"), "")
        val uri = runCatching {
            val withScheme = address.replace(Regex("^http:", RegexOption.IGNORE_CASE), "https:")
            URI(if (withScheme.startsWith("https:", true)) withScheme else "https://$withScheme")
        }.getOrNull() ?: return Parsed(false, error = "This link could not be read. Copy it again from Google Drive.")
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path.orEmpty()
        val query = queryMap(uri.rawQuery)
        var fileId: String? = null
        var kind = "file"
        var url: String? = null
        if (host == "drive.google.com") {
            Regex("/folders/(" + id.pattern + ")(?:/|$)").find(path)?.let { fileId = it.groupValues[1]; kind = "folder" }
            if (fileId == null) Regex("^/file/(?:u/\\d+/)?d/(" + id.pattern + ")(?:/|$)").find(path)?.let { fileId = it.groupValues[1] }
            if (fileId == null && path.matches(Regex("^/(?:open|uc|folderview)$")) && id.matches(query["id"].orEmpty())) {
                fileId = query["id"]
                if (path == "/folderview") kind = "folder"
            }
            if (fileId != null) {
                url = if (kind == "folder") "https://drive.google.com/drive/folders/$fileId"
                else if (path == "/open") "https://drive.google.com/open?id=$fileId"
                else "https://drive.google.com/file/d/$fileId/view"
            }
        } else if (host == "docs.google.com") {
            Regex("^/(document|spreadsheets|presentation)/(?:u/\\d+/)?d/(" + id.pattern + ")(?:/|$)").find(path)?.let {
                fileId = it.groupValues[2]
                url = "https://docs.google.com/" + it.groupValues[1] + "/d/$fileId/view"
            }
        }
        if (url == null) {
            return Parsed(false, error = "This link opens Google Drive itself, not one file or folder. Open the file's menu, tap Share, then Copy link.")
        }
        val key = query["resourcekey"]
        if (key != null && Regex("[A-Za-z0-9_-]{1,80}").matches(key)) {
            url += (if (url!!.contains("?")) "&" else "?") + "resourcekey=" + key
        }
        return Parsed(true, url!!, kind)
    }

    private fun queryMap(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return raw.split("&").mapNotNull {
            val p = it.split("=", limit = 2)
            if (p.isEmpty() || p[0].isEmpty()) null
            else URLDecoder.decode(p[0], "UTF-8") to URLDecoder.decode(p.getOrElse(1) { "" }, "UTF-8")
        }.toMap()
    }

    fun build(link: String, fileName: String? = null): ByteArray {
        val parsed = parseDriveLink(link)
        require(parsed.ok) { parsed.error }
        val qr = qr(parsed.url, 640)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            val w = page.mediaBox.width
            val h = page.mediaBox.height
            val img = LosslessFactory.createFromImage(doc, qr)
            PDPageContentStream(doc, page).use { cs ->
                cs.setNonStrokingColor(0.016f, 0.051f, 0.106f)
                cs.addRect(0f, 0f, w, h)
                cs.fill()
                var y = h - 64f
                fun line(t: String, font: PDType1Font, size: Float, r: Float, g: Float, b: Float) {
                    cs.beginText(); cs.setFont(font, size); cs.setNonStrokingColor(r, g, b)
                    cs.newLineAtOffset(48f, y); cs.showText(t.replace(Regex("[^\\x20-\\x7e]"), "?")); cs.endText()
                }
                line("VERUM OMNIS  ·  GOOGLE DRIVE", PDType1Font.HELVETICA, 9f, 0.831f, 0.659f, 0.263f); y -= 28f
                line(if (parsed.kind == "folder") "Scan to open the files" else "Scan to download the file", PDType1Font.HELVETICA_BOLD, 22f, 0.973f, 0.976f, 0.980f)
                y -= 24f
                if (!fileName.isNullOrBlank()) {
                    line("FILE  " + fileName.take(70), PDType1Font.HELVETICA, 11f, 0.835f, 0.847f, 0.867f)
                    y -= 18f
                }
                val side = 280f
                cs.drawImage(img, (w - side) / 2f, y - side, side, side)
                y -= side + 28f
                line(parsed.url.take(90), PDType1Font.COURIER, 8f, 0.290f, 0.494f, 0.780f); y -= 22f
                val steps = listOf(
                    "Point your phone's camera at the large code and tap the link it shows.",
                    if (parsed.kind == "folder") "Google Drive opens the folder. Tap a file, then tap its download button."
                    else "Google Drive opens the file. Tap the download button.",
                    "If the file is sealed, check it: open verumglobal.foundation/verify.html and choose the file you downloaded."
                )
                steps.forEach { line(it, PDType1Font.HELVETICA, 10f, 0.835f, 0.847f, 0.867f); y -= 16f }
                y -= 8f
                line("If Google Drive asks you to request access, ask the sender to set the file to Anyone with the link.", PDType1Font.HELVETICA, 9f, 0.58f, 0.71f, 0.78f)
                y -= 14f
                line("Verum Omnis has not opened the link and does not hold the file.", PDType1Font.HELVETICA, 9f, 0.58f, 0.71f, 0.78f)
            }
            doc.documentInformation.title = "Google Drive QR page"
            doc.documentInformation.author = "Verum Omnis"
            return ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
    }

    private fun qr(content: String, size: Int): Bitmap {
        val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 1)
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        for (x in 0 until size) for (y in 0 until size) {
            bmp.setPixel(x, y, if (matrix[x, y]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        }
        return bmp
    }

    fun recipientReply(sealId: String): String {
        val id = sealId.ifBlank { "the sealed document" }
        return "Please check sealed document $id yourself at https://verumglobal.foundation/verify.html. " +
            "This message does not include a verification result. Verification stays on the website."
    }
}
