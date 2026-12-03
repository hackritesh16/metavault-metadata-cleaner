package com.metavault.cleaner

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

/** Percentage estimates completed work from bytes read/written; verification reserves the final portion. */
internal data class VideoProgress(val stage: String, val percent: Int, val original: Long, val output: Long?)

private fun durationLabel(ms: Long): String {
    val seconds = ms / 1000
    return if (seconds < 60) "${seconds}s" else "${seconds / 60}m ${seconds % 60}s"
}

@Composable
internal fun VideoProcessing(name: String, started: Long, progress: VideoProgress, stopping: Boolean, onCancel: () -> Unit) {
    var now by remember(started) { mutableLongStateOf(started) }
    LaunchedEffect(started) {
        delay(400)
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    val elapsed = now - started
    if (elapsed < 400) return
    val remaining = if (elapsed >= 1000 && progress.percent in 1..97)
        "≈ " + durationLabel(elapsed * (100 - progress.percent) / progress.percent) else "Estimating…"
    Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(16.dp).verticalScroll(rememberScrollState())) {
            Surface(shape = AuroraLayout.cardShape, color = Surface2.copy(alpha = .96f)) {
                AuroraGlassCard {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        AuroraStatusChip("Metadata & verification", Clean)
                        Box(Modifier.size(84.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(progress = { progress.percent / 100f }, modifier = Modifier.fillMaxSize(), color = Clean)
                            Text("${progress.percent}%", color = TextMain, style = MaterialTheme.typography.titleLarge)
                        }
                        Text(name, color = TextMain, style = MaterialTheme.typography.titleMedium)
                        Text(progress.stage, color = Clean)
                    }
                    LinearProgressIndicator(progress = { progress.percent / 100f }, modifier = Modifier.fillMaxWidth(), color = Clean)
                    listOf("Original size" to (progress.original.takeIf { it > 0 }?.let(::sizeText) ?: "Reading…"),
                        "Output size" to (progress.output?.let(::sizeText) ?: "Pending"),
                        "Elapsed time" to durationLabel(elapsed), "Est. remaining" to remaining,
                        "Status" to if (stopping) "Cancelling…" else "Running locally").forEach { (label, value) ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(label, color = Muted)
                            Text(value, color = TextMain)
                        }
                    }
                    Text("Keep MetaVault open until the copy is ready.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    AuroraOutlinedButton(onClick = onCancel, enabled = !stopping, modifier = Modifier.fillMaxWidth()) { Text("Cancel Operation") }
                }
            }
        }
    }
}
