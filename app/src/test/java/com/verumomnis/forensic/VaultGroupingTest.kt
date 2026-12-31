package com.verumomnis.forensic

import com.verumomnis.forensic.ui.ScanSet
import com.verumomnis.forensic.ui.VaultArtifact
import com.verumomnis.forensic.ui.VaultFolder
import com.verumomnis.forensic.ui.VaultGrouping
import com.verumomnis.forensic.ui.VaultLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Scan-set grouping (spec §4.1).
 *
 * A scan produces a sealed original, a report and a findings JSON. Listing those
 * as three loose files makes ten scans look like thirty unrelated documents and
 * hides which report belongs to which evidence, so they must collapse to one row.
 */
class VaultGroupingTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun file(name: String, bytes: Int = 10): File =
        temp.newFile(name).apply { writeBytes(ByteArray(bytes)) }

    @Test
    fun `the three artifacts of one scan collapse into a single set`() {
        val sets = VaultGrouping.group(
            raw = listOf(file("allfuels.pdf")),
            processed = emptyList(),
            sealed = listOf(file("allfuels_report.pdf"), file("allfuels_findings.json"))
        )
        assertEquals(1, sets.size)
        assertEquals(3, sets[0].artifacts.size)
        assertEquals(
            setOf(
                VaultArtifact.Kind.ORIGINAL,
                VaultArtifact.Kind.REPORT,
                VaultArtifact.Kind.FINDINGS
            ),
            sets[0].artifacts.map { it.kind }.toSet()
        )
    }

    @Test
    fun `a set is filed under the most advanced state it has reached`() {
        // Raw + sealed for the same case must file as Sealed, not Raw.
        val sets = VaultGrouping.group(
            raw = listOf(file("matter.pdf")),
            processed = emptyList(),
            sealed = listOf(file("matter_report.pdf"))
        )
        assertEquals(VaultFolder.SEALED, sets.single().folder)
    }

    @Test
    fun `an unrecognised file still appears rather than being dropped`() {
        // Anything in the vault must be visible in the vault. Silently hiding an
        // artifact the grouper cannot classify would lose evidence from view.
        val sets = VaultGrouping.group(
            raw = listOf(file("odd-artifact.xyz")),
            processed = emptyList(),
            sealed = emptyList()
        )
        assertEquals(1, sets.size)
        assertEquals("odd-artifact", sets.single().name)
    }

    @Test
    fun `separate cases do not merge`() {
        val sets = VaultGrouping.group(
            raw = listOf(file("caseA.pdf"), file("caseB.pdf")),
            processed = emptyList(),
            sealed = listOf(file("caseA_report.pdf"))
        )
        assertEquals(2, sets.size)
        assertEquals(setOf("caseA", "caseB"), sets.map { it.name }.toSet())
    }

    @Test
    fun `a set reports its combined size and flagged state`() {
        val sets = VaultGrouping.group(
            raw = listOf(file("case.pdf", 100)),
            processed = emptyList(),
            sealed = listOf(file("case_report.pdf", 50)),
            contradictionsByRef = mapOf("case" to 4)
        )
        val set = sets.single()
        assertEquals(150L, set.sizeBytes)
        assertTrue(set.flagged)
        assertEquals(4, set.contradictionCount)
    }

    @Test
    fun `base name strips the suffixes a scan appends`() {
        assertEquals("matter", VaultGrouping.baseName("matter_report.pdf"))
        assertEquals("matter", VaultGrouping.baseName("matter_report_2.pdf"))
        assertEquals("matter", VaultGrouping.baseName("matter_findings.json"))
        assertEquals("matter", VaultGrouping.baseName("matter-sealed.pdf"))
        assertEquals("matter", VaultGrouping.baseName("matter.pdf"))
        assertEquals("Matter A", VaultGrouping.baseName("Matter A-seal-certificate.pdf"))
        assertEquals("Matter A", VaultGrouping.baseName("Matter A-seal-certificate-PRIVATE-do-not-share.pdf"))
        assertEquals("Matter A", VaultGrouping.baseName("Matter A-VO-ABC123-anchor-certificate.pdf"))
        assertEquals("Matter A", VaultGrouping.baseName("Matter A-sealed-protected.pdf"))
    }

    @Test
    fun `readable names keep the file and add a seal reference`() {
        val whenLabel = VaultLabels.formatWhen("2026-11-21T19:00:00Z")
        assertEquals("21 Nov 2026, 19:00 UTC", whenLabel)
        val set = ScanSet(
            id = "linked:1",
            name = "lease_agreement.pdf",
            folder = VaultFolder.SEALED,
            artifacts = listOf(
                VaultArtifact("lease-sealed.pdf", file("lease-sealed.pdf"), VaultArtifact.Kind.SEALED_DOCUMENT, 10)
            ),
            timestamp = "2026-11-21T19:00:00Z",
            sealReference = "VO-A1C825E80000",
            passwordProtected = true,
            anchorLabel = "Anchored to Bitcoin"
        )
        assertEquals(
            "Lease agreement · Sealed document · 21 Nov 2026, 19:00 UTC · VO-A1C825E80000",
            VaultLabels.headline(set)
        )
        assertTrue(VaultLabels.matches(set, "lease VO-A1C825"))
        assertTrue(VaultLabels.matches(set, "sealed document"))
        assertFalse(VaultLabels.matches(set, "missing-name"))
    }

    @Test
    fun `raw evidence without a linked result never claims a clean or sealed analysis`() {
        val set = VaultGrouping.group(
            raw = listOf(file("raw.pdf")),
            processed = emptyList(),
            sealed = emptyList()
        ).single()
        assertFalse(set.analysisKnown)
        assertEquals("Raw evidence · not assessed here", set.statusLabel)
    }

    @Test
    fun `a known zero result differs from a missing result`() {
        val set = VaultGrouping.group(
            raw = emptyList(),
            processed = emptyList(),
            sealed = listOf(file("case_report.pdf")),
            contradictionsByRef = mapOf("case" to 0)
        ).single()
        assertTrue(set.analysisKnown)
        assertEquals("Analysed · no contradiction indicators flagged", set.statusLabel)
    }

    @Test
    fun `versioned sealed report exports remain discoverable as report artifacts`() {
        val sets = VaultGrouping.group(
            raw = emptyList(),
            processed = emptyList(),
            sealed = listOf(
                file("matter_report.json"),
                file("matter_report.pdf"),
                file("matter_report_2.pdf")
            )
        )

        assertEquals(1, sets.size)
        assertEquals("matter", sets.single().name)
        assertTrue(sets.single().artifacts.all { it.kind == VaultArtifact.Kind.REPORT })
    }

    private fun link(id: String, name: String) = com.verumomnis.forensic.model.LinkedDocumentRecord(
        id = id, sourceName = name, sourceSha512 = "a".repeat(128), createdAt = "2026-12-31T19:00:00Z",
        sourcePath = "evidence/raw/$id.pdf", forensicRequested = true
    )

    private fun notes(links: List<com.verumomnis.forensic.model.LinkedDocumentRecord>, active: String? = null) =
        VaultGrouping.group(
            raw = emptyList(), processed = emptyList(), sealed = emptyList(), links = links,
            resolvePath = { File(temp.root, it) }, activeLinkId = active
        ).associate { it.id.removePrefix("linked:") to it.linkNotes.joinToString(" | ") }

    @Test
    fun `a report that is being made is not called missing`() {
        val sealing = link("one", "case.pdf")
        assertEquals(
            "The forensic report is being made now. It appears here when it is finished | The document is being sealed now",
            notes(listOf(sealing), active = "one")["one"]
        )
        assertTrue(notes(listOf(sealing))["one"]!!.contains("Forensic report PDF not saved"))
        assertTrue(notes(listOf(sealing))["one"]!!.contains("Sealed PDF not created"))
    }

    @Test
    fun `a document that was already sealed is not called unsealed`() {
        val again = link("two", "case-sealed.pdf").copy(
            sourceAlreadySealed = true, sealId = "VO-0123456789AB", sealedSha512 = "b".repeat(128)
        )
        val alone = notes(listOf(again), active = "two")["two"]!!
        assertTrue(alone, alone.contains("already sealed (VO-0123456789AB), so it was not sealed again. Its certificates and .ots receipt are the ones made when it was sealed"))
        assertFalse(alone, alone.contains("not created") || alone.contains("not saved"))

        val first = link("one", "case.pdf").copy(sealedPdfPath = "reports/sealed/case-sealed.pdf", sealedSha512 = "B".repeat(128))
        assertTrue(notes(listOf(first, again))["two"]!!.contains("Its sealed copy, certificates and .ots receipt are under \"case.pdf\""))
    }
}
