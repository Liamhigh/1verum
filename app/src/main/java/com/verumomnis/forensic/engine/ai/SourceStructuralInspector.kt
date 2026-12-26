package com.verumomnis.forensic.engine.ai

import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.seal.SealV2IntegrityChecker
import java.time.Instant

/**
 * Deterministic forgery-claim gate (Hybrid Protocol step 3b).
 *
 * Suspicion from the AI never establishes tampering. Only the file's own
 * structure — here, a failed VO-SEAL2 self-integrity recomputation over the
 * exact delivered bytes — establishes post-seal alteration. Every other claim
 * stays an INTEGRITY_SIGNAL directing examination of the original file.
 */
class SourceStructuralInspector(
    private val inspectionTime: Instant = Instant.now()
) : StructuralInspector {
    override fun inspect(
        document: SealedDocumentInspection,
        claim: AllegedTampering
    ): StructuralProof? {
        val bytes = document.originalBytes
        if (bytes.isEmpty()) return null
        val isPdf = bytes.size >= 5 && bytes.copyOf(5).toString(Charsets.US_ASCII).startsWith("%PDF-")
        if (!isPdf) return null
        val check = runCatching { SealV2IntegrityChecker.check(bytes, extractEmbeddedHash(bytes) ?: return null) }
            .getOrNull() ?: return null
        if (!check.feasible || check.match) return null
        val reasons = listOf(
            "The file declares a VO-SEAL2 self-integrity SHA-512 in its metadata structure.",
            "Recomputing SHA-512 after restoring the fixed placeholder does not match the embedded hash.",
            "The document bytes therefore differ from the bytes covered by its embedded structural hash."
        )
        val proofHash = Sha512.hash(
            (listOf("VO-SEAL2_SELF_INTEGRITY_RECOMPUTATION", document.originalSha512, check.recomputed.orEmpty()) + reasons)
                .joinToString("|")
        )
        return StructuralProof(
            inspector = "Verum Source Structural Inspector (VO-SEAL2)",
            inspectedAt = inspectionTime.toString(),
            method = "VO-SEAL2_SELF_INTEGRITY_RECOMPUTATION",
            reasons = reasons,
            proofSha512 = proofHash
        )
    }

    private fun extractEmbeddedHash(bytes: ByteArray): String? {
        val prefixHex = "VO-SEAL2|".map { it.code.toString(16).uppercase().padStart(4, '0') }.joinToString("")
        val ascii = String(bytes, Charsets.ISO_8859_1)
        val idx = ascii.indexOf(prefixHex)
        if (idx < 0) return null
        val start = idx + prefixHex.length
        if (start + 128 * 4 > ascii.length) return null
        val sb = StringBuilder(128)
        for (i in 0 until 128) {
            val code = ascii.substring(start + i * 4, start + i * 4 + 4).toIntOrNull(16) ?: return null
            sb.append(code.toChar())
        }
        return sb.toString().takeIf { it.matches(Regex("[0-9a-f]{128}")) }
    }
}
