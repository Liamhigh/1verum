package com.verumomnis.forensic.model

import kotlinx.serialization.Serializable

/** A source PDF's immutable identity and page range inside its merged bundle. */
@Serializable
data class BundleDocumentProvenance(
    val fileName: String,
    val sha512: String,
    val sourcePath: String? = null,
    val pageCount: Int,
    val firstBundlePage: Int,
    val lastBundlePage: Int,
    val sourceAlreadySealed: Boolean = false,
    val sealId: String? = null,
    val sealCheckBasis: String? = null,
    val earlierSealIds: List<String> = emptyList()
)
