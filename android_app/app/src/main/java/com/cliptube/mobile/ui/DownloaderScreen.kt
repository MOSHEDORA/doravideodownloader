package com.cliptube.mobile.ui

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.cliptube.mobile.ClipTubeApp
import com.cliptube.mobile.data.DownloadRequestSpec
import com.cliptube.mobile.data.VideoInfo
import com.cliptube.mobile.engine.UrlUtils
import com.cliptube.mobile.state.HostState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DownloaderScreen(onOpenFiles: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sharedUrl by HostState.sharedUrl.collectAsStateWithLifecycle()
    val jobs by HostState.jobs.collectAsStateWithLifecycle()

    var urlText by remember { mutableStateOf("") }
    var fetching by remember { mutableStateOf(false) }
    var fetchError by remember { mutableStateOf<String?>(null) }
    var videoInfo by remember { mutableStateOf<VideoInfo?>(null) }

    var mode by remember { mutableStateOf("video") }
    var selectedHeight by remember { mutableStateOf<Int?>(null) }
    var audioFormat by remember { mutableStateOf("mp3") }
    var audioBitrate by remember { mutableStateOf("192") }
    var startTime by remember { mutableStateOf("") }
    var endTime by remember { mutableStateOf("") }

    fun fetchUrl(raw: String) {
        val target = raw.trim()
        if (target.isEmpty()) {
            fetchError = "Paste a video or audio URL first."
            return
        }
        fetching = true
        fetchError = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { ClipTubeApp.instance.downloadEngine.fetchVideoInfo(target) }
            }
            fetching = false
            result.onSuccess { info ->
                videoInfo = info
                mode = if (info.isAudioOnly) "audio" else "video"
                selectedHeight = info.resolutions.firstOrNull { it.height <= 1080 }?.height
                    ?: info.resolutions.firstOrNull()?.height
            }.onFailure { e ->
                fetchError = e.message ?: "Failed to fetch media info."
            }
        }
    }

    LaunchedEffect(sharedUrl) {
        val incoming = sharedUrl
        if (!incoming.isNullOrBlank()) {
            urlText = incoming
            HostState.setSharedUrl(null)
            fetchUrl(incoming)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Surface(
                color = CtColors.Card,
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, CtColors.Border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Direct Downloader", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = CtColors.Text)
                    Text(
                        "YouTube, Instagram, Facebook, TikTok, X, Reddit, Vimeo & 1,000+ sites",
                        fontSize = 12.sp,
                        color = CtColors.Muted
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = urlText,
                        onValueChange = { urlText = it },
                        singleLine = true,
                        placeholder = { Text("https://…", color = CtColors.Muted) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors()
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val pasted = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                val found = UrlUtils.URL_REGEX.find(pasted)?.value ?: pasted.trim()
                                if (found.isNotEmpty()) urlText = found
                            },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, CtColors.Border),
                            modifier = Modifier.height(46.dp)
                        ) {
                            Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Paste")
                        }
                        Button(
                            onClick = { fetchUrl(urlText) },
                            enabled = !fetching,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = CtColors.BrandRed),
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp)
                        ) {
                            if (fetching) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Fetching…")
                            } else {
                                Text("Fetch Media", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    fetchError?.let { err ->
                        Spacer(Modifier.height(10.dp))
                        Text(err, color = CtColors.Error, fontSize = 12.5.sp)
                    }
                }
            }
        }

        videoInfo?.let { info ->
            item {
                Surface(
                    color = CtColors.Card,
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, CtColors.Border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        if (info.thumbnail != null) {
                            AsyncImage(
                                model = info.thumbnail,
                                contentDescription = info.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 9f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(CtColors.CardAlt)
                            )
                            Spacer(Modifier.height(12.dp))
                        }
                        Text(info.title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = CtColors.Text)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "${info.platform} • ${info.channel} • ${info.durationStr}",
                            fontSize = 12.sp,
                            color = CtColors.Muted
                        )
                        Spacer(Modifier.height(14.dp))

                        // Mode Toggle
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            FilterChip(
                                selected = mode == "video",
                                onClick = { mode = "video" },
                                enabled = !info.isAudioOnly,
                                label = { Text("Video MP4") },
                                leadingIcon = { Icon(Icons.Rounded.Videocam, null, modifier = Modifier.size(16.dp)) },
                                colors = chipColors()
                            )
                            FilterChip(
                                selected = mode == "audio",
                                onClick = { mode = "audio" },
                                label = { Text("Audio") },
                                leadingIcon = { Icon(Icons.Rounded.Audiotrack, null, modifier = Modifier.size(16.dp)) },
                                colors = chipColors()
                            )
                        }

                        Spacer(Modifier.height(10.dp))

                        if (mode == "video") {
                            Text("Quality", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = CtColors.Muted)
                            Spacer(Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilterChip(
                                    selected = selectedHeight == null,
                                    onClick = { selectedHeight = null },
                                    label = { Text("Best") },
                                    colors = chipColors()
                                )
                                info.resolutions.forEach { res ->
                                    val lbl = res.label + (res.estimatedSizeStr?.let { " (~$it)" }.orEmpty())
                                    FilterChip(
                                        selected = selectedHeight == res.height,
                                        onClick = { selectedHeight = res.height },
                                        label = { Text(lbl) },
                                        colors = chipColors()
                                    )
                                }
                            }
                        } else {
                            Text("Format & Bitrate", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = CtColors.Muted)
                            Spacer(Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                listOf("mp3", "m4a", "wav", "flac", "opus").forEach { fmt ->
                                    FilterChip(
                                        selected = audioFormat == fmt,
                                        onClick = { audioFormat = fmt },
                                        label = { Text(fmt.uppercase()) },
                                        colors = chipColors()
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("320", "256", "192", "128").forEach { br ->
                                    FilterChip(
                                        selected = audioBitrate == br,
                                        onClick = { audioBitrate = br },
                                        label = { Text("${br}k") },
                                        colors = chipColors()
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(12.dp))
                        Text("Optional Clip Range (MM:SS)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = CtColors.Muted)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = startTime,
                                onValueChange = { startTime = it },
                                singleLine = true,
                                label = { Text("Start (00:10)") },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                colors = fieldColors()
                            )
                            OutlinedTextField(
                                value = endTime,
                                onValueChange = { endTime = it },
                                singleLine = true,
                                label = { Text("End (00:45)") },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                colors = fieldColors()
                            )
                        }

                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = {
                                val trim = startTime.isNotBlank() && endTime.isNotBlank()
                                val (sSec, eSec) = if (trim) {
                                    try {
                                        val s = UrlUtils.parseTimestamp(startTime)
                                        val e = UrlUtils.parseTimestamp(endTime)
                                        if (e <= s) throw IllegalArgumentException("End must be after start.")
                                        s to e
                                    } catch (ex: Exception) {
                                        Toast.makeText(context, ex.message ?: "Invalid clip times", Toast.LENGTH_SHORT).show()
                                        return@Button
                                    }
                                } else null to null

                                runCatching {
                                    ClipTubeApp.instance.downloadEngine.startJob(
                                        DownloadRequestSpec(
                                            url = info.url,
                                            title = info.title,
                                            channel = info.channel,
                                            platform = info.platform,
                                            durationSec = info.durationSec,
                                            mode = mode,
                                            height = if (mode == "video") selectedHeight else null,
                                            audioFormat = audioFormat,
                                            audioBitrate = audioBitrate,
                                            trim = trim,
                                            startTimeSec = sSec,
                                            endTimeSec = eSec,
                                            source = "app",
                                            requestedBy = "phone"
                                        )
                                    )
                                }.onSuccess {
                                    Toast.makeText(context, "Download started — watch progress below!", Toast.LENGTH_SHORT).show()
                                }.onFailure { ex ->
                                    Toast.makeText(context, ex.message ?: "Failed to start download", Toast.LENGTH_LONG).show()
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = CtColors.BrandRed)
                        ) {
                            Icon(Icons.Rounded.Download, null)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = if (mode == "audio") "Download ${audioFormat.uppercase()}" else "Download MP4",
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp
                            )
                        }
                    }
                }
            }
        }

        if (jobs.isNotEmpty()) {
            item {
                Text(
                    "Active & Recent Downloads",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = CtColors.Text
                )
            }
            items(jobs.take(5), key = { it.id }) { job ->
                JobCard(
                    job = job,
                    onCancel = { ClipTubeApp.instance.downloadEngine.cancelJob(job.id) },
                    onOpenFiles = onOpenFiles
                )
            }
        }
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = CtColors.BrandRed,
    unfocusedBorderColor = CtColors.Border,
    focusedTextColor = CtColors.Text,
    unfocusedTextColor = CtColors.Text,
    focusedContainerColor = Color(0xFF0C0E12),
    unfocusedContainerColor = Color(0xFF0C0E12),
    cursorColor = CtColors.BrandCoral
)

@Composable
private fun chipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = CtColors.BrandRed,
    selectedLabelColor = Color.White,
    selectedLeadingIconColor = Color.White,
    containerColor = CtColors.CardAlt,
    labelColor = CtColors.Text,
    iconColor = CtColors.Muted
)
