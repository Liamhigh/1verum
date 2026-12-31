package com.verumomnis.forensic

import com.verumomnis.forensic.model.LinkedDocumentRecord
import com.verumomnis.forensic.vault.EvidenceVault
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A running report reads the list of documents while the user may be deleting one. */
class VaultListWhileDeletingTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun aDocumentDeletedWhileTheListIsReadIsLeftOut() {
        val vault = EvidenceVault(folder.root, masterKeyProvider = { javax.crypto.spec.SecretKeySpec(ByteArray(32) { 7 }, "AES") })
        fun record(id: String) = LinkedDocumentRecord(id = id, sourceName = "$id.pdf", sourceSha512 = "a".repeat(128), createdAt = "2026-12-31T10:00:00Z", sourcePath = "evidence_raw/$id.pdf", forensicRequested = false)
        (1..20).forEach { vault.saveDocumentLink(record("kept-$it")) }
        val kept = folder.root.walk().first { it.name == "kept-1.json" }
        val doomed = (1..2_000).map { n ->
            File(kept.parentFile, "gone-$n.json").apply { writeText(kept.readText().replace("kept-1", "gone-$n")) }
        }
        val deleting = Thread { doomed.forEach { it.delete() } }
        deleting.start()
        while (deleting.isAlive) assertEquals(20, vault.listDocumentLinks().count { it.id.startsWith("kept-") })
        deleting.join()
        assertEquals(20, vault.listDocumentLinks().size)
    }
}
