package com.misterdownloadmanager.android.engine

import android.net.Uri
import com.misterdownloadmanager.android.ParsedCaptureRequest
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.StreamKind
import java.util.Locale

data class DuplicateDownloadPrompt(
    val existingItem: DownloadEntity,
    val incomingCapture: ParsedCaptureRequest,
    val completionPercent: Int,
    val downloadedSizeLabel: String,
    val isYtDlpCandidate: Boolean = false,
)

object DuplicateMatchHelper {

    fun findBestIncompleteMatch(
        capture: ParsedCaptureRequest,
        incompleteItems: List<DownloadEntity>,
        nowMs: Long = System.currentTimeMillis(),
    ): DownloadEntity? {
        if (incompleteItems.isEmpty()) return null
        val candidates = incompleteItems.filter { it.status != DownloadStatus.COMPLETED }
        if (candidates.isEmpty()) return null

        val incomingTitle = normalizeTitleForMatch(
            capture.resolvedFileName.substringBeforeLast('.').ifBlank { capture.sanitizedBaseTitle },
        )
        val incomingUrlKey = normalizeUrlStructure(capture.url)

        // 1. Prioritize explicitly flagged "waitingForRefresh" items
        val refreshWaiting = candidates
            .filter { it.waitingForRefresh }
            .sortedByDescending { it.refreshRequestedAtMs }

        for (item in refreshWaiting) {
            if (isTitleOrUrlMatch(item, incomingTitle, incomingUrlKey, capture.streamKind)) {
                return item
            }
        }
        // If user recently flagged exactly one item as "Waiting for Link" (within 15 min) with matching StreamKind,
        // match it even if CDN rotated both domain and obfuscated filename.
        val recentCutoff = nowMs - 15 * 60 * 1000L
        val recentSameKind = refreshWaiting.filter {
            it.refreshRequestedAtMs >= recentCutoff &&
                (it.streamKind == capture.streamKind ||
                    (it.streamKind == StreamKind.HLS_M3U8 && capture.streamKind == StreamKind.HLS_M3U8))
        }
        if (recentSameKind.size == 1) {
            return recentSameKind.first()
        }

        // 2. General incomplete download duplicate check
        return candidates
            .sortedByDescending { it.updatedAtMs }
            .firstOrNull { item ->
                isTitleOrUrlMatch(item, incomingTitle, incomingUrlKey, capture.streamKind)
            }
    }

    private fun isTitleOrUrlMatch(
        item: DownloadEntity,
        incomingTitle: String,
        incomingUrlKey: String,
        incomingKind: StreamKind,
    ): Boolean {
        val existingTitle = normalizeTitleForMatch(
            item.displayTitle.ifBlank { item.fileName.substringBeforeLast('.') },
        )
        if (incomingTitle.isNotBlank() && existingTitle.isNotBlank()) {
            if (existingTitle == incomingTitle) return true
            if (incomingTitle.length >= 10 && existingTitle.length >= 10 &&
                (existingTitle.contains(incomingTitle) || incomingTitle.contains(existingTitle))
            ) {
                return true
            }
            if (item.waitingForRefresh && tokenJaccard(existingTitle, incomingTitle) >= 0.65) {
                return true
            }
        }

        val existingUrlKey = normalizeUrlStructure(item.url)
        if (incomingUrlKey.isNotBlank() && existingUrlKey == incomingUrlKey && item.streamKind == incomingKind) {
            return true
        }
        return false
    }

    internal fun normalizeTitleForMatch(rawTitle: String): String {
        val withoutCounter = rawTitle.replace(Regex("""_\(\d+\)$"""), "")
            .replace(Regex("""\s*\(\d+\)$"""), "")
        return withoutCounter
            .lowercase(Locale.ROOT)
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
            .trim()
    }

    internal fun normalizeUrlStructure(url: String): String {
        if (url.startsWith("magnet:", ignoreCase = true)) {
            val btih = Regex("""xt=urn:btih:([a-zA-Z0-9]+)""", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1)
            return if (!btih.isNullOrBlank()) "magnet:${btih.lowercase(Locale.ROOT)}" else url.lowercase(Locale.ROOT)
        }
        return runCatching {
            val uri = Uri.parse(url)
            val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
            val path = uri.path.orEmpty()
            if (host.isBlank()) url else "$host$path"
        }.getOrDefault(url)
    }

    private fun tokenJaccard(a: String, b: String): Double {
        val sa = a.split(' ').filter { it.length >= 2 }.toSet()
        val sb = b.split(' ').filter { it.length >= 2 }.toSet()
        if (sa.isEmpty() || sb.isEmpty()) return 0.0
        val inter = sa.intersect(sb).size.toDouble()
        val union = sa.union(sb).size.toDouble()
        return inter / union
    }

    fun computeProgressPercent(item: DownloadEntity): Int {
        return when {
            item.status == DownloadStatus.COMPLETED -> 100
            item.streamKind == StreamKind.HLS_M3U8 && item.segmentsTotal > 0 ->
                ((item.segmentsDone * 100L) / item.segmentsTotal).toInt().coerceIn(0, 99)
            item.totalBytes > 0L ->
                ((item.bytesDownloaded * 100L) / item.totalBytes).toInt().coerceIn(0, 99)
            else -> 0
        }
    }
}
