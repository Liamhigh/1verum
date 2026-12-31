package com.verumomnis.forensic.seal

import android.content.ClipData
import android.content.Context
import android.content.Intent
import com.verumomnis.forensic.core.StandardV2Prompt
import java.io.File

/**
 * Hands a sealed document and the Standard's report instructions to an AI app the user chooses.
 *
 * The user decides this each time and picks the app: nothing is sent by Verum Omnis itself. Both
 * files are sealed PDFs, because nothing leaves the app unsealed.
 */
object OtherAiShare {
    /** What the other AI is asked. Put on the clipboard too, as some apps drop shared text. */
    const val REQUEST = "Two sealed PDFs are attached. Read the instructions PDF first and follow it exactly. " +
        "Then read every page of the sealed document and write the full Forensic Legal Analysis. Give the page " +
        "number for every quotation. If you cannot read some pages, say which."

    /** Shown before anything is shared. */
    const val NOTICE = "This gives the AI app you choose two files: your sealed document and the Verum Omnis " +
        "instructions for writing the report.\n\nYour document leaves this phone and goes to the company that runs " +
        "that AI. That includes the front page, with any details you typed when you sealed it.\n\nThe request is " +
        "also copied. If the AI's message box is empty, paste it there. When the report is ready, save it as a PDF and seal it here."

    sealed class Outcome {
        data class Ready(val chooser: Intent) : Outcome()
        data class NotPossible(val reason: String) : Outcome()
    }

    /** The Standard, sections 12 to 20 word for word, then the matter block for this document. */
    fun instructions(documentName: String, sealId: String?, sealedSha512: String): String = buildString {
        appendLine("INSTRUCTIONS FOR THE AI THAT WRITES THE REPORT")
        appendLine("The sealed document is supplied as a separate PDF. These instructions are not evidence.")
        appendLine()
        append(StandardV2Prompt.reportContext())
        appendLine()
        appendLine("=== MATTER BLOCK FOR THIS DOCUMENT (section 19) ===")
        appendLine("MATTER: $documentName")
        appendLine("SEAL_IDS: ${sealId?.takeIf { it.isNotBlank() } ?: "as printed on the sealed document"} : SHA-512 of the supplied sealed PDF $sealedSha512")
        appendLine("RECORD_PAIRS: none supplied")
        appendLine("RECORD_SOURCE: sealed with the Verum Omnis app; the seal time is printed on the document")
        appendLine("PARTY_NAMES: use the names the record itself uses, with the role stated on the page")
        appendLine("JURISDICTIONS: as the record shows")
        appendLine("REGISTRAR_QUERIES: none supplied")
        appendLine("REQUESTED_NOT_PRODUCED: only what the record itself shows, with the page")
        appendLine("VERIFICATION_SUPPLIED: no")
        appendLine("EXAMINER_REFERRALS: handwriting, authorship, intent -> \"referred\"")
        appendLine("OUTPUT: full report")
    }

    /** Checks the seal and stages both files. Slow: call it off the main thread. */
    fun prepare(context: Context, sealedPdf: File, documentName: String, sealId: String?): Outcome {
        if (sealedPdf.name.contains("sealed-protected", ignoreCase = true)) {
            return Outcome.NotPossible("This sealed file is locked with a password, so another AI could not open it.")
        }
        val document = SealedExportGateway.prepareForExport(context, sealedPdf)
        if (document !is SealedExportGateway.ExportDecision.Allowed) {
            return Outcome.NotPossible(
                (document as? SealedExportGateway.ExportDecision.Blocked)?.reason ?: "The sealed document could not be shared."
            )
        }
        val text = instructions(documentName, sealId, SealHasher.sha512Hex(document.stagedFile.readBytes()))
        val source = File(context.cacheDir, "Verum-Omnis-AI-instructions.txt")
        val rules = try {
            source.writeText(text)
            SealedExportGateway.prepareForExport(context, source, wrapIfUnsealed = true)
        } finally {
            source.delete()
        }
        if (rules !is SealedExportGateway.ExportDecision.Allowed) {
            return Outcome.NotPossible("The instructions could not be prepared.")
        }
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "application/pdf"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(rules.uri, document.uri))
            putExtra(Intent.EXTRA_TEXT, REQUEST)
            clipData = ClipData.newUri(context.contentResolver, "Verum Omnis sealed files", rules.uri).apply {
                addItem(ClipData.Item(document.uri))
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Outcome.Ready(
            Intent.createChooser(send, "Choose an AI app")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
