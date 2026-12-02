// SPDX-License-Identifier: GPL-3.0-or-later
package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.YSCodeApplication
import com.example.ui.theme.LocalYSCodeColors
import com.example.update.PRIVACY_NOTICE_VERSION
import com.example.update.Telemetry
import com.example.update.UpdateManager
import com.example.util.CrashReporter
import kotlinx.coroutines.launch

/** "Check for updates" dialog: check, show notes, download with progress, verify, install. */
@Composable
fun UpdateDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val mgr = remember { UpdateManager(ctx.applicationContext) }
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<UpdateManager.CheckResult?>(null) }
    var progress by remember { mutableFloatStateOf(-1f) }
    var message by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { state = mgr.check() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Updates") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (val s = state) {
                    null -> Text("Checking for updates...")
                    is UpdateManager.CheckResult.UpToDate -> Text("You have the latest version (${CrashReporter.versionName(ctx)}).")
                    is UpdateManager.CheckResult.NotReleased -> Text("No public release is available yet.")
                    is UpdateManager.CheckResult.Error -> Text(s.message)
                    is UpdateManager.CheckResult.Available -> {
                        Text("Version ${s.release.versionName} is available (you have ${CrashReporter.versionName(ctx)}).")
                        if (s.release.notes.isNotBlank()) Text(s.release.notes.take(1200), style = MaterialTheme.typography.bodySmall)
                        if (progress >= 0f) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    }
                }
                message?.let { Text(it, color = LocalYSCodeColors.current.warn, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            val s = state
            if (s is UpdateManager.CheckResult.Available) {
                Button(enabled = progress < 0f || progress >= 1f, onClick = {
                    message = null
                    progress = 0f
                    scope.launch {
                        message = mgr.downloadAndInstall(s.release) { progress = it }
                        if (message != null) progress = -1f
                    }
                }) { Text("Download and install") }
            } else {
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
        dismissButton = {
            if (state is UpdateManager.CheckResult.Available) TextButton(onClick = onDismiss) { Text("Later") }
        }
    )
}

/** Feedback / bug report to the developer (only sent when the user presses Send). */
@Composable
fun FeedbackDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val telemetry = remember { Telemetry(ctx.applicationContext) }
    val scope = rememberCoroutineScope()
    var kind by remember { mutableStateOf("bug") }
    var text by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var withDiag by remember { mutableStateOf(true) }
    var sending by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var sent by remember { mutableStateOf(false) }
    var deleteCode by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!sending) onDismiss() },
        title = { Text("Send feedback") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("bug" to "Bug", "idea" to "Idea", "other" to "Other").forEach { (k, label) ->
                        FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(label) })
                    }
                }
                OutlinedTextField(
                    value = text, onValueChange = { text = it.take(4000) }, label = { Text("What happened / your idea") },
                    modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 6
                )
                OutlinedTextField(
                    value = contact, onValueChange = { contact = it.take(200) }, label = { Text("Contact (optional)") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true
                )
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(checked = withDiag, onCheckedChange = { withDiag = it })
                    Text("Include diagnostic report (app/Android version, Linux status; no chats or code)", style = MaterialTheme.typography.bodySmall)
                }
                if (!sent) {
                    Text(
                        "We keep your message for up to 12 months to fix the problem. You get a code to delete it any time. " +
                            "Do not include personal data you do not want stored. If you are under 18, ask a parent or guardian first.",
                        style = MaterialTheme.typography.labelSmall, color = LocalYSCodeColors.current.textDim
                    )
                }
                result?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (sent) LocalYSCodeColors.current.success else LocalYSCodeColors.current.danger) }
                deleteCode?.let { code ->
                    Text("Keep this code to delete your message later:", style = MaterialTheme.typography.bodySmall)
                    Text(code, style = MaterialTheme.typography.bodySmall, color = LocalYSCodeColors.current.text)
                    TextButton(onClick = {
                        val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("YSCode delete code", code))
                        android.widget.Toast.makeText(ctx, "Code copied", android.widget.Toast.LENGTH_SHORT).show()
                    }) { Text("Copy code") }
                    Text("The app also remembers it: Settings, Privacy, Delete my sent feedback.", style = MaterialTheme.typography.labelSmall, color = LocalYSCodeColors.current.textDim)
                }
            }
        },
        confirmButton = {
            if (sent) TextButton(onClick = onDismiss) { Text("Close") }
            else Button(enabled = !sending && text.trim().length >= 5, onClick = {
                sending = true
                result = null
                scope.launch {
                    val diag = if (withDiag) {
                        runCatching { CrashReporter.buildReport(ctx, (ctx.applicationContext as YSCodeApplication).container.linuxEnv) }.getOrNull()
                    } else null
                    val fr = telemetry.sendFeedback(kind, text.trim(), contact.trim(), diag)
                    sending = false
                    sent = fr.error == null
                    deleteCode = fr.deleteCode
                    result = fr.error ?: "Thank you! Your feedback was sent."
                }
            }) { Text(if (sending) "Sending..." else "Send") }
        },
        dismissButton = { if (!sent) TextButton(enabled = !sending, onClick = onDismiss) { Text("Cancel") } }
    )
}

/** Opens the website page for the privacy notice or the request page. */
private fun openPrivacyPage(ctx: android.content.Context, path: String, base: String) {
    runCatching {
        ctx.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(base.trimEnd('/') + path))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

/**
 * The consent question for anonymous usage stats (also shown again when the privacy notice changes).
 * It lists exactly what is sent, why, for how long, who may agree, and how to withdraw. Default stays OFF.
 */
@Composable
fun StatsConsentDialog(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val telemetry = remember { Telemetry(ctx.applicationContext) }
    val scope = rememberCoroutineScope()
    fun decline() { telemetry.enabled = false; telemetry.consentVersion = ""; telemetry.consentAsked = true; onDone() }
    AlertDialog(
        onDismissRequest = { decline() },
        title = { Text("Help improve YSCode?") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("If you agree, once a day the app sends us:")
                Text("- a random install ID\n- the app version\n- the Android version\n- the CPU type\n- the version of this privacy notice that you agreed to", style = MaterialTheme.typography.bodySmall)
                Text("Why: to count active users and decide which versions and devices to support. We never receive your chats, code, files, API keys or device model.")
                Text("We keep it for up to 13 months after your last report. You can turn it off any time in Settings, Privacy, and delete what we stored there or on the website.")
                Text("Agree only if you are 18 or older, or a parent or guardian agrees for you. Saying no costs you nothing: the whole app works the same.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { scope.launch { openPrivacyPage(ctx, "/privacy", telemetry.websiteUrl()) } }) { Text("Read the privacy notice") }
            }
        },
        confirmButton = {
            Button(onClick = {
                telemetry.enabled = true
                telemetry.consentVersion = PRIVACY_NOTICE_VERSION
                telemetry.consentAsked = true
                scope.launch { telemetry.pingIfDue() }
                onDone()
            }) { Text("I am 18+ and agree") }
        },
        dismissButton = { TextButton(onClick = { decline() }) { Text("No thanks") } }
    )
}

/** Privacy controls for Settings: see what is stored, withdraw and delete, delete sent feedback, install ID, website pages. */
@Composable
fun PrivacyControls(onStatsOff: () -> Unit) {
    val ctx = LocalContext.current
    val telemetry = remember { Telemetry(ctx.applicationContext) }
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val colors = LocalYSCodeColors.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Privacy", style = MaterialTheme.typography.titleSmall, color = colors.text)
        Text(
            "Your install ID: ${telemetry.peekInstallId() ?: "none (stats were never on)"}",
            style = MaterialTheme.typography.bodySmall, color = colors.textDim
        )
        OutlinedButton(enabled = !busy, onClick = { busy = true; scope.launch { message = telemetry.showStoredData(); busy = false } }, modifier = Modifier.fillMaxWidth()) {
            Text("Show what is stored about me")
        }
        OutlinedButton(enabled = !busy, onClick = {
            busy = true
            scope.launch { message = telemetry.withdrawAndErase(); onStatsOff(); busy = false }
        }, modifier = Modifier.fillMaxWidth()) { Text("Turn off stats and delete my usage data") }
        OutlinedButton(enabled = !busy, onClick = { busy = true; scope.launch { message = telemetry.deleteSentFeedback(); busy = false } }, modifier = Modifier.fillMaxWidth()) {
            Text("Delete my sent feedback")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { scope.launch { openPrivacyPage(ctx, "/privacy", telemetry.websiteUrl()) } }) { Text("Privacy notice") }
            TextButton(onClick = { scope.launch { openPrivacyPage(ctx, "/privacy-request", telemetry.websiteUrl()) } }) { Text("Requests and complaints") }
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.text) }
    }
}

/** Banner shown on Home when a newer version is known. */
@Composable
fun UpdateBanner(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val mgr = remember { UpdateManager(ctx.applicationContext) }
    var release by remember { mutableStateOf(mgr.cachedAvailable()) }
    var showDialog by remember { mutableStateOf(false) }
    val colors = LocalYSCodeColors.current
    val r = release ?: return
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.accent),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("Update ${r.versionName} is available", style = MaterialTheme.typography.titleSmall, color = colors.text, modifier = Modifier.weight(1f))
            TextButton(onClick = { mgr.dismiss(r); release = null }) { Text("Later") }
            Button(onClick = { showDialog = true }) { Text("Update") }
        }
    }
    if (showDialog) UpdateDialog { showDialog = false }
}
