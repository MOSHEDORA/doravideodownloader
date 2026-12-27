package com.cliptube.mobile.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cliptube.mobile.ClipTubeApp
import com.cliptube.mobile.data.HistoryItem
import com.cliptube.mobile.state.HostState
import java.io.File
import java.util.Locale

@Composable
fun FilesScreen() {
    val context = LocalContext.current
    val history by HostState.history.collectAsStateWithLifecycle()

    if (history.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                Text("No downloads yet", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = CtColors.Text)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Files downloaded via Telegram, the Remote Dashboard, or the Download tab appear here and in Downloads/D-Downloader.",
                    fontSize = 13.sp,
                    color = CtColors.Muted
                )
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(history, key = { it.id + it.filename }) { item ->
            FileRow(
                item = item,
                onOpen = {
                    val f = File(item.filePath)
                    if (!f.isFile) {
                        Toast.makeText(context, "File not found.", Toast.LENGTH_SHORT).show()
                        return@FileRow
                    }
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mimeFor(f))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { context.startActivity(intent) }
                        .onFailure { Toast.makeText(context, "No app available to open this file.", Toast.LENGTH_SHORT).show() }
                },
                onShare = {
                    val f = File(item.filePath)
                    if (!f.isFile) return@FileRow
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = mimeFor(f)
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, "Share ${item.title}"))
                },
                onDelete = {
                    ClipTubeApp.instance.downloadEngine.deleteHistoryItem(item.filename)
                    Toast.makeText(context, "Deleted", Toast.LENGTH_SHORT).show()
                }
            )
        }
    }
}

@Composable
private fun FileRow(
    item: HistoryItem,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        color = CtColors.Card,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, CtColors.Border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(CtColors.CardAlt),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (item.mode == "audio") Icons.Rounded.Audiotrack else Icons.Rounded.Videocam,
                    contentDescription = null,
                    tint = CtColors.BrandCoral
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    item.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    color = CtColors.Text
                )
                Text(
                    "${item.formatLabel} • ${item.rangeLabel} • ${item.fileSizeStr} • ${item.source.uppercase()}",
                    fontSize = 11.5.sp,
                    color = CtColors.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onOpen) {
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Open", tint = CtColors.Text, modifier = Modifier.size(19.dp))
            }
            IconButton(onClick = onShare) {
                Icon(Icons.Rounded.Share, contentDescription = "Share", tint = CtColors.Text, modifier = Modifier.size(19.dp))
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = CtColors.Muted, modifier = Modifier.size(19.dp))
            }
        }
    }
}

private fun mimeFor(file: File): String = when (file.extension.lowercase(Locale.US)) {
    "mp3" -> "audio/mpeg"
    "m4a" -> "audio/mp4"
    "wav" -> "audio/wav"
    "flac" -> "audio/flac"
    "opus" -> "audio/ogg"
    "webm" -> "video/webm"
    "mkv" -> "video/x-matroska"
    else -> "video/mp4"
}
