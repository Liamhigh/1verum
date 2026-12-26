package com.verumomnis.forensic.core

/** One shared, hash-verified model performs AI extraction and communication. */
enum class LlmRole { REPORT_WRITER, COMMUNICATOR, LEGAL, RND }
enum class LlmCommunicationStyle { RESTRICTED, UNRESTRICTED }

data class Llm(
    val name: String,
    val role: LlmRole,
    val bundled: Boolean,
    val flagship: Boolean = false,
    val communicationStyle: LlmCommunicationStyle = LlmCommunicationStyle.UNRESTRICTED
)

enum class DeviceTier(val label: String) {
    LOW_END("Low-End"), STANDARD("Standard"), PREMIUM("Premium"), ENTERPRISE("Enterprise");
    companion object {
        fun forRam(deviceRamGb: Int): DeviceTier = when {
            deviceRamGb >= 16 -> ENTERPRISE
            deviceRamGb >= 8 -> PREMIUM
            deviceRamGb >= 4 -> STANDARD
            else -> LOW_END
        }
    }
}

object ModelLoader {
    fun isFlagship(deviceRamGb: Int): Boolean = deviceRamGb >= 8

    /** Below 4 GB physical RAM the app explicitly stays deterministic-only. */
    fun loadModels(deviceRamGb: Int): List<Llm> =
        if (deviceRamGb < 4) emptyList()
        else listOf(Llm("LFM3", LlmRole.REPORT_WRITER, bundled = false))

    fun communicator(models: List<Llm>): Llm =
        models.firstOrNull { it.name == "LFM3" || it.name == "MiniCPM5" }
            ?: Llm("Deterministic only", LlmRole.COMMUNICATOR, bundled = true)

    fun reportWriter(models: List<Llm>): Llm =
        models.firstOrNull { it.name == "LFM3" || it.name == "MiniCPM5" }
            ?: Llm("Deterministic only", LlmRole.REPORT_WRITER, bundled = true)
}
