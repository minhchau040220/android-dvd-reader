package com.example.dvdreader.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.example.dvdreader.fs.DiscFileEntry
import com.example.dvdreader.fs.DiscFileSystem
import java.io.IOException
import kotlin.math.min

/**
 * Custom Media3 DataSource that streams one or more contiguous/concatenated
 * DiscFileEntry objects directly from an external USB DVD drive (or local ISO)
 * with seek support and read-ahead buffering.
 */
@OptIn(UnstableApi::class)
class DiscDataSource(
    private val fileSystem: DiscFileSystem,
    private val entryResolver: (Uri) -> List<DiscFileEntry>
) : BaseDataSource(/* isNetwork = */ false) {

    private var currentUri: Uri? = null
    private var entries: List<DiscFileEntry> = emptyList()
    private var totalLength: Long = 0L
    private var currentPos: Long = 0L
    private var bytesRemaining: Long = 0L
    private var opened: Boolean = false

    // 128 KB read-ahead buffer to minimize USB BOT round-trips
    private val cache = ByteArray(CACHE_SIZE)
    private var cacheStartPos: Long = -1L
    private var cacheValidBytes: Int = 0

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val uri = dataSpec.uri
        currentUri = uri

        entries = entryResolver(uri)
        if (entries.isEmpty()) {
            throw IOException("DVD media not found for URI: $uri")
        }
        totalLength = entries.sumOf { it.sizeBytes }

        val startPos = dataSpec.position
        if (startPos > totalLength) {
            throw IOException("Seek position $startPos exceeds media size $totalLength")
        }
        currentPos = startPos
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            min(dataSpec.length, totalLength - startPos)
        } else {
            totalLength - startPos
        }

        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val toRead = min(length.toLong(), bytesRemaining).toInt()

        // Serve from read-ahead cache if possible
        if (currentPos < cacheStartPos || currentPos >= cacheStartPos + cacheValidBytes) {
            refillCache(currentPos)
            if (cacheValidBytes <= 0) {
                return C.RESULT_END_OF_INPUT
            }
        }

        val cacheOffset = (currentPos - cacheStartPos).toInt()
        val available = cacheValidBytes - cacheOffset
        val copied = min(toRead, available)
        System.arraycopy(cache, cacheOffset, buffer, offset, copied)

        currentPos += copied
        bytesRemaining -= copied
        bytesTransferred(copied)
        return copied
    }

    private fun refillCache(targetPos: Long) {
        cacheStartPos = targetPos
        cacheValidBytes = 0

        var remaining = CACHE_SIZE
        var pos = targetPos
        var destOff = 0

        while (remaining > 0 && pos < totalLength) {
            val (entry, offsetInEntry) = locateEntry(pos) ?: break
            val read = fileSystem.readFileRange(entry, offsetInEntry, cache, destOff, remaining)
            if (read <= 0) break
            cacheValidBytes += read
            destOff += read
            remaining -= read
            pos += read
        }
    }

    private fun locateEntry(globalPos: Long): Pair<DiscFileEntry, Long>? {
        var acc = 0L
        for (entry in entries) {
            val end = acc + entry.sizeBytes
            if (globalPos < end) {
                return entry to (globalPos - acc)
            }
            acc = end
        }
        return null
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        currentUri = null
        entries = emptyList()
        cacheStartPos = -1L
        cacheValidBytes = 0
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    class Factory(
        private val fileSystem: DiscFileSystem,
        private val entryResolver: (Uri) -> List<DiscFileEntry>
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = DiscDataSource(fileSystem, entryResolver)
    }

    companion object {
        private const val CACHE_SIZE = 128 * 1024 // 128 KB
    }
}
