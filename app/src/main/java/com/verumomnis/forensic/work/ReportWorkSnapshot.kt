package com.verumomnis.forensic.work

import com.verumomnis.forensic.engine.contradiction.FindingsJsonEmitter
import com.verumomnis.forensic.model.ForensicFindings
import com.verumomnis.forensic.model.SealRecord
import kotlinx.serialization.Serializable

/** Exact analysis state for reconnecting the report, evidence chat and review UI. */
@Serializable
data class ReportWorkSnapshot(
    val findings: ForensicFindings,
    val seal: SealRecord,
    val candidates: List<FindingsJsonEmitter.FindingsContradictionRecord> = emptyList(),
    val constitutionalAi: com.verumomnis.forensic.engine.ai.ConstitutionalExtractionResult? = null,
    val constitutionalAiStatus: String = "NOT_RUN",
    val constitutionalAiJsonPath: String? = null
)
