package com.verumomnis.forensic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposeFontFamilyTest {
    @Test
    fun composeUiSourcesUseOnlySharedFontFamilies() {
        val sourceRoot = locateUiSourceRoot()
        val sourceFiles = sourceRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .toList()
        val relativePaths = sourceFiles.map { it.relativeTo(sourceRoot).invariantSeparatorsPath }.toSet()

        assertTrue("Expected Compose UI Kotlin sources under $sourceRoot", sourceFiles.isNotEmpty())
        assertEquals(
            "Review the typography scan exclusions when UI files are added, removed, or moved",
            ALLOWLIST.keys,
            ALLOWLIST.keys.intersect(relativePaths)
        )

        val findings = sourceFiles
            .filterNot { it.relativeTo(sourceRoot).invariantSeparatorsPath in ALLOWLIST }
            .flatMap { file ->
                findUnapprovedFonts(file.readText()).map { finding ->
                    "${file.relativeTo(sourceRoot).invariantSeparatorsPath}:$finding"
                }
            }

        assertTrue(
            "Compose UI font overrides must use Cormorant, SourceSans, or JetBrainsMono:\n" +
                findings.joinToString("\n"),
            findings.isEmpty()
        )
    }

    @Test
    fun rejectsAnIntentionallyDisallowedScreenOverride() {
        val findings = findUnapprovedFonts(
            """
            Text("Unexpected platform font", fontFamily = FontFamily.SansSerif)
            """.trimIndent()
        )

        assertTrue("A platform-default family must fail the scan", findings.isNotEmpty())
    }

    @Test
    fun rejectsDeviceDefaultTypefacesEvenWithoutAFontFamilyProperty() {
        val findings = findUnapprovedFonts(
            """
            val paint = Paint().apply { typeface = Typeface.DEFAULT }
            """.trimIndent()
        )

        assertTrue("A device-default typeface must fail the scan", findings.isNotEmpty())
    }

    private fun locateUiSourceRoot(): File {
        val relativePath = "src/main/java/com/verumomnis/forensic/ui"
        return sequenceOf(File(relativePath), File("app/$relativePath"))
            .firstOrNull { it.isDirectory }
            ?: throw AssertionError("Could not locate the app's Compose UI source directory")
    }

    private fun findUnapprovedFonts(source: String): List<String> {
        val uncommented = source
            .replace(Regex("""(?s)/\*.*?\*/"""), "")
            .replace(Regex("""(?m)//.*$"""), "")
        val findings = mutableListOf<String>()

        FONT_FAMILY_ASSIGNMENT.findAll(uncommented).forEach { match ->
            val expression = match.groupValues[1].trim().trimEnd(')', ';').trim()
            if (expression !in APPROVED_FAMILIES) {
                findings += "unapproved fontFamily = $expression"
            }
        }

        DISALLOWED_FAMILY_CONSTRUCTION.findAll(uncommented).forEach {
            findings += "custom FontFamily construction is not allowed in a screen"
        }
        DEVICE_DEFAULT_TYPEFACE.findAll(uncommented).forEach {
            findings += "device-default typeface ${it.value} is not allowed in Compose UI"
        }

        return findings
    }

    companion object {
        private val APPROVED_FAMILIES = setOf("Cormorant", "SourceSans", "JetBrainsMono")
        private val FONT_FAMILY_ASSIGNMENT = Regex("""\bfontFamily\s*=\s*([^,\n]+)""")
        private val DISALLOWED_FAMILY_CONSTRUCTION = Regex("""\bFontFamily\s*\(""")
        private val DEVICE_DEFAULT_TYPEFACE = Regex(
            """\b(?:FontFamily\s*\.\s*(?:Default|SansSerif|Serif|Monospace|Cursive)|""" +
                """Typeface\s*\.\s*(?:DEFAULT(?:_BOLD)?|SANS_SERIF|SERIF|MONOSPACE))\b"""
        )

        /**
         * These files are deliberately outside the screen-font rule:
         * - Type.kt is the canonical declaration of the three approved families.
         * - The remaining files are data, services, markdown conversion, or
         *   view-model code rather than Compose UI.
         * The scan root is the app's source `ui` package, so generated build
         * output is not included.
         */
        private val ALLOWLIST = mapOf(
            "ConstitutionMarkdown.kt" to "Markdown-to-annotated-text conversion; not a Compose screen",
            "DocumentSealServices.kt" to "Document sealing services; not a Compose screen",
            "IngestResult.kt" to "Ingest result model; not a Compose screen",
            "MediaIngestor.kt" to "Media ingestion services; not a Compose screen",
            "SealStage.kt" to "Sealing pipeline model; not a Compose screen",
            "SealTimestampPresentation.kt" to "Timestamp presentation model; not a Compose screen",
            "VaultFolder.kt" to "Vault folder model; not a Compose screen",
            "VerumViewModel.kt" to "View-model and state handling; not a Compose screen",
            "theme/Type.kt" to "Canonical shared font-family declarations and Material typography"
        )
    }
}
