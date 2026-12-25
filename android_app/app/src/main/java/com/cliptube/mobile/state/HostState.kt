package com.cliptube.mobile.state

import com.cliptube.mobile.data.DownloadJob
import com.cliptube.mobile.data.HistoryItem
import com.cliptube.mobile.data.HostSnapshot
import com.cliptube.mobile.data.LogEntry
import com.cliptube.mobile.data.LogLevel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Process-wide reactive state shared between the Foreground Service, Engines, LAN Server, and Compose UI. */
object HostState {
    private const val MAX_LOGS = 150

    private val _snapshot = MutableStateFlow(HostSnapshot())
    val snapshot: StateFlow<HostSnapshot> = _snapshot.asStateFlow()

    private val _jobs = MutableStateFlow<List<DownloadJob>>(emptyList())
    val jobs: StateFlow<List<DownloadJob>> = _jobs.asStateFlow()

    private val _history = MutableStateFlow<List<HistoryItem>>(emptyList())
    val history: StateFlow<List<HistoryItem>> = _history.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val _sharedUrl = MutableStateFlow<String?>(null)
    val sharedUrl: StateFlow<String?> = _sharedUrl.asStateFlow()

    fun updateSnapshot(transform: (HostSnapshot) -> HostSnapshot) {
        _snapshot.update(transform)
    }

    fun setJobs(list: List<DownloadJob>) {
        _jobs.value = list
    }

    fun setHistory(list: List<HistoryItem>) {
        _history.value = list
    }

    fun setSharedUrl(url: String?) {
        _sharedUrl.value = url
    }

    fun log(tag: String, message: String, level: LogLevel = LogLevel.INFO) {
        val entry = LogEntry(tag = tag, message = message, level = level)
        _logs.update { current ->
            (listOf(entry) + current).take(MAX_LOGS)
        }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }
}
