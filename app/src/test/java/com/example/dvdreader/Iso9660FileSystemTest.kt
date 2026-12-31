package com.example.dvdreader

import com.example.dvdreader.fs.DiscFileSystem
import com.example.dvdreader.usb.BlockDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Iso9660FileSystemTest {

    private class MemoryBlockDevice(
        private val data: ByteArray,
        override val sectorSize: Int = 2048
    ) : BlockDevice {
        override val sectorCount: Long get() = (data.size / sectorSize).toLong()

        override fun readSectors(lba: Long, count: Int, buffer: ByteArray, offset: Int): Int {
            val start = (lba * sectorSize).toInt()
            val len = minOf(count * sectorSize, data.size - start)
            if (len <= 0) return 0
            System.arraycopy(data, start, buffer, offset, len)
            return len
        }

        override fun close() {}
    }

    @Test
    fun mountsSyntheticIso9660AndReadsFile() {
        val sectorSize = 2048
        val disc = ByteArray(25 * sectorSize)

        // Sector 16: Primary Volume Descriptor
        val pvdOff = 16 * sectorSize
        disc[pvdOff] = 1
        "CD001".toByteArray(Charsets.US_ASCII).copyInto(disc, pvdOff + 1)
        disc[pvdOff + 6] = 1
        "MY_TEST_DVD".padEnd(32, ' ').toByteArray(Charsets.ISO_8859_1).copyInto(disc, pvdOff + 40)

        // Root directory record inside PVD (offset 156, length 34) -> points to sector 18, size 2048
        writeDirRecord(disc, pvdOff + 156, lba = 18, size = 2048, isDir = true, nameBytes = byteArrayOf(0))

        // Sector 17: Volume Descriptor Set Terminator
        val termOff = 17 * sectorSize
        disc[termOff] = 255.toByte()
        "CD001".toByteArray(Charsets.US_ASCII).copyInto(disc, termOff + 1)
        disc[termOff + 6] = 1

        // Sector 18: Root directory contents
        var dirPtr = 18 * sectorSize
        dirPtr += writeDirRecord(disc, dirPtr, lba = 18, size = 2048, isDir = true, nameBytes = byteArrayOf(0))
        dirPtr += writeDirRecord(disc, dirPtr, lba = 18, size = 2048, isDir = true, nameBytes = byteArrayOf(1))
        val filePayload = "Hello from virtual DVD!".toByteArray(Charsets.UTF_8)
        writeDirRecord(
            disc,
            dirPtr,
            lba = 19,
            size = filePayload.size,
            isDir = false,
            nameBytes = "README.TXT;1".toByteArray(Charsets.ISO_8859_1)
        )

        // Sector 19: File payload
        filePayload.copyInto(disc, 19 * sectorSize)

        val fs = DiscFileSystem.mount(MemoryBlockDevice(disc))
        assertEquals("ISO 9660", fs.volumeInfo.fileSystemType)
        assertEquals("MY_TEST_DVD", fs.volumeInfo.label)

        val root = fs.listDirectory("/")
        assertEquals(1, root.size)
        assertEquals("README.TXT", root[0].name)
        assertTrue(!root[0].isDirectory)

        val content = fs.openInputStream(root[0]).use { it.readBytes().toString(Charsets.UTF_8) }
        assertEquals("Hello from virtual DVD!", content)
    }

    private fun writeDirRecord(
        buf: ByteArray,
        offset: Int,
        lba: Int,
        size: Int,
        isDir: Boolean,
        nameBytes: ByteArray
    ): Int {
        var recLen = 33 + nameBytes.size
        if (recLen % 2 != 0) recLen++
        buf[offset] = recLen.toByte()
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(offset + 2, lba)
        bb.putInt(offset + 10, size)
        buf[offset + 25] = if (isDir) 0x02 else 0x00
        buf[offset + 32] = nameBytes.size.toByte()
        nameBytes.copyInto(buf, offset + 33)
        return recLen
    }
}
