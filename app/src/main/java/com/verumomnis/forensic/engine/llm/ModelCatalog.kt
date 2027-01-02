package com.verumomnis.forensic.engine.llm

import com.verumomnis.forensic.core.Constitution

/** One shared extraction/chat model, plus an explicitly selectable permissive alternative. */
object ModelCatalog {
    /** The text-only LFM3 of versions before 5.2.22. Nothing uses it any more. */
    const val EARLIER_LFM3_FILE = "lfm3.gguf"

    /** LFM3 that also sees: the text model of 1.05 GB, and 0.2 GB for pictures in a file of its own. */
    val LFM3 = ModelDownloadManager.ModelSpec(
        id = "lfm3vl",
        displayName = "LFM3",
        url = Constitution.MODEL_LFM3_URL,
        sha256 = Constitution.MODEL_LFM3_SHA256,
        sizeBytes = Constitution.MODEL_LFM3_SIZE_BYTES,
        pictures = ModelDownloadManager.ModelSpec(
            id = "lfm3vl" + LlamaModel.PICTURES,
            displayName = "LFM3",
            url = Constitution.MODEL_LFM3_PICTURES_URL,
            sha256 = Constitution.MODEL_LFM3_PICTURES_SHA256,
            sizeBytes = Constitution.MODEL_LFM3_PICTURES_SIZE_BYTES
        )
    )

    val MINICPM5 = ModelDownloadManager.ModelSpec(
        id = "minicpm5",
        displayName = "MiniCPM5",
        url = Constitution.MODEL_MINICPM5_URL,
        sha256 = Constitution.MODEL_MINICPM5_SHA256,
        sizeBytes = Constitution.MODEL_MINICPM5_SIZE_BYTES
    )

    fun forName(name: String): ModelDownloadManager.ModelSpec? = when (name) {
        "LFM3" -> LFM3
        "MiniCPM5" -> MINICPM5
        else -> null // Legacy names are not downloadable new defaults.
    }

    fun forName(name: String, deviceRamGb: Int): ModelDownloadManager.ModelSpec? =
        if (deviceRamGb < 4) null else forName(name)

    fun variantsForName(name: String): List<ModelDownloadManager.ModelSpec> =
        listOfNotNull(forName(name))
}
