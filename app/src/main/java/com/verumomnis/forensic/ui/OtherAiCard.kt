package com.verumomnis.forensic.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verumomnis.forensic.seal.OtherAiShare
import com.verumomnis.forensic.ui.theme.VoAccentBlue
import com.verumomnis.forensic.ui.theme.VoBackground
import com.verumomnis.forensic.ui.theme.VoGold
import com.verumomnis.forensic.ui.theme.VoRedText
import com.verumomnis.forensic.ui.theme.VoTextMuted
import com.verumomnis.forensic.ui.theme.VoTextPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Offers the sealed document and the report instructions to an AI app of the user's choice. */
@Composable
internal fun OtherAiCard(sealedPdf: File, documentName: String, sealId: String?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { asking = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (busy) "Preparing both files…" else "Get the report from another AI", color = VoAccentBlue)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "For the full written report. Gives your sealed document and the report instructions to an AI app you choose.",
            color = VoTextMuted, fontSize = 12.sp, lineHeight = 17.sp
        )
        if (problem.isNotBlank()) Text(problem, color = VoRedText, fontSize = 13.sp, lineHeight = 19.sp)
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            containerColor = VoBackground,
            title = { Text("Use another AI?", color = VoTextPrimary) },
            text = { Text(OtherAiShare.NOTICE, color = VoTextPrimary, fontSize = 14.sp, lineHeight = 20.sp) },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    busy = true
                    problem = ""
                    scope.launch {
                        val outcome = withContext(Dispatchers.IO) {
                            runCatching { OtherAiShare.prepare(context, sealedPdf, documentName, sealId) }
                                .getOrElse { OtherAiShare.Outcome.NotPossible("The files could not be prepared.") }
                        }
                        busy = false
                        when (outcome) {
                            is OtherAiShare.Outcome.NotPossible -> problem = outcome.reason
                            is OtherAiShare.Outcome.Ready -> {
                                (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                                    ?.setPrimaryClip(ClipData.newPlainText("Request for the AI", OtherAiShare.REQUEST))
                                runCatching { context.startActivity(outcome.chooser) }
                                    .onFailure { problem = "No app on this phone could take both files." }
                            }
                        }
                    }
                }) { Text("Share both files", color = VoGold) }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel", color = VoTextMuted) } }
        )
    }
}
