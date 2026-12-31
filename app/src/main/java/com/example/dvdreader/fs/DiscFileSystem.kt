package com.example.dvdreader.fs

import com.example.dvdreader.usb.BlockDevice
import java.io.IOException
import java.io.InputStream
import kotlin.math.min

data class FileExtent(
    val byteOffsetOnDisc: Long,
    val lengthBytes: Long
)

data class DiscFileEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val extents: List<FileExtent>,
    val lastModified: String? = null,
    val embeddedData: ByteArray? = null
) {
    val extension: String
        get() = if (isDirectory) "" else name.substringAfterLast('.', "").lowercase()

    val isVideoFile: Boolean
        get() = extension in setOf("vob", "mp4", "mkv", "avi", "m4v", "mov", "mpeg", "mpg", "m2ts", "ts", "webm")

    val isAudioFile: Boolean
        get() = extension in setOf("mp3", "flac", "wav", "aac", "ogg", "m4a", "ac3", "dts")

    val isPlayableMedia: Boolean
        get() = isVideoFile || isAudioFile

    val isDvdControlFile: Boolean
        get() = extension in setOf("ifo", "bup")

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DiscFileEntry) return false
        return path == other.path && isDirectory == other.isDirectory && sizeBytes == other.sizeBytes
    }

    override fun hashCode(): Int = path.hashCode() * 31 + isDirectory.hashCode()
}

data class DiscVolumeInfo(
    val label: String,
    val fileSystemType: String,
    val totalSectors: Long,
    val sectorSize: Int,
    val totalBytes: Long,
    val hasVideoTs: Boolean = false,
    val publisher: String? = null,
    val application: String? = null
)

/**
 * Common read-only filesystem interface for optical discs (ISO 9660 / Joliet / UDF).
 */
interface DiscFileSystem {
    val volumeInfo: DiscVolumeInfo
    val device: BlockDevice

    @Throws(IOException::class)
    fun listDirectory(path: String): List<DiscFileEntry>

    @Throws(IOException::class)
    fun findEntry(path: String): DiscFileEntry?

    @Throws(IOException::class)
    fun readFileRange(
        entry: DiscFileEntry,
        fileOffset: Long,
        buffer: ByteArray,
        bufferOffset: Int = 0,
        length: Int = buffer.size - bufferOffset
    ): Int {
        if (fileOffset >= entry.sizeBytes || length <= 0) return -1
        val readable = min(length.toLong(), entry.sizeBytes - fileOffset).toInt()

        entry.embeddedData?.let { embedded ->
            val srcPos = fileOffset.toInt()
            if (srcPos >= embedded.size) return -1
            val toCopy = min(readable, embedded.size - srcPos)
            System.arraycopy(embedded, srcPos, buffer, bufferOffset, toCopy)
            return toCopy
        }

        var remaining = readable
        var currentFilePos = fileOffset
        var destPos = bufferOffset
        var totalRead = 0
        var extentStartFilePos = 0L

        for (extent in entry.extents) {
            val extentEndFilePos = extentStartFilePos + extent.lengthBytes
            if (currentFilePos < extentEndFilePos && remaining > 0) {
                val offsetInExtent = currentFilePos - extentStartFilePos
                val availInExtent = extent.lengthBytes - offsetInExtent
                val chunkLen = min(remaining.toLong(), availInExtent).toInt()

                val bytes = device.readBytes(extent.byteOffsetOnDisc + offsetInExtent, chunkLen)
                System.arraycopy(bytes, 0, buffer, destPos, bytes.size)

                totalRead += bytes.size
                currentFilePos += bytes.size
                destPos += bytes.size
                remaining -= bytes.size

                if (bytes.size < chunkLen) break
            }
            extentStartFilePos = extentEndFilePos
            if (remaining <= 0) break
        }

        return if (totalRead == 0) -1 else totalRead
    }

    fun openInputStream(entry: DiscFileEntry): InputStream {
        return object : InputStream() {
            private var position = 0L

            override fun read(): Int {
                val single = ByteArray(1)
                val n = read(single, 0, 1)
                return if (n <= 0) -1 else single[0].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val n = readFileRange(entry, position, b, off, len)
                if (n > 0) position += n
                return n
            }

            override fun skip(n: Long): Long {
                if (n <= 0) return 0
                val skipped = min(n, entry.sizeBytes - position)
                position += skipped
                return skipped
            }

            override fun available(): Int {
                return min(Int.MAX_VALUE.toLong(), entry.sizeBytes - position).toInt()
            }
        }
    }

    companion object {
        /**
         * Mounts an optical disc BlockDevice by trying UDF first (preferred for DVD-Video
         * and large files), falling back to ISO 9660 / Joliet.
         */
        @Throws(IOException::class)
        fun mount(device: BlockDevice): DiscFileSystem {
            val udf = try {
                UdfFileSystem.tryMount(device)
            } catch (_: Exception) {
                null
            }
            if (udf != null) return udf

            val iso = try {
                Iso9660FileSystem.tryMount(device)
            } catch (_: Exception) {
                null
            }
            if (iso != null) return iso

            throw IOException("Unsupported or unreadable disc filesystem (expected ISO 9660, Joliet, or UDF).")
        }
    }
}
