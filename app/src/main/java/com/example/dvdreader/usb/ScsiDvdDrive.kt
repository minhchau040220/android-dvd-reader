package com.example.dvdreader.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class DriveInquiry(
    val peripheralDeviceType: Int,
    val isOpticalDrive: Boolean,
    val vendor: String,
    val product: String,
    val revision: String
)

data class SenseInfo(
    val senseKey: Int,
    val asc: Int,
    val ascq: Int
) {
    val isNoMedia: Boolean get() = senseKey == 0x02 && asc == 0x3A
    val isBecomingReady: Boolean get() = senseKey == 0x02 && asc == 0x04
    val isUnitAttention: Boolean get() = senseKey == 0x06

    val message: String
        get() = when {
            senseKey == 0x00 -> "OK"
            senseKey == 0x02 && asc == 0x3A && ascq == 0x01 -> "No disc (tray closed)"
            senseKey == 0x02 && asc == 0x3A && ascq == 0x02 -> "No disc (tray open)"
            senseKey == 0x02 && asc == 0x3A -> "No disc in drive"
            senseKey == 0x02 && asc == 0x04 -> "Drive is spinning up / becoming ready..."
            senseKey == 0x03 -> "Medium error (scratched or unreadable disc)"
            senseKey == 0x05 -> "Illegal request / unsupported command"
            senseKey == 0x06 && asc == 0x28 -> "Disc changed — ready to reload"
            senseKey == 0x06 -> "Unit attention (ASC=0x${asc.toString(16)}, ASCQ=0x${ascq.toString(16)})"
            else -> "SCSI sense error (Key=0x${senseKey.toString(16)}, ASC=0x${asc.toString(16)}, ASCQ=0x${ascq.toString(16)})"
        }
}

data class DiscCapacity(
    val sectorCount: Long,
    val sectorSize: Int
) {
    val totalBytes: Long get() = sectorCount * sectorSize
}

/**
 * SCSI/MMC optical drive controller over USB Mass Storage BOT.
 * Supports INQUIRY, TEST UNIT READY, REQUEST SENSE, GET CONFIGURATION,
 * READ CAPACITY(10), READ(10), and START STOP UNIT (eject/close tray).
 */
class ScsiDvdDrive(
    private val transport: UsbBotTransport
) : BlockDevice {

    private var _sectorSize: Int = DEFAULT_DVD_SECTOR_SIZE
    private var _sectorCount: Long = 0L

    override val sectorSize: Int get() = _sectorSize
    override val sectorCount: Long get() = _sectorCount

    @Throws(IOException::class)
    fun inquiry(): DriveInquiry {
        val buf = ByteArray(36)
        val cdb = byteArrayOf(0x12, 0x00, 0x00, 0x00, 36, 0x00)
        val res = transport.executeCommand(cdb, directionIn = true, dataBuffer = buf, dataLength = buf.size)
        if (!res.isSuccess) {
            val sense = requestSense()
            throw IOException("INQUIRY failed: ${sense.message}")
        }
        val devType = buf[0].toInt() and 0x1F
        val vendor = String(buf, 8, 8, Charsets.US_ASCII).trim()
        val product = String(buf, 16, 16, Charsets.US_ASCII).trim()
        val revision = String(buf, 32, 4, Charsets.US_ASCII).trim()
        return DriveInquiry(
            peripheralDeviceType = devType,
            isOpticalDrive = devType == 0x05,
            vendor = vendor.ifEmpty { "Unknown" },
            product = product.ifEmpty { "Optical Drive" },
            revision = revision
        )
    }

    @Throws(IOException::class)
    fun requestSense(): SenseInfo {
        val buf = ByteArray(18)
        val cdb = byteArrayOf(0x03, 0x00, 0x00, 0x00, 18, 0x00)
        transport.executeCommand(cdb, directionIn = true, dataBuffer = buf, dataLength = buf.size)
        return SenseInfo(
            senseKey = buf[2].toInt() and 0x0F,
            asc = buf[12].toInt() and 0xFF,
            ascq = buf[13].toInt() and 0xFF
        )
    }

    /**
     * Checks whether a disc is inserted and ready. Returns null if ready,
     * or SenseInfo describing why it isn't ready.
     */
    @Throws(IOException::class)
    fun testUnitReady(): SenseInfo? {
        val cdb = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
        val res = transport.executeCommand(cdb, directionIn = false)
        if (res.isSuccess) return null
        return requestSense()
    }

    /**
     * Detects the current optical media profile using MMC GET CONFIGURATION (0x46).
     */
    fun getMediaProfileName(): String {
        return try {
            val buf = ByteArray(8)
            val cdb = byteArrayOf(0x46, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 8, 0x00)
            val res = transport.executeCommand(cdb, directionIn = true, dataBuffer = buf, dataLength = buf.size)
            if (!res.isSuccess || res.bytesTransferred < 8) return "Unknown Optical Disc"
            val profile = ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN).getShort(6).toInt() and 0xFFFF
            when (profile) {
                0x0008 -> "CD-ROM"
                0x0009 -> "CD-R"
                0x000A -> "CD-RW"
                0x0010 -> "DVD-ROM"
                0x0011 -> "DVD-R (Sequential)"
                0x0012 -> "DVD-RAM"
                0x0013 -> "DVD-RW (Restricted)"
                0x0014 -> "DVD-RW (Sequential)"
                0x0015 -> "DVD-R Dual Layer"
                0x0016 -> "DVD-R DL Jump"
                0x001A -> "DVD+RW"
                0x001B -> "DVD+R"
                0x002B -> "DVD+R Dual Layer"
                0x0040 -> "BD-ROM"
                0x0041 -> "BD-R"
                0x0043 -> "BD-RE"
                0x0000 -> "No Media"
                else -> "Optical Profile 0x${profile.toString(16).uppercase()}"
            }
        } catch (_: Exception) {
            "Optical Disc"
        }
    }

    @Throws(IOException::class)
    fun readCapacity(): DiscCapacity {
        val buf = ByteArray(8)
        val cdb = byteArrayOf(0x25, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
        val res = transport.executeCommand(cdb, directionIn = true, dataBuffer = buf, dataLength = buf.size)
        if (!res.isSuccess) {
            val sense = requestSense()
            throw IOException("READ CAPACITY failed: ${sense.message}")
        }
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN)
        val lastLba = bb.int.toLong() and 0xFFFFFFFFL
        val blockSize = bb.int
        _sectorCount = if (lastLba > 0) lastLba + 1 else 0L
        _sectorSize = if (blockSize > 0) blockSize else DEFAULT_DVD_SECTOR_SIZE
        return DiscCapacity(_sectorCount, _sectorSize)
    }

    @Throws(IOException::class)
    override fun readSectors(lba: Long, count: Int, buffer: ByteArray, offset: Int): Int {
        if (count <= 0) return 0
        var remaining = count
        var currentLba = lba
        var currentOffset = offset
        var totalBytesRead = 0

        while (remaining > 0) {
            val batch = minOf(remaining, MAX_SECTORS_PER_READ)
            val byteLen = batch * _sectorSize
            val cdb = ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN).apply {
                put(0x28.toByte()) // READ (10)
                put(0x00.toByte())
                putInt(currentLba.toInt())
                put(0x00.toByte())
                putShort(batch.toShort())
                put(0x00.toByte())
            }.array()

            val res = transport.executeCommand(
                cdb = cdb,
                directionIn = true,
                dataBuffer = buffer,
                dataOffset = currentOffset,
                dataLength = byteLen
            )
            if (!res.isSuccess) {
                val sense = requestSense()
                throw IOException("READ(10) failed at LBA $currentLba: ${sense.message}")
            }
            totalBytesRead += res.bytesTransferred
            currentLba += batch
            currentOffset += byteLen
            remaining -= batch
        }
        return totalBytesRead
    }

    @Throws(IOException::class)
    fun eject() {
        // START STOP UNIT: LoEj=1 (bit 1), Start=0 (bit 0) -> 0x02
        val cdb = byteArrayOf(0x1B, 0x00, 0x00, 0x00, 0x02, 0x00)
        val res = transport.executeCommand(cdb, directionIn = false)
        if (!res.isSuccess) {
            val sense = requestSense()
            throw IOException("Eject failed: ${sense.message}")
        }
    }

    @Throws(IOException::class)
    fun closeTray() {
        // START STOP UNIT: LoEj=1 (bit 1), Start=1 (bit 0) -> 0x03
        val cdb = byteArrayOf(0x1B, 0x00, 0x00, 0x00, 0x03, 0x00)
        val res = transport.executeCommand(cdb, directionIn = false)
        if (!res.isSuccess) {
            val sense = requestSense()
            throw IOException("Close tray failed: ${sense.message}")
        }
    }

    override fun close() {
        transport.close()
    }

    companion object {
        const val DEFAULT_DVD_SECTOR_SIZE = 2048
        const val MAX_SECTORS_PER_READ = 32 // 64 KB per READ(10)

        fun open(device: UsbDevice, connection: UsbDeviceConnection): ScsiDvdDrive {
            val (iface, inEp, outEp) = UsbBotTransport.findMassStorageInterface(device)
                ?: throw IOException("No compatible USB Mass Storage (BOT) interface found on ${device.deviceName}")
            val transport = UsbBotTransport(connection, iface, inEp, outEp)
            return ScsiDvdDrive(transport)
        }
    }
}
