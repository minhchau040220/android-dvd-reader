package com.example.dvdreader.fs

import com.example.dvdreader.usb.BlockDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.OutputStream
import kotlin.math.min

/**
 * Background I/O helpers for copying individual files off the disc
 * or dumping/ripping the full optical disc to an .iso image file.
 */
object DiscOperations {

    private const val COPY_BUFFER_BYTES = 64 * 1024 // 64 KB
    private const val ISO_SECTORS_PER_BATCH = 32    // 64 KB for 2048-byte sectors

    suspend fun copyFile(
        fileSystem: DiscFileSystem,
        entry: DiscFileEntry,
        outputStream: OutputStream,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ) = withContext(Dispatchers.IO) {
        val total = entry.sizeBytes
        var copied = 0L
        val buffer = ByteArray(COPY_BUFFER_BYTES)

        fileSystem.openInputStream(entry).use { input ->
            outputStream.use { out ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    copied += read
                    onProgress(copied, total)
                }
                out.flush()
            }
        }
    }

    suspend fun exportToIso(
        device: BlockDevice,
        outputStream: OutputStream,
        onProgress: (bytesWritten: Long, totalBytes: Long) -> Unit
    ) = withContext(Dispatchers.IO) {
        val sectorSize = device.sectorSize
        val totalSectors = device.sectorCount
        val totalBytes = totalSectors * sectorSize
        if (totalSectors <= 0) {
            throw IOException("Disc reports 0 sectors.")
        }

        val buffer = ByteArray(sectorSize * ISO_SECTORS_PER_BATCH)
        var currentLba = 0L
        var bytesWritten = 0L

        outputStream.use { out ->
            while (currentLba < totalSectors) {
                currentCoroutineContext().ensureActive()
                val batch = min(ISO_SECTORS_PER_BATCH.toLong(), totalSectors - currentLba).toInt()
                val read = device.readSectors(currentLba, batch, buffer, 0)
                if (read <= 0) break
                out.write(buffer, 0, read)
                bytesWritten += read
                currentLba += batch
                onProgress(bytesWritten, totalBytes)
            }
            out.flush()
        }
    }
}
