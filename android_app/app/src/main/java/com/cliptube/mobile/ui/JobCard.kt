package com.cliptube.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cliptube.mobile.data.DownloadJob
import com.cliptube.mobile.data.JobStatus

@Composable
fun JobCard(
    job: DownloadJob,
    onCancel: () -> Unit,
    onOpenFiles: (() -> Unit)? = null
) {
    val isActive = job.status in listOf(JobStatus.QUEUED, JobStatus.DOWNLOADING, JobStatus.PROCESSING)
    val borderColor = when (job.status) {
        JobStatus.DONE -> CtColors.Green.copy(alpha = 0.45f)
        JobStatus.ERROR -> CtColors.Error.copy(alpha = 0.55f)
        else -> CtColors.Border
    }

    Surface(
        color = CtColors.Card,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, borderColor),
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
                    val meta = when (job.status) {
                        JobStatus.DONE -> "Saved (${job.fileSizeStr}) • ${job.formatLabel} • ${job.source.uppercase()}"
                        JobStatus.ERROR -> "Failed • ${job.formatLabel} • ${job.source.uppercase()}"
                        JobStatus.CANCELLED -> "Cancelled • ${job.formatLabel}"
                        else -> "${job.source.uppercase()} • ${job.formatLabel} • ${job.progress.toInt()}% • ${job.stage}" +
                            (job.etaStr?.let { " • ETA $it" }.orEmpty())
                    }
                    Text(
                        meta,
                        fontSize = 11.5.sp,
                        color = when (job.status) {
                            JobStatus.DONE -> CtColors.Green
                            JobStatus.ERROR -> CtColors.Error
                            else -> CtColors.Muted
                        }
                    )
                }
                if (isActive) {
                    IconButton(onClick = onCancel) {
                        Icon(Icons.Rounded.Close, contentDescription = "Cancel", tint = CtColors.Muted)
                    }
                } else if (job.status == JobStatus.DONE && onOpenFiles != null) {
                    TextButton(
                        onClick = onOpenFiles,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text("Open Files", fontSize = 12.sp, color = CtColors.BrandCoral, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            if (isActive) {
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
            if (job.status == JobStatus.ERROR && !job.error.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    job.error,
                    fontSize = 11.5.sp,
                    color = CtColors.Error,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
