package com.omniplay.player.model

import android.net.Uri

enum class MediaKind {
    VIDEO,
    AUDIO,
    STREAM
}

enum class SortOption(val label: String) {
    DATE_DESC("Newest"),
    NAME_ASC("Name (A–Z)"),
    DURATION_DESC("Longest"),
    SIZE_DESC("Largest")
}

data class MediaItem(
    val id: String,
    val uriString: String,
    val title: String,
    val kind: MediaKind,
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val dateModifiedSec: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val mimeType: String? = null,
    val folderName: String? = null,
    val artist: String? = null,
    val extension: String = ""
) {
    val uri: Uri get() = Uri.parse(uriString)

    val resolutionLabel: String?
        get() = when {
            height >= 2160 -> "4K"
            height >= 1440 -> "2K"
            height >= 1080 -> "1080p"
            height >= 720 -> "720p"
            height >= 480 -> "480p"
            width > 0 && height > 0 -> "${width}×${height}"
            else -> null
        }

    val formatBadge: String
        get() = extension.uppercase().ifBlank {
            when (kind) {
                MediaKind.STREAM -> "STREAM"
                MediaKind.AUDIO -> "AUDIO"
                MediaKind.VIDEO -> "VIDEO"
            }
        }
}

data class HistoryEntry(
    val uriString: String,
    val title: String,
    val kind: MediaKind,
    val positionMs: Long,
    val durationMs: Long,
    val lastPlayedMs: Long,
    val extension: String = ""
) {
    val progressFraction: Float
        get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
}

data class TrackInfo(
    val id: Int,
    val name: String,
    val isSelected: Boolean
)

enum class DecoderMode(val label: String) {
    HW("HW"),
    HW_PLUS("HW+"),
    SW("SW")
}

enum class AspectMode(val label: String) {
    FIT("Fit"),
    FILL("Fill"),
    RATIO_16_9("16:9"),
    RATIO_4_3("4:3"),
    ORIGINAL("Original")
}
