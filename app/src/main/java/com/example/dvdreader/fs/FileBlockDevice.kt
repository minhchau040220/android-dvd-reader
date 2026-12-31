package com.example.dvdreader.fs

import com.example.dvdreader.usb.BlockDevice
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.min

/**
 * A BlockDevice backed by a local .iso image file.
 * Allows opening previously ripped DVDs directly in the app's browser and player.
 */
class FileBlockDevice(
    private val file: File,
    override val sectorSize: Int = 2048
) : BlockDevice {

    private val raf = RandomAccessFile(file, "r")
    private val fileLength = raf.length()
    private val lock = Any()

    override val sectorCount: Long
        get() = (fileLength + sectorSize - 1) / sectorSize

    @Throws(IOException::class)
    override fun readSectors(lba: Long, count: Int, buffer: ByteArray, offset: Int): Int = synchronized(lock) {
        val bytePos = lba * sectorSize
        if (bytePos >= fileLength) return 0
        val requested = count * sectorSize
        val toRead = min(requested.toLong(), fileLength - bytePos).toInt()
        raf.seek(bytePos)
        var total = 0
        while (total < toRead) {
            val n = raf.read(buffer, offset + total, toRead - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    override fun close() {
        synchronized(lock) {
            raf.close()
        }
    }
}
