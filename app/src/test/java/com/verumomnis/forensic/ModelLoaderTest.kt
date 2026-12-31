package com.verumomnis.forensic

import com.verumomnis.forensic.core.Llm
import com.verumomnis.forensic.core.LlmCommunicationStyle
import com.verumomnis.forensic.core.LlmRole
import com.verumomnis.forensic.core.ModelLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelLoaderTest {
    @Test
    fun belowFourGbIsExplicitlyDeterministicOnly() {
        listOf(1, 2, 3).forEach { ram ->
            val models = ModelLoader.loadModels(ram)
            assertTrue(models.isEmpty())
            assertEquals("Deterministic only", ModelLoader.communicator(models).name)
            assertEquals("Deterministic only", ModelLoader.reportWriter(models).name)
        }
    }

    @Test
    fun supportedTiersLoadExactlyOneSharedModel() {
        listOf(4, 6, 8, 16).forEach { ram ->
            val models = ModelLoader.loadModels(ram)
            assertEquals(listOf("LFM3"), models.map { it.name })
            assertEquals(LlmRole.REPORT_WRITER, models.single().role)
            assertEquals(LlmCommunicationStyle.UNRESTRICTED, models.single().communicationStyle)
            assertFalse(models.single().bundled)
            assertEquals("LFM3", ModelLoader.communicator(models).name)
            assertEquals("LFM3", ModelLoader.reportWriter(models).name)
        }
    }

    @Test
    fun miniCpmAlternativeUsesSameSharedRoleWithoutSecondWeights() {
        val alternative = listOf(Llm("MiniCPM5", LlmRole.REPORT_WRITER, bundled = false))
        assertEquals("MiniCPM5", ModelLoader.communicator(alternative).name)
        assertEquals("MiniCPM5", ModelLoader.reportWriter(alternative).name)
        assertEquals(1, alternative.size)
    }
}
