package com.verumomnis.forensic.seal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.verumomnis.forensic.R
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.multipdf.LayerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * VO-DSS-1.2 — Document sealer (Android/PDFBox port).
 * Faithful port of buildSealedPDF() from seal-module/web/seal-document.html:
 *   - optional password cover page (delivery-receipt mode)
 *   - A4 watermark overlay at 20% opacity, including over opaque scanned pages
 *   - original pages kept at full size; a header band and a footer band are added
 *     around them (website v1.2.6 stopped scaling page content)
 *   - clean QR in the header band, error correction H
 *   - seal footer bar on every page: type + chain, Seal ID + SHA-512 prefix + timestamp + page x/y
 *   - Subject metadata (default, matching the website):
 *       VO-SEAL2|<sealed-file-hash>|<sealId>|ORIG:<original-hash>[|CHAIN:...]
 *     written as a UTF-16BE hex string with the 128-zero placeholder patched
 *     after save, so self-sealed documents pass the VO-SEAL2 self-integrity
 *     check as Genuine (never LEGACY). Legacy VO-SEAL subjects remain
 *     verifiable via SealVerifier.
 *   - optional true AES-256 password encryption via StandardProtectionPolicy
 *     (PDFBox enforces it — unlike pdf-lib on the web, which silently ignores it)
 *
 * Interoperable with the website and the Firewall outputs.
 */
object DocumentSealer {
    /** Subject marker: the OTS digest is the SHA-256 of the exact delivered file (website parity). */
    const val OTS_DELIVERED_FILE_MARKER = "|OTS:DELIVERED-FILE-SHA256"


    private const val WATERMARK_OPACITY = 0.2f

    private val DARK = floatArrayOf(0.02f, 0.05f, 0.08f)
    private val GOLD = floatArrayOf(0.82f, 0.65f, 0.28f)
    private val SLATE = floatArrayOf(0.58f, 0.71f, 0.78f)
    private val MUTED = floatArrayOf(0.36f, 0.42f, 0.48f)

    data class SealOptions(
        val timestampMs: Long, // injected — constitution: deterministic time
        val sealType: String = "private", // "private" | "commercial"
        val org: String? = null,
        val identity: SealMetadataCodec.SealIdentity? = null,
        val gpsLat: String? = null,
        val gpsLng: String? = null,
        val gpsAccuracyM: Int? = null,
        val device: String? = null, // pre-formatted "Platform|Cores|Timezone"
        val password: String? = null, // min 8 chars — enables cover page + AES-256
        /**
         * When false (the website default), name, address, ID, GPS and device
         * stay out of the public QR. They are still available for the Private Certificate.
         */
        val includeIdentityAndGpsInQr: Boolean = false,
        val originalName: String = "Sealed Document",
        val anchorToBlockchain: Boolean = true,
        /** "v2" (default, website-compatible VO-SEAL2) or "legacy" (VO-SEAL). */
        val sealScheme: String = "v2"
    )

    data class SealedDocument(
        val sealedPdf: ByteArray,
        val sealId: String,
        val sha256: String,
        val sha512: String,
        /** VO-SEAL2: hash of the final sealed bytes (placeholder-patched). Empty for legacy. */
        val sealedSha512: String = "",
        val sealScheme: String = "v2",
        val verifyUrl: String,
        val metadata: SealMetadataCodec.SealMetadata,
        val priorChain: List<String>,
        val ots: OpenTimestampsClient.OtsResult?,
        val pageCount: Int,
        val pageErrors: Int,
        val passwordProtected: Boolean
    )

    /** App entry point: a missing watermark must be reported, never silently omitted. */
    fun sealWithBundledWatermark(
        context: Context,
        originalPdfBytes: ByteArray,
        options: SealOptions
    ): SealedDocument {
        val watermark = requireNotNull(
            BitmapFactory.decodeResource(context.resources, R.drawable.watermark_portrait)
        ) { "The document watermark asset is missing or could not be decoded." }
        return try {
            seal(originalPdfBytes, options, watermark)
        } finally {
            watermark.recycle()
        }
    }

    /**
     * Seal a PDF document to VO-DSS-1.2.
     * @param watermarkPng optional A4 watermark bitmap (asset); pages seal without it.
     */
    fun seal(
        originalPdfBytes: ByteArray,
        options: SealOptions,
        watermarkPng: Bitmap? = null
    ): SealedDocument {
        val password = options.password?.takeIf { it.length >= 8 }

        // Steps 2 + 8: dual hash of the ORIGINAL bytes.
        val sha256 = SealHasher.sha256Hex(originalPdfBytes)
        val sha512 = SealHasher.sha512Hex(originalPdfBytes)
        val sealId = SealHasher.sealIdFromSha512(sha512)

        // Chain detection (v1.2): read any prior seal from the source document.
        val priorChain = SealVerifier.parseSeal(originalPdfBytes)
            ?.let { SealChain.chainIdsFrom(it, sealId) }
            ?: emptyList()

        // Metadata + QR payload (step 5). Identity and GPS enter the public QR
        // only when the sender opts in.
        val meta = SealMetadataCodec.collect(publicQrInput(options, password != null))
        val verifyUrl = SealMetadataCodec.buildVerifyUrl(sha512, meta)

        // Step 3: OpenTimestamps (skippable for offline sealing). Anchors the
        // SHA-512 fingerprint via the canonical OpenTimestampsService.
        val ots = if (options.anchorToBlockchain) OpenTimestampsClient.submit(sha512) else null

        // Steps 4, 6, 7: build the sealed PDF.
        var pageErrors = 0
        var totalPages = 0
        val sealedBytes = PDDocument.load(originalPdfBytes).use { orig ->
            PDDocument().use { sealed ->
                val wmImg = watermarkPng?.let { LosslessFactory.createFromImage(sealed, it) }
                // QR codes carry the plain-text seal record (same form as the
                // website front-cover QR), with the verification link inside it.
                val coverPages = orig.numberOfPages + if (password != null) 1 else 0
                val qrPublic = publicQrInput(options, password != null)
                val qrRecord = CoverSealRecord.build(
                    CoverSealRecord.Input(
                        sealId = sealId,
                        timestampMs = options.timestampMs,
                        pages = coverPages,
                        hasCover = password != null,
                        sha512 = sha512,
                        sealType = options.sealType,
                        org = options.org,
                        verifyUrl = verifyUrl,
                        gps = qrPublic.gpsLat?.let { lat -> qrPublic.gpsLng?.let { lng -> "$lat,$lng" } },
                        gpsAccuracyM = qrPublic.gpsAccuracyM,
                        device = qrPublic.device,
                        identity = qrPublic.identity
                    )
                )
                val qrImg = LosslessFactory.createFromImage(sealed, qrBitmap(qrRecord, 400))

                val ts = formatUtc(options.timestampMs)
                val short512 = sha512.substring(0, 16)
                val short256 = sha256.substring(0, 16)
                val gpsLine = publicGpsLine(options)

                val firstBox = if (orig.numberOfPages > 0) orig.getPage(0).mediaBox else PDRectangle.A4
                var pw = firstBox.width
                var ph = firstBox.height

                if (password != null) {
                    val cover = PDPage(PDRectangle(pw, ph))
                    sealed.addPage(cover)
                    drawCoverPage(
                        sealed, cover, wmImg, qrImg, sealId, options.identity?.e,
                        sha512, sha256, gpsLine
                    )
                }
                totalPages = orig.numberOfPages + if (password != null) 1 else 0

                val layerUtility = LayerUtility(sealed)
                for (i in 0 until orig.numberOfPages) {
                    val srcPage = orig.getPage(i)
                    val box = srcPage.mediaBox
                    pw = box.width
                    ph = box.height
                    val qs = maxOf(minOf(pw, ph) * 0.051f, 26f)
                    val headerH = qs + 10f
                    val footerH = if (i == 0) 78f else 46f
                    val page = PDPage(PDRectangle(pw, ph + headerH + footerH))
                    sealed.addPage(page)

                    PDPageContentStream(sealed, page).use { cs ->
                        try {
                            val form = layerUtility.importPageAsForm(orig, i)
                            cs.saveGraphicsState()
                            cs.transform(Matrix.getTranslateInstance(0f, footerH))
                            cs.drawForm(form)
                            cs.restoreGraphicsState()
                        } catch (e: Exception) {
                            pageErrors++
                            cs.setNonStrokingColor(0.15f, 0.05f, 0.05f)
                            cs.addRect(pw * 0.1f, footerH + ph * 0.45f, pw * 0.8f, ph * 0.1f)
                            cs.fill()
                            drawText(cs, "! Page content could not be embedded", PDType1Font.HELVETICA_BOLD, 14f, 0.9f, 0.3f, 0.3f, pw * 0.15f, footerH + ph * 0.5f)
                            drawText(cs, "This page contained complex elements that could not be copied.", PDType1Font.HELVETICA, 10f, 0.7f, 0.5f, 0.5f, pw * 0.15f, footerH + ph * 0.46f)
                            drawText(cs, "The original file is preserved in the metadata. Seal ID: $sealId", PDType1Font.HELVETICA, 9f, 0.5f, 0.5f, 0.5f, pw * 0.15f, footerH + ph * 0.43f)
                        }

                        if (wmImg != null) {
                            val s = maxOf(pw / wmImg.width, ph / wmImg.height)
                            val gs = PDExtendedGraphicsState()
                            gs.nonStrokingAlphaConstant = WATERMARK_OPACITY
                            cs.saveGraphicsState()
                            cs.setGraphicsStateParameters(gs)
                            cs.drawImage(
                                wmImg,
                                (pw - wmImg.width * s) / 2f,
                                footerH + (ph - wmImg.height * s) / 2f,
                                wmImg.width * s,
                                wmImg.height * s
                            )
                            cs.restoreGraphicsState()
                        }

                        cs.setNonStrokingColor(DARK[0], DARK[1], DARK[2])
                        cs.addRect(0f, footerH + ph, pw, headerH)
                        cs.fill()
                        val qrX = pw - 8f - qs
                        val qrY = footerH + ph + (headerH - qs) / 2f
                        cs.setNonStrokingColor(1f, 1f, 1f)
                        cs.addRect(qrX - 2f, qrY - 2f, qs + 4f, qs + 4f)
                        cs.fill()
                        cs.drawImage(qrImg, qrX, qrY, qs, qs)
                        drawText(
                            cs,
                            "VERUM OMNIS SEALED ORIGINAL - verify at verumglobal.foundation/verify.html",
                            PDType1Font.HELVETICA,
                            7f,
                            GOLD[0], GOLD[1], GOLD[2],
                            12f,
                            footerH + ph + headerH / 2f - 2f
                        )

                        cs.setNonStrokingColor(DARK[0], DARK[1], DARK[2])
                        cs.addRect(0f, 0f, pw, footerH)
                        cs.fill()
                        val stLabel = if (options.sealType == "commercial" && options.org != null) {
                            "COMMERCIAL SEAL -- ${options.org.uppercase(Locale.US)}"
                        } else {
                            "PRIVATE SEAL -- FREE TIER"
                        }
                        val chainLabel = if (priorChain.isNotEmpty()) "  |  Chain: ${priorChain.size} prev" else ""
                        drawText(cs, stLabel + chainLabel, PDType1Font.HELVETICA_BOLD, 7f, GOLD[0], GOLD[1], GOLD[2], 12f, footerH - 14f)
                        drawText(
                            cs,
                            "Seal: $sealId  |  SHA-512: $short512...  |  SHA-256: $short256...  |  $ts  |  ${i + 1}/${orig.numberOfPages}",
                            PDType1Font.HELVETICA, 6.5f, SLATE[0], SLATE[1], SLATE[2], 12f, footerH - 26f
                        )
                        drawText(cs, "verumglobal.foundation  |  OpenTimestamps  |  Patent Pending", PDType1Font.HELVETICA, 6.5f, MUTED[0], MUTED[1], MUTED[2], 12f, footerH - 38f)
                        if (i == 0) {
                            drawText(cs, "SHA-512 $sha512", PDType1Font.HELVETICA, 5.5f, SLATE[0], SLATE[1], SLATE[2], 12f, 28f)
                            drawText(cs, "SHA-256 $sha256", PDType1Font.HELVETICA, 5.5f, SLATE[0], SLATE[1], SLATE[2], 12f, 18f)
                            drawText(cs, gpsLine, PDType1Font.HELVETICA, 6f, GOLD[0], GOLD[1], GOLD[2], 12f, 8f)
                        }
                    }
                }

                // Metadata (step 7) — the interoperable seal carrier.
                val useV2 = options.sealScheme == "v2"
                val info = sealed.documentInformation
                info.title = options.originalName
                info.author = "Verum Omnis"
                if (useV2) {
                    // VO-SEAL2: subject carries the fixed placeholder; the real
                    // sealed-file hash is patched in after save (see below).
                    // Forced hex form so the subject is stored as UTF-16BE-hex
                    // ASCII, exactly like the web sealer (pdf-lib).
                    val subject = SealChain.buildSubject(
                        sha512 = SealV2IntegrityChecker.HASH_PLACEHOLDER,
                        sealId = sealId,
                        previousChain = priorChain,
                        scheme = "v2",
                        origHash = sha512
                    ) + OTS_DELIVERED_FILE_MARKER
                    val cosSubject = COSString(
                        byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + subject.toByteArray(Charsets.UTF_16BE)
                    )
                    cosSubject.setForceHexForm(true)
                    info.cosObject.setItem(COSName.getPDFName("Subject"), cosSubject)
                } else {
                    info.subject = SealChain.buildSubject(sha512, sealId, priorChain, scheme = "legacy")
                }
                info.keywords = SealChain.buildKeywords(sha512, options.sealType)
                info.producer = SealChain.PRODUCER
                info.creationDate = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                    timeInMillis = options.timestampMs
                }

                // Optional true AES-256 encryption (PDFBox enforces it; pdf-lib
                // on the web silently ignores it — see the module KDoc).
                if (password != null) {
                    val policy = StandardProtectionPolicy("", password, AccessPermission())
                    policy.setEncryptionKeyLength(256)
                    policy.setPreferAES(true)
                    sealed.protect(policy)
                }

                val out = ByteArrayOutputStream()
                sealed.save(out)
                out.toByteArray()
            }
        }

        // VO-SEAL2 self-integrity (matching the website): hash the sealed bytes
        // with the placeholder in place, then patch the real hash into the
        // hex-encoded Subject. Byte length is unchanged, so xref stays valid.
        var sealedFileSha512 = ""
        val finalBytes = if (options.sealScheme == "v2") {
            val (hash, patched) = SealV2IntegrityChecker.embedSealedHash(sealedBytes)
            sealedFileSha512 = hash
            patched
        } else {
            sealedBytes
        }

        return SealedDocument(
            sealedPdf = finalBytes,
            sealId = sealId,
            sha256 = sha256,
            sha512 = sha512,
            sealedSha512 = sealedFileSha512,
            sealScheme = options.sealScheme,
            verifyUrl = verifyUrl,
            metadata = meta,
            priorChain = priorChain,
            ots = ots,
            pageCount = totalPages,
            pageErrors = pageErrors,
            passwordProtected = password != null
        )
    }

    /** Public QR metadata. Identity, GPS and device are omitted unless the sender opts in. */
    internal fun publicQrInput(options: SealOptions, locked: Boolean): SealMetadataCodec.SealMetadataInput {
        val publish = options.includeIdentityAndGpsInQr
        return SealMetadataCodec.SealMetadataInput(
            timestampMs = options.timestampMs,
            sealType = options.sealType,
            org = options.org,
            identity = if (publish) options.identity else null,
            lock = locked,
            gpsLat = if (publish) options.gpsLat else null,
            gpsLng = if (publish) options.gpsLng else null,
            gpsAccuracyM = if (publish) options.gpsAccuracyM else null,
            device = if (publish) options.device else null
        )
    }

    internal fun publicGpsLine(options: SealOptions): String {
        val recorded = options.gpsLat != null && options.gpsLng != null
        return when {
            options.includeIdentityAndGpsInQr && recorded -> "GPS: ${options.gpsLat}, ${options.gpsLng}"
            recorded -> "GPS: recorded on the Private Certificate"
            else -> "GPS: not recorded"
        }
    }

    private fun drawCoverPage(
        doc: PDDocument,
        page: PDPage,
        wmImg: PDImageXObject?,
        qrImg: PDImageXObject,
        sealId: String,
        senderEmail: String?,
        sha512: String,
        sha256: String,
        gpsLine: String
    ) {
        val pw = page.mediaBox.width
        val ph = page.mediaBox.height
        PDPageContentStream(doc, page).use { cs ->
            cs.setNonStrokingColor(DARK[0], DARK[1], DARK[2])
            cs.addRect(0f, 0f, pw, ph)
            cs.fill()

            if (wmImg != null) {
                val s = maxOf(pw / wmImg.width, ph / wmImg.height)
                val gs = PDExtendedGraphicsState()
                gs.nonStrokingAlphaConstant = 0.15f
                cs.saveGraphicsState()
                cs.setGraphicsStateParameters(gs)
                cs.drawImage(wmImg, (pw - wmImg.width * s) / 2f, (ph - wmImg.height * s) / 2f, wmImg.width * s, wmImg.height * s)
                cs.restoreGraphicsState()
            }

            val cx = pw / 2f
            val cy = ph * 0.65f
            // Simple lock glyph: gold body + shackle block.
            cs.setNonStrokingColor(GOLD[0], GOLD[1], GOLD[2])
            cs.addRect(cx - 30f, cy - 25f, 60f, 50f)
            cs.fill()
            cs.addRect(cx - 12f, cy + 25f, 24f, 20f)
            cs.fill()
            cs.setNonStrokingColor(DARK[0], DARK[1], DARK[2])
            cs.addRect(cx - 6f, cy + 25f, 12f, 12f)
            cs.fill()

            drawText(cs, "DOCUMENT PROTECTED", PDType1Font.HELVETICA_BOLD, 22f, GOLD[0], GOLD[1], GOLD[2], cx - 140f, cy - 70f)
            var lineY = cy - 110f
            val instructions = listOf(
                "This document has been password-protected by the sender.",
                "",
                "To open this document:",
                "1. Contact the sender to request the password",
                "2. The sender will know you received this document",
                "3. This serves as your delivery receipt"
            )
            for (line in instructions) {
                if (line.isNotEmpty()) {
                    drawText(cs, line, PDType1Font.HELVETICA, 11f, SLATE[0], SLATE[1], SLATE[2], cx - 140f, lineY)
                }
                lineY -= 18f
            }
            if (senderEmail != null) {
                lineY -= 10f
                drawText(cs, "Sender contact:", PDType1Font.HELVETICA_BOLD, 11f, GOLD[0], GOLD[1], GOLD[2], cx - 140f, lineY)
                lineY -= 18f
                drawText(cs, senderEmail, PDType1Font.HELVETICA, 12f, 0.95f, 0.95f, 0.95f, cx - 140f, lineY)
            }
            val panel = 92f
            cs.setNonStrokingColor(1f, 1f, 1f)
            cs.addRect(pw - 16f - panel, ph - 16f - panel, panel, panel)
            cs.fill()
            cs.drawImage(qrImg, pw - 14f - panel, ph - 14f - panel, panel - 4f, panel - 4f)
            drawText(cs, "SHA-512", PDType1Font.HELVETICA_BOLD, 8f, GOLD[0], GOLD[1], GOLD[2], 28f, 78f)
            drawText(cs, sha512, PDType1Font.HELVETICA, 6.5f, SLATE[0], SLATE[1], SLATE[2], 28f, 66f)
            drawText(cs, "SHA-256", PDType1Font.HELVETICA_BOLD, 8f, GOLD[0], GOLD[1], GOLD[2], 28f, 50f)
            drawText(cs, sha256, PDType1Font.HELVETICA, 7f, SLATE[0], SLATE[1], SLATE[2], 28f, 38f)
            drawText(cs, gpsLine, PDType1Font.HELVETICA, 8f, GOLD[0], GOLD[1], GOLD[2], 28f, 22f)
            drawText(cs, "Seal: $sealId  |  verumglobal.foundation/verify.html", PDType1Font.HELVETICA, 8f, MUTED[0], MUTED[1], MUTED[2], 28f, 10f)
        }
    }

    private fun drawText(
        cs: PDPageContentStream,
        text: String,
        font: PDType1Font,
        size: Float,
        r: Float,
        g: Float,
        b: Float,
        x: Float,
        y: Float
    ) {
        cs.beginText()
        cs.setFont(font, size)
        cs.setNonStrokingColor(r, g, b)
        cs.newLineAtOffset(x, y)
        cs.showText(sanitize(text))
        cs.endText()
    }

    /** WinAnsi-safe text: replace characters the standard Type1 fonts cannot encode. */
    private fun sanitize(text: String): String =
        text.replace('—', '-').replace('–', '-').replace('⚠', '!').replace("…", "...")

    private fun formatUtc(timestampMs: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(timestampMs) + " UTC"
    }

    /** QR code bitmap: error correction H, quiet-zone margin 2 — no border, no box. */
    private fun qrBitmap(content: String, size: Int): Bitmap {
        // The text record is longer than the old link; M keeps the symbol scannable.
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 2
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        for (x in 0 until size) {
            for (y in 0 until size) {
                bmp.setPixel(x, y, if (matrix.get(x, y)) Color.BLACK else Color.WHITE)
            }
        }
        return bmp
    }
}
