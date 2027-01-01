package com.verumomnis.forensic

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.captureRoboImage
import com.verumomnis.forensic.ui.ScanSet
import com.verumomnis.forensic.ui.VAULT_LIST_TAG
import com.verumomnis.forensic.ui.VaultArtifact
import com.verumomnis.forensic.ui.VaultFolder
import com.verumomnis.forensic.ui.VaultRedesignScreen
import com.verumomnis.forensic.ui.theme.VerumOmnisTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Regression tests for the website-parity Vault layout and document viewing area. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VaultWebsiteUiRegressionTest {
    @get:Rule val compose = createComposeRule()

    private fun makeSet(name: String, count: Int): ScanSet {
        val cache = RuntimeEnvironment.getApplication().cacheDir
        val files = (1..count).map { i ->
            File(cache, "${name}_file$i.pdf").apply { writeText("sample bytes $i") }
        }
        return ScanSet(
            id = "linked:$name",
            name = name,
            folder = VaultFolder.SEALED,
            artifacts = files.mapIndexed { idx, f ->
                VaultArtifact(
                    fileName = f.name, file = f,
                    kind = if (idx == 0) VaultArtifact.Kind.REPORT else VaultArtifact.Kind.SEALED_DOCUMENT,
                    sizeBytes = f.length()
                )
            },
            timestamp = "2026-12-24T02:00:00Z",
            sourceSha512 = "ab".repeat(32),
            reportReference = "VO-REPORT-TEST"
        )
    }

    private fun scrollTo(text: String) = compose.onNodeWithTag(VAULT_LIST_TAG).performScrollToNode(hasText(text))

    @Test
    fun everythingScrollsTogetherAndNothingIsFixedOverTheFiles() {
        val sets = (1..8).map { makeSet("case_document_number_$it.pdf", 2) }
        var opened = false
        var newDoc = false
        compose.setContent {
            VerumOmnisTheme {
                VaultRedesignScreen(
                    allSets = sets,
                    onOpenArtifact = { opened = true },
                    onDeleteSet = {},
                    onEmptyVault = {},
                    onNewDocument = { newDoc = true }
                )
            }
        }
        compose.onAllNodesWithText("Open document")[0].assertIsDisplayed()
        compose.onNodeWithText("Seal document").assertIsDisplayed().performClick()
        assertTrue(newDoc)
        compose.onAllNodesWithText("Open document")[0].performClick()
        assertTrue(opened)
        compose.onRoot().captureRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/vault-website-parity.png")
        scrollTo("Empty Vault")
        // At the end of the list the search and the filters have moved away with the rest.
        compose.onNodeWithText("Empty Vault").assertIsDisplayed()
        compose.onNodeWithText("Search the vault").assertDoesNotExist()
        compose.onNodeWithText("Seal document").assertDoesNotExist()
    }

    /** A phone set to large text showed half of one file between the search and the buttons. */
    @Test
    @Config(sdk = [33], qualifiers = "w360dp-h700dp-mdpi")
    fun withLargeTextTheFirstFileIsWhollyOnTheScreen() {
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 2f)
            ) {
                VerumOmnisTheme {
                    VaultRedesignScreen((1..4).map { makeSet("property-statement-$it.pdf", 2) }, {}, {}, {}, {})
                }
            }
        }
        compose.onRoot().captureRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/vault-large-text.png")
        compose.onNodeWithText("property-statement-1.pdf").assertIsDisplayed()
        compose.onAllNodesWithText("Open document")[0].assertIsDisplayed()
        val search = compose.onNodeWithContentDescription("Search name, type or seal reference").getUnclippedBoundsInRoot()
        assertTrue("the search is one line", (search.bottom - search.top).value < 70f)
    }

    @Test
    fun aFileNamedLikeAPartOfTheScreenIsListed() {
        compose.setContent {
            VerumOmnisTheme { VaultRedesignScreen(listOf("search", "filters", "empty-vault").map { makeSet(it, 1).copy(id = it) }, {}, {}, {}, {}) }
        }
        scrollTo("Empty Vault")
        compose.onNodeWithText("Empty Vault").assertIsDisplayed()
    }

    @Test
    fun aSearchThatFindsNothingSaysSoAndLeadsBack() {
        compose.setContent {
            VerumOmnisTheme { VaultRedesignScreen(listOf(makeSet("one.pdf", 1)), {}, {}, {}, {}) }
        }
        compose.onNodeWithContentDescription("Search name, type or seal reference").performTextInput("zzz")
        compose.onNodeWithText("Nothing found").assertIsDisplayed()
        compose.onNodeWithText("View all documents").performClick()
        compose.onNodeWithText("one.pdf").assertIsDisplayed()
    }

    @Test
    fun expandShowsFullHashAndAllFilesToggle() {
        val set = makeSet("display-case.pdf", 3)
        compose.setContent {
            VerumOmnisTheme {
                VaultRedesignScreen(listOf(set), {}, {}, {}, {})
            }
        }
        compose.onNodeWithText("All files (3)").assertIsDisplayed().performClick()
        compose.onNodeWithText("Hide files").assertIsDisplayed()
        compose.onNodeWithText("Full source SHA-512: ${set.sourceSha512}").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Case ID: ${set.id}").assertIsDisplayed()
    }

    @Test
    fun emptyVaultDialogKeepsExactConfirmationLabels() {
        compose.setContent {
            VerumOmnisTheme {
                VaultRedesignScreen(listOf(makeSet("one.pdf", 1)), {}, {}, {}, {})
            }
        }
        scrollTo("Empty Vault")
        compose.onNodeWithText("Empty Vault").performClick()
        compose.onNodeWithText("Empty the vault?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNodeWithText("Delete All").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Empty the vault?").assertDoesNotExist()
    }
}
