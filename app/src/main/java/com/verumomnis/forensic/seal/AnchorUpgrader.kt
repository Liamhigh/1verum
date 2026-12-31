package com.verumomnis.forensic.seal

import com.verumomnis.forensic.blockchain.OpenTimestampsService
import com.verumomnis.forensic.model.OtsStatus
import com.verumomnis.forensic.vault.EvidenceVault
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Completes the OpenTimestamps anchor for seals that are still pending.
 *
 * A calendar returns a pending proof at seal time; the Bitcoin attestation
 * follows an hour or two later. The old upgrade posted the whole receipt to
 * alice/bob "/upgrade", which does not return the upgraded timestamp. This now
 * upgrades the way the website does (ots-proof.js upgradeReceipt): it asks each
 * pending attestation's own calendar for its commitment with
 * GET <calendar>/timestamp/<commitment> and grafts the answer onto the receipt.
 * A receipt counts as confirmed only when it carries a Bitcoin attestation AND
 * mempool.space and blockstream.info agree that that block carries the
 * receipt's merkle root.
 *
 * Stored proofs are replaced only by an upgraded receipt for the same digest.
 * Sealed PDFs are never rewritten. Nothing here judges a document.
 */
class AnchorUpgrader(
    private val vault: EvidenceVault,
    private val service: OpenTimestampsService = OpenTimestampsService
) {

    data class Outcome(
        val shortcode: String,
        val status: OtsStatus,
        val message: String,
        /** True when this run moved the seal from pending to confirmed. */
        val newlyConfirmed: Boolean
    )

    companion object {
        private val http: OkHttpClient by lazy {
            OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
        }

        val fetcher = OtsReceipt.CalendarFetcher { url ->
            runCatching {
                http.newCall(
                    Request.Builder().url(url).header("Accept", "application/vnd.opentimestamps.v1")
                        .header("User-Agent", "verum-omnis-seal/1.0").build()
                ).execute().use { it.code to it.body?.bytes() }
            }.getOrDefault(-1 to null)
        }

        val getter = OtsReceipt.HttpGetter { url ->
            runCatching {
                http.newCall(Request.Builder().url(url).build()).execute().use { if (it.isSuccessful) it.body?.string() else null }
            }.getOrNull()
        }

        data class ProofCheck(
            val summary: OtsReceipt.Summary,
            val upgraded: ByteArray,
            val chain: OtsReceipt.ChainResult?,
            val confirmed: Boolean
        )

        /** Upgrade [proof] if pending, then check the attested block on the chain. */
        fun upgradeAndCheck(proof: ByteArray): ProofCheck {
            var bytes = proof
            var s = OtsReceipt.summary(bytes)
            if (s.valid && !s.hasBitcoin) {
                val up = OtsReceipt.upgrade(bytes, fetcher)
                if (up.status == OtsReceipt.UpgradeStatus.CONFIRMED || up.status == OtsReceipt.UpgradeStatus.PENDING) {
                    val us = OtsReceipt.summary(up.bytes)
                    if (us.valid && us.digestHex == s.digestHex) { bytes = up.bytes; s = us }
                }
            }
            val chain = if (s.valid && s.hasBitcoin) OtsReceipt.checkChain(bytes, getter) else null
            return ProofCheck(s, bytes, chain, chain?.status == OtsReceipt.ChainStatus.CONFIRMED)
        }
    }

    fun upgrade(shortcode: String): Outcome? {
        val stored = vault.loadOtsProof(shortcode) ?: return null
        val storedBytes = runCatching { java.util.Base64.getDecoder().decode(stored) }.getOrNull()
            ?: return Outcome(shortcode, OtsStatus.FAILED, "Stored proof is not readable.", false)
        val before = OtsReceipt.summary(storedBytes)
        if (!before.valid) return Outcome(shortcode, OtsStatus.FAILED, "Stored proof is not a readable OpenTimestamps receipt.", false)
        if (before.hasBitcoin) {
            val chain = OtsReceipt.checkChain(storedBytes, getter)
            return if (chain.status == OtsReceipt.ChainStatus.CONFIRMED) {
                Outcome(shortcode, OtsStatus.CONFIRMED, chain.message, false)
            } else {
                Outcome(shortcode, OtsStatus.PENDING, "Bitcoin attestation present; block check: " + chain.message, false)
            }
        }
        val check = upgradeAndCheck(storedBytes)
        if (!check.upgraded.contentEquals(storedBytes)) {
            runCatching { vault.storeOtsProof(shortcode, java.util.Base64.getEncoder().encodeToString(check.upgraded)) }
        }
        return Outcome(
            shortcode,
            if (check.confirmed) OtsStatus.CONFIRMED else OtsStatus.PENDING,
            when {
                check.confirmed -> check.chain?.message ?: "Confirmed on Bitcoin."
                check.summary.hasBitcoin -> "Bitcoin attestation present; block check: " + (check.chain?.message ?: "not checked")
                else -> "Anchored by its .ots receipt; the Bitcoin block is not in it yet."
            },
            check.confirmed
        )
    }

    fun upgradeAllPending(): List<Outcome> =
        vault.listOtsShortcodes().mapNotNull { upgrade(it) }

    data class DocumentOutcome(val linkId: String, val confirmed: Boolean, val newlyConfirmed: Boolean, val message: String)

    /**
     * Upgrade the website-seal receipts saved with sealed documents, and write an
     * updated Blockchain Anchor Certificate once the Bitcoin block is confirmed.
     * Earlier certificates and receipts are kept; new files get new names.
     */
    fun upgradeDocumentProofs(): List<DocumentOutcome> {
        val out = mutableListOf<DocumentOutcome>()
        for (link in vault.listDocumentLinks()) {
            val proofPath = link.timestampProofPath ?: continue
            val proofFile = runCatching { vault.resolveDocumentPath(proofPath) }.getOrNull() ?: continue
            if (!proofFile.isFile) continue
            val already = link.anchorCertificatePath != null &&
                runCatching { vault.resolveDocumentPath(link.anchorCertificatePath).name.contains("-confirmed") }.getOrDefault(false)
            if (already) continue
            val proof = runCatching { proofFile.readBytes() }.getOrNull() ?: continue
            val check = upgradeAndCheck(proof)
            if (!check.summary.valid) continue
            var updated = link
            if (!check.upgraded.contentEquals(proof)) {
                val dir = proofFile.parentFile ?: continue
                val name = proofFile.nameWithoutExtension + "-upgraded.ots"
                val f = uniqueFile(dir, name)
                f.writeBytes(check.upgraded)
                updated = updated.copy(timestampProofPath = vault.documentPath(f))
            }
            if (check.confirmed) {
                val chain = check.chain!!
                val sealed = link.sealedPdfPath?.let { runCatching { vault.resolveDocumentPath(it) }.getOrNull() }
                val cert = ConfirmedAnchorCertificate.build(
                    sourceName = link.sourceName,
                    sealId = link.sealId ?: "",
                    sealedAt = link.sealedAt,
                    receiptDigestHex = check.summary.digestHex,
                    deliveredSha256 = sealed?.takeIf { it.isFile && !link.passwordProtected }?.let {
                        runCatching { SealHasher.sha256Hex(it.readBytes()) }.getOrNull()
                    },
                    height = chain.height ?: 0L,
                    blockTime = chain.blockTime
                )
                val dir = proofFile.parentFile ?: continue
                val f = uniqueFile(dir, SealedOutputNamesHelper.confirmedAnchor(link.sourceName, link.sealId ?: "seal"))
                f.writeBytes(cert)
                updated = updated.copy(
                    anchorCertificatePath = vault.documentPath(f),
                    timestampSubmission = OtsStatus.CONFIRMED
                )
            }
            if (updated != link) runCatching { vault.saveDocumentLink(updated) }
            out += DocumentOutcome(link.id, check.confirmed, check.confirmed, check.chain?.message ?: "Anchored by its .ots receipt; the Bitcoin block is not in it yet.")
        }
        // Later-anchor receipts for sealed originals that have no vault link.
        val linkedNames = vault.listDocumentLinks().mapNotNull { it.timestampProofPath }
            .mapNotNull { runCatching { vault.resolveDocumentPath(it).name }.getOrNull() }
        val sealedDir = vault.reportsSealed
        sealedDir.listFiles().orEmpty()
            .filter { it.isFile && it.name.contains("-later-anchor") && it.name.endsWith(".ots") && !it.name.contains("-upgraded") }
            .filter { f -> linkedNames.none { it.startsWith(f.nameWithoutExtension) } }
            .forEach { proofFile ->
                val dir = proofFile.parentFile ?: return@forEach
                val marker = File(dir, proofFile.nameWithoutExtension + "-anchor-certificate-confirmed.pdf")
                if (marker.exists()) return@forEach
                val upgradedFile = File(dir, proofFile.nameWithoutExtension + "-upgraded.ots")
                val source = if (upgradedFile.isFile) upgradedFile else proofFile
                val proof = runCatching { source.readBytes() }.getOrNull() ?: return@forEach
                val check = upgradeAndCheck(proof)
                if (!check.summary.valid) return@forEach
                if (!check.upgraded.contentEquals(proof) && !upgradedFile.exists()) {
                    upgradedFile.writeBytes(check.upgraded)
                }
                if (check.confirmed) {
                    val chain = check.chain!!
                    marker.writeBytes(
                        ConfirmedAnchorCertificate.build(
                            sourceName = proofFile.name.substringBefore("-later-anchor"),
                            sealId = proofFile.name.substringBefore("-later-anchor"),
                            sealedAt = null,
                            receiptDigestHex = check.summary.digestHex,
                            deliveredSha256 = null,
                            height = chain.height ?: 0L,
                            blockTime = chain.blockTime
                        )
                    )
                    out += DocumentOutcome(proofFile.name, true, true, chain.message)
                }
            }
        return out
    }

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        var i = 2
        val stem = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "")
        while (f.exists()) { f = File(dir, stem + "-" + i + (if (ext.isNotEmpty()) "." + ext else "")); i++ }
        return f
    }

    private object SealedOutputNamesHelper {
        fun confirmedAnchor(sourceName: String?, sealId: String): String {
            val stem = (sourceName ?: "sealed").substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]+"), "_").take(60)
            return stem + "-" + sealId.replace(Regex("[^A-Za-z0-9-]"), "") + "-anchor-certificate-confirmed.pdf"
        }
    }
}
