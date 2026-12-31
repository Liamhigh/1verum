package com.verumomnis.forensic.ui

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun AudioSealPanel(viewModel: VerumViewModel) {
    val context = LocalContext.current
    var message by remember { mutableStateOf("") }
    var transcribe by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var sealing by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        if (password.isNotEmpty() && password.length < 8) {
            message = "Use a ZIP password of 8 or more characters, or leave it blank."
            return@rememberLauncherForActivityResult
        }
        message = "Sealing…"
        sealing = true
        val chosen = password
        val doTranscribe = transcribe
        Thread {
            val main = Handler(Looper.getMainLooper())
            val result = runCatching {
                viewModel.sealPickedFiles(context, uris, doTranscribe, chosen.ifBlank { null }) { step ->
                    main.post { message = step }
                }
            }.getOrElse { "Sealing failed. " + it.message.orEmpty() }
            main.post { message = result; sealing = false }
        }.start()
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text("Seal voice notes, photos and chat exports", fontSize = 16.sp)
        Spacer(Modifier.height(6.dp))
        Text(
            "Each recording or video is sealed unchanged, with its own certificate and .ots receipt. Photos become a sealed PDF page that records the original file SHA-512, with an .ots receipt for the finished page. A WhatsApp chat export (.zip) is unpacked on this device, and you are told about any file in it that was not sealed.",
            fontSize = 13.sp
        )
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { transcribe = !transcribe }, modifier = Modifier.fillMaxWidth()) {
            Text(if (transcribe) "Transcription on: audio is sent to the website service after sealing" else "Transcription off: your files stay on this device")
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Optional ZIP password, 8 or more characters") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        Button(enabled = !sealing, onClick = {
            picker.launch(arrayOf(
                "audio/*", "video/*", "image/png", "image/jpeg", "application/pdf",
                "text/plain", "application/zip", "application/x-zip-compressed"
            ))
        }, modifier = Modifier.fillMaxWidth()) {
            Text("Choose voice notes, photos or a chat export")
        }
        if (message.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(message, fontSize = 13.sp)
        }
    }
}
