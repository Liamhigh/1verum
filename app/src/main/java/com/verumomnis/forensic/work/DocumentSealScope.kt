package com.verumomnis.forensic.work

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Owns the initial local PDF-sealing step independently of a screen's ViewModel.
 * The already-enqueued foreground report worker keeps the process active while
 * this short step completes; the long PDF/OCR/report stage belongs to WorkManager.
 */
internal object DocumentSealScope {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}
