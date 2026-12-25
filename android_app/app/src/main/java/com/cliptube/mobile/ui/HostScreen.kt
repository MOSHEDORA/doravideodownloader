package com.cliptube.mobile.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cliptube.mobile.ClipTubeApp
import com.cliptube.mobile.data.BotConnectionState
import com.cliptube.mobile.data.DownloadJob
import com.cliptube.mobile.data.JobStatus
import com.cliptube.mobile.data.LogLevel
import com.cliptube.mobile.service.ClipTubeHostService
import com.cliptube.mobile.state.HostState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HostScreen(onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val snap by HostState.snapshot.collectAsStateWithLifecycle()
    val jobs by HostState.jobs.collectAsStateWithLifecycle()
    val logs by HostState.logs.collectAsStateWithLifecycle()
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val hasToken = remember(snap.serviceRunning, snap.botState) {
        ClipTubeApp.instance.settings.telegramToken.isNotEmpty()
    }

    val activeJobs = remember(jobs) {
        jobs.filter { it.status in listOf(JobStatus.QUEUED, JobStatus.DOWNLOADING, JobStatus.PROCESSING) }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Hero Power Control Card
        item {
            Surface(
                color = CtColors.Card,
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, if (snap.serviceRunning) CtColors.Green.copy(alpha = 0.45f) else CtColors.Border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val dotColor = when {
                                    snap.botState == BotConnectionState.ONLINE -> CtColors.Green
                                    snap.botState == BotConnectionState.CONFLICT -> CtColors.Amber
                                    snap.serviceRunning -> CtColors.Cyan
                                    else -> CtColors.Muted
                                }
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(dotColor)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = if (snap.serviceRunning) "Host Service Active" else "Host Service Stopped",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 17.sp,
                                    color = CtColors.Text
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = when {
                                    !snap.engineReady && snap.engineError != null -> "Engine error: ${snap.engineError}"
                                    !snap.engineReady -> "Initializing yt-dlp + FFmpeg…"
                                    snap.botState == BotConnectionState.ONLINE -> "Telegram @${snap.botUsername} reachable from any device"
                                    snap.botState == BotConnectionState.CONFLICT -> "409 Conflict — stop other bot poller or clear webhook"
                                    snap.botState == BotConnectionState.ERROR -> snap.botError ?: "Check bot token in Settings"
                                    snap.serviceRunning -> "Connecting to Telegram…"
                                    !hasToken -> "Add your Bot Token in Settings to enable Telegram"
                                    else -> "Start to host Telegram bot & Wi-Fi dashboard"
                                },
                                fontSize = 13.sp,
                                color = if (snap.botState == BotConnectionState.ERROR || snap.botState == BotConnectionState.CONFLICT) CtColors.Amber else CtColors.Muted
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    // Status Pills
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusChip(
                            label = if (snap.engineReady) "yt-dlp ${snap.ytDlpVersion.take(12)}" else "Engine loading",
                            accent = if (snap.engineReady) CtColors.Green else CtColors.Amber
                        )
                        StatusChip(
                            label = "${snap.activeCount} active • ${snap.totalCompleted} done",
                            accent = if (snap.activeCount > 0) CtColors.Cyan else CtColors.Muted
                        )
                    }

                    Spacer(Modifier.height(16.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                if (snap.serviceRunning) {
                                    ClipTubeHostService.stop(context)
                                } else {
                                    ClipTubeHostService.start(context)
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (snap.serviceRunning) Color(0xFF2B2024) else CtColors.BrandRed
                            )
                        ) {
                            Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = if (snap.serviceRunning) "Stop Bot Host" else "Start Bot Host",
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp
                            )
                        }
                        if (!hasToken) {
                            OutlinedButton(
                                onClick = onOpenSettings,
                                modifier = Modifier.height(50.dp),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, CtColors.Border)
                            ) {
                                Icon(Icons.Rounded.Settings, contentDescription = "Settings", tint = CtColors.Text)
                            }
                        }
                    }
                }
            }
        }

        // LAN Wi-Fi QR Code Card
        item {
            Surface(
                color = CtColors.Card,
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, CtColors.Border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.QrCode2, contentDescription = null, tint = CtColors.BrandCoral, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Wi-Fi / LAN Dashboard", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = CtColors.Text)
                    }
                    Spacer(Modifier.height(6.dp))
                    val lanUrl = snap.lanUrl
                    if (snap.lanRunning && lanUrl != null) {
                        val qrBitmap = remember(lanUrl) { QrCodeUtil.generate(lanUrl, 420) }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            if (qrBitmap != null) {
                                Image(
                                    bitmap = qrBitmap.asImageBitmap(),
                                    contentDescription = "LAN Dashboard QR Code",
                                    modifier = Modifier
                                        .size(116.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color.White)
                                        .padding(4.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Scan from any phone or laptop on the same Wi-Fi:",
                                    fontSize = 12.sp,
                                    color = CtColors.Muted
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    lanUrl,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    color = CtColors.BrandCoral
                                )
                                if (snap.lanPinEnabled) {
                                    Text("PIN protected", fontSize = 11.sp, color = CtColors.Amber)
                                }
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cm.setPrimaryClip(ClipData.newPlainText("ClipTube URL", lanUrl))
                                            Toast.makeText(context, "Copied URL", Toast.LENGTH_SHORT).show()
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, CtColors.Border)
                                    ) {
                                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Copy", fontSize = 12.sp)
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            val share = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_TEXT, "ClipTube Wi-Fi Dashboard: $lanUrl")
                                            }
                                            context.startActivity(Intent.createChooser(share, "Share Dashboard URL"))
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, CtColors.Border)
                                    ) {
                                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Share", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    } else {
                        Text(
                            text = if (snap.serviceRunning) {
                                "Connect this phone to Wi-Fi (or turn on Hotspot) to share a local QR dashboard. Telegram bot still works over mobile data (4G/5G)!"
                            } else {
                                "Start the Bot Host above to launch Telegram polling and the local QR dashboard."
                            },
                            fontSize = 13.sp,
                            color = CtColors.Muted
                        )
                    }
                }
            }
        }

        // Active Downloads Section
        if (activeJobs.isNotEmpty()) {
            item {
                Text("Active Downloads", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = CtColors.Text)
            }
            items(activeJobs, key = { it.id }) { job ->
                ActiveJobCard(
                    job = job,
                    onCancel = { ClipTubeApp.instance.downloadEngine.cancelJob(job.id) }
                )
            }
        }

        // Live Console Logs
        item {
            Surface(
                color = CtColors.Card,
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, CtColors.Border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Live Activity Log", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = CtColors.Text)
                        if (logs.isNotEmpty()) {
                            TextButton(onClick = { HostState.clearLogs() }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp), tint = CtColors.Muted)
                                Spacer(Modifier.width(4.dp))
                                Text("Clear", fontSize = 12.sp, color = CtColors.Muted)
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    if (logs.isEmpty()) {
                        Text("No events yet.", fontSize = 12.sp, color = CtColors.Muted)
                    } else {
                        logs.take(18).forEach { entry ->
                            val c = when (entry.level) {
                                LogLevel.OK -> CtColors.Green
                                LogLevel.WARN -> CtColors.Amber
                                LogLevel.ERROR -> CtColors.Error
                                LogLevel.INFO -> CtColors.Muted
                            }
                            Text(
                                text = "${timeFmt.format(Date(entry.timestampMs))} [${entry.tag}] ${entry.message}",
                                fontSize = 11.5.sp,
                                fontFamily = FontFamily.Monospace,
                                color = c,
                                lineHeight = 16.sp,
                                modifier = Modifier.padding(vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusChip(label: String, accent: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(CtColors.CardAlt)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(accent)
        )
        Spacer(Modifier.width(6.dp))
        Text(label, fontSize = 11.5.sp, color = CtColors.Text, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ActiveJobCard(job: DownloadJob, onCancel: () -> Unit) {
    Surface(
        color = CtColors.Card,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, CtColors.Border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        job.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = CtColors.Text
                    )
                    Text(
                        "${job.source.uppercase()} • ${job.formatLabel} • ${job.stage}" +
                            (job.etaStr?.let { " • ETA $it" }.orEmpty()),
                        fontSize = 11.5.sp,
                        color = CtColors.Muted
                    )
                }
                IconButton(onClick = onCancel) {
                    Icon(Icons.Rounded.Close, contentDescription = "Cancel", tint = CtColors.Muted)
                }
            }
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { (job.progress / 100f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(99.dp)),
                color = CtColors.BrandRed,
                trackColor = CtColors.CardAlt
            )
        }
    }
}
