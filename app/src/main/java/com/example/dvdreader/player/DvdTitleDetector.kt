package com.example.dvdreader.player

import android.net.Uri
import com.example.dvdreader.fs.DiscFileEntry
import com.example.dvdreader.fs.DiscFileSystem

/**
 * Represents a playable media item on the disc: either a single file
 * (e.g. .mp4, .mkv, .mp3) or a concatenated DVD-Video Title (VTS_XX_1..N.VOB).
 */
data class PlayableDvdMedia(
    val id: String,
    val title: String,
    val subtitle: String,
    val totalSizeBytes: Long,
    val entries: List<DiscFileEntry>,
    val isDvdTitle: Boolean = false
) {
    val uri: Uri
        get() = Uri.parse("dvd://media/$id")
}

object DvdTitleDetector {

    private val vobRegex = Regex("^VTS_(\\d{2})_(\\d)\\.VOB$", RegexOption.IGNORE_CASE)

    /**
     * Scans VIDEO_TS/ (if present) and groups VTS_XX_1.VOB..VTS_XX_9.VOB
     * into seamless playable DVD titles.
     */
    fun detectTitles(fileSystem: DiscFileSystem): List<PlayableDvdMedia> {
        val rootEntries = try {
            fileSystem.listDirectory("/")
        } catch (_: Exception) {
            return emptyList()
        }

        val videoTsDir = rootEntries.firstOrNull {
            it.isDirectory && it.name.equals("VIDEO_TS", ignoreCase = true)
        } ?: return emptyList()

        val vtsEntries = try {
            fileSystem.listDirectory(videoTsDir.path)
        } catch (_: Exception) {
            return emptyList()
        }

        val titleMap = linkedMapOf<Int, MutableList<Pair<Int, DiscFileEntry>>>()
        for (entry in vtsEntries) {
            if (entry.isDirectory) continue
            val match = vobRegex.matchEntire(entry.name) ?: continue
            val titleSet = match.groupValues[1].toIntOrNull() ?: continue
            val partNum = match.groupValues[2].toIntOrNull() ?: continue
            // Part 0 is the menu VOB; parts 1..9 are the actual video title streams
            if (partNum >= 1 && entry.sizeBytes > 0) {
                titleMap.getOrPut(titleSet) { mutableListOf() }.add(partNum to entry)
            }
        }

        return titleMap.entries
            .sortedBy { it.key }
            .map { (titleNum, parts) ->
                val sortedFiles = parts.sortedBy { it.first }.map { it.second }
                val totalBytes = sortedFiles.sumOf { it.sizeBytes }
                val partLabel = if (sortedFiles.size == 1) "1 VOB segment" else "${sortedFiles.size} VOB segments"
                PlayableDvdMedia(
                    id = "title_$titleNum",
                    title = "DVD Title $titleNum",
                    subtitle = "VTS_${titleNum.toString().padStart(2, '0')} • $partLabel",
                    totalSizeBytes = totalBytes,
                    entries = sortedFiles,
                    isDvdTitle = true
                )
            }
    }

    fun fromSingleFile(entry: DiscFileEntry): PlayableDvdMedia {
        return PlayableDvdMedia(
            id = "file_${entry.path.hashCode()}",
            title = entry.name,
            subtitle = entry.path,
            totalSizeBytes = entry.sizeBytes,
            entries = listOf(entry),
            isDvdTitle = false
        )
    }
}
