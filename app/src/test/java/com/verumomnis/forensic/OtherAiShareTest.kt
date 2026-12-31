package com.verumomnis.forensic

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.content.FileProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.verumomnis.forensic.core.StandardV2Prompt
import com.verumomnis.forensic.seal.DocumentSealer
import com.verumomnis.forensic.seal.OtherAiShare
import com.verumomnis.forensic.seal.SealHasher
import com.verumomnis.forensic.seal.SealedExportGateway
import com.verumomnis.forensic.ui.OtherAiCard
import com.verumomnis.forensic.ui.theme.VerumOmnisTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

/** A sealed document and the instructions go to an AI app only when the user says so. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OtherAiShareTest {
    @get:Rule val compose = createComposeRule()
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before fun setup() {
        PDFBoxResourceLoader.init(app)
        runCatching {
            FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
                .let { (it.get(null) as? MutableMap<*, *>)?.clear() }
        }
    }

    private fun pdf(): ByteArray = ByteArrayOutputStream().also { out ->
        PDDocument().use { it.addPage(PDPage()); it.save(out) }
    }.toByteArray()

    private fun sealed(name: String = "Lease-sealed.pdf") = File(app.cacheDir, name).apply {
        writeBytes(DocumentSealer.seal(pdf(), DocumentSealer.SealOptions(
            timestampMs = 1_767_168_000_000L, originalName = "Lease.pdf", anchorToBlockchain = false)).sealedPdf)
    }

    @Suppress("DEPRECATION")
    private fun files(chooser: Intent): Pair<Intent, List<ByteArray>> {
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        return send to send.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)!!
            .map { uri -> File(SealedExportGateway.shareDirectory(app), uri.lastPathSegment!!).readBytes() }
    }

    @Test fun bothFilesAreSealedAndTheStandardIsWordForWord() {
        val document = sealed()
        val outcome = OtherAiShare.prepare(app, document, "Lease.pdf", "VO-ABC123")
        val (send, files) = files((outcome as OtherAiShare.Outcome.Ready).chooser)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, send.action)
        assertEquals(OtherAiShare.REQUEST, send.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(2, files.size)
        assertTrue(files.all { SealedExportGateway.verifySealedPdf(it).isSealed })
        assertTrue("the sealed document is handed over byte for byte", document.readBytes().contentEquals(files[1]))

        fun squeeze(text: String) = text.filterNot { it.isWhitespace() }
        val printed = squeeze(PDDocument.load(files[0]).use { PDFTextStripper().getText(it) })
        listOf("12 Role and prime rule", "PRIME RULE", "20 Wording to use", "VO-ABC123", "MATTER: Lease.pdf").forEach {
            assertTrue(it, printed.contains(squeeze(it)))
        }
        val text = OtherAiShare.instructions("Lease.pdf", "VO-ABC123", SealHasher.sha512Hex(files[1]))
        assertTrue(text.contains(StandardV2Prompt.PART_TWO.trimEnd()))
        assertTrue(text.contains(SealHasher.sha512Hex(files[1])))
    }

    @Test fun aLockedOrUnsealedFileIsNotHandedOver() {
        val locked = OtherAiShare.prepare(app, sealed("Lease-sealed-protected.pdf"), "Lease.pdf", null)
        assertTrue((locked as OtherAiShare.Outcome.NotPossible).reason.contains("password"))
        val plain = File(app.cacheDir, "plain.pdf").apply { writeBytes(pdf()) }
        assertTrue(OtherAiShare.prepare(app, plain, "plain.pdf", null) is OtherAiShare.Outcome.NotPossible)
    }

    @Test fun nothingIsSharedUntilTheUserAgrees() {
        val document = sealed()
        compose.setContent { VerumOmnisTheme { OtherAiCard(document, "Lease.pdf", "VO-ABC123") } }
        compose.onNodeWithText("Get the report from another AI").performClick()
        compose.onNodeWithText("Your document leaves this phone", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onAllNodesWithText("Share both files").assertCountEquals(0)
        assertEquals(null, shadowOf(app).nextStartedActivity)

        compose.onNodeWithText("Get the report from another AI").performClick()
        compose.onNodeWithText("Share both files").performClick()
        var started: Intent? = null
        compose.waitUntil(20_000) { shadowOf(app).nextStartedActivity?.also { started = it } != null }
        assertEquals(2, files(started!!).second.size)
        val clip = (app.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip
        assertEquals(OtherAiShare.REQUEST, clip?.getItemAt(0)?.text.toString())
    }
}
