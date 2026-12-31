package com.example.dvdreader.usb

import java.io.Closeable
import java.io.IOException
import kotlin.math.min

/**
 * Abstraction for a random-access block device (e.g. a DVD/CD optical drive
 * over USB Mass Storage or a local .iso image for testing/demo).
 */
interface BlockDevice : Closeable {
    val sectorSize: Int
    val sectorCount: Long
    val totalSizeBytes: Long
        get() = sectorCount * sectorSize

    @Throws(IOException::class)
    fun readSectors(lba: Long, count: Int, buffer: ByteArray, offset: Int = 0): Int

    @Throws(IOException::class)
    fun readBytes(byteOffset: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        if (byteOffset < 0 || byteOffset >= totalSizeBytes) {
            throw IOException("Read offset $byteOffset out of range (size=$totalSizeBytes)")
        }
        val actualLength = min(length.toLong(), totalSizeBytes - byteOffset).toInt()
        val result = ByteArray(actualLength)

        val secSize = sectorSize.toLong()
        val startLba = byteOffset / secSize
        val startIntra = (byteOffset % secSize).toInt()
        val endOffset = byteOffset + actualLength
        val endLba = (endOffset - 1) / secSize
        val totalSectors = (endLba - startLba + 1).toInt()

        val scratch = ByteArray(sectorSize * min(totalSectors, 32))
        var bytesCopied = 0
        var currentLba = startLba
        var sectorsRemaining = totalSectors

        while (sectorsRemaining > 0) {
            val batch = min(sectorsRemaining, 32)
            readSectors(currentLba, batch, scratch, 0)
            val batchBytes = batch * sectorSize

            val copyStart = if (currentLba == startLba) startIntra else 0
            val copyLen = min(batchBytes - copyStart, actualLength - bytesCopied)
            System.arraycopy(scratch, copyStart, result, bytesCopied, copyLen)

            bytesCopied += copyLen
            currentLba += batch
            sectorsRemaining -= batch
        }

        return result
    }
}
