package com.verumomnis.forensic

import com.verumomnis.forensic.core.Constitution
import com.verumomnis.forensic.core.DeviceTier
import com.verumomnis.forensic.core.ModelLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreGovernanceTest {
    @Test
    fun constitutionConstantsAreImmutableValues() {
        assertEquals("6.1", Constitution.VERSION)
        assertTrue(Constitution.FINAL)
        assertTrue(Constitution.FINDINGS_STATED_AS_FACT)
        assertEquals(9, Constitution.BRAIN_COUNT)
        assertEquals(20, Constitution.COMMISSION_PERCENT)
        assertEquals(72, Constitution.DEAD_MAN_SWITCH_HOURS)
        assertEquals(7, Constitution.GUARDIAN_COUNCIL_SIZE)
        assertEquals(0.003, Constitution.ETHICS_HALT_THRESHOLD, 0.0)
    }

    @Test
    fun lowMemoryDeviceDoesNotPromiseAnLlm() {
        val models = ModelLoader.loadModels(3)
        assertEquals(DeviceTier.LOW_END, DeviceTier.forRam(3))
        assertTrue(models.isEmpty())
        assertEquals("Deterministic only", ModelLoader.communicator(models).name)
    }

    @Test
    fun premiumDeviceStillUsesOneSharedModel() {
        val models = ModelLoader.loadModels(8)
        assertEquals(DeviceTier.PREMIUM, DeviceTier.forRam(8))
        assertEquals(1, models.size)
        assertEquals(ModelLoader.reportWriter(models).name, ModelLoader.communicator(models).name)
    }

    @Test
    fun modelIsDownloadedAndVerifiedNotBundled() {
        val model = ModelLoader.loadModels(4).single()
        assertEquals("LFM3", model.name)
        assertEquals(false, model.bundled)
    }
}
