package com.example.dvdreader.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

/**
 * USB Mass Storage Bulk-Only Transport (BOT) protocol implementation.
 * Handles CBW (Command Block Wrapper), Data IN/OUT, and CSW (Command Status Wrapper)
 * over Android's UsbDeviceConnection without requiring root access.
 */
class UsbBotTransport(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val inEndpoint: UsbEndpoint,
    private val outEndpoint: UsbEndpoint,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS
) : Closeable {

    private val lock = Any()
    private val tagGenerator = AtomicInteger(1)

    init {
        if (!connection.claimInterface(usbInterface, true)) {
            throw IOException("Failed to claim USB mass storage interface.")
        }
    }

    data class CommandResult(
        val status: Int,
        val dataResidue: Int,
        val bytesTransferred: Int
    ) {
        val isSuccess: Boolean get() = status == CSW_STATUS_PASSED
    }

    /**
     * Executes a SCSI command using USB BOT.
     *
     * @param cdb The SCSI Command Descriptor Block (1..16 bytes).
     * @param directionIn True for device-to-host (read), false for host-to-device (write).
     * @param dataBuffer Optional buffer to receive or send payload data.
     * @param dataOffset Offset in dataBuffer.
     * @param dataLength Number of bytes expected to transfer.
     * @param lun Logical Unit Number (normally 0 for USB optical drives).
     */
    @Throws(IOException::class)
    fun executeCommand(
        cdb: ByteArray,
        directionIn: Boolean,
        dataBuffer: ByteArray? = null,
        dataOffset: Int = 0,
        dataLength: Int = 0,
        lun: Int = 0
    ): CommandResult = synchronized(lock) {
        require(cdb.size in 1..16) { "CDB length must be between 1 and 16 bytes" }

        val tag = tagGenerator.getAndIncrement()
        val cbw = ByteBuffer.allocate(CBW_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        cbw.putInt(CBW_SIGNATURE)
        cbw.putInt(tag)
        cbw.putInt(dataLength)
        cbw.put(if (directionIn && dataLength > 0) 0x80.toByte() else 0x00.toByte())
        cbw.put((lun and 0x0F).toByte())
        cbw.put(cdb.size.toByte())
        cbw.put(cdb)
        if (cdb.size < 16) {
            cbw.put(ByteArray(16 - cdb.size))
        }

        val cbwBytes = cbw.array()
        val cbwSent = connection.bulkTransfer(outEndpoint, cbwBytes, cbwBytes.size, timeoutMs)
        if (cbwSent != cbwBytes.size) {
            resetRecovery()
            throw IOException("Failed to send USB BOT CBW (sent=$cbwSent)")
        }

        var totalTransferred = 0
        if (dataLength > 0 && dataBuffer != null) {
            val endpoint = if (directionIn) inEndpoint else outEndpoint
            var remaining = dataLength
            var offset = dataOffset
            while (remaining > 0) {
                val chunk = minOf(remaining, MAX_BULK_CHUNK_BYTES)
                val transferred = connection.bulkTransfer(
                    endpoint,
                    dataBuffer,
                    offset,
                    chunk,
                    timeoutMs
                )
                if (transferred < 0) {
                    // Endpoint may be stalled (e.g. CHECK CONDITION with short data)
                    clearHalt(endpoint)
                    break
                }
                if (transferred == 0) {
                    break
                }
                totalTransferred += transferred
                offset += transferred
                remaining -= transferred
                if (transferred < chunk) {
                    break
                }
            }
        }

        val cswBytes = ByteArray(CSW_SIZE)
        var cswRead = connection.bulkTransfer(inEndpoint, cswBytes, cswBytes.size, timeoutMs)
        if (cswRead < 0) {
            clearHalt(inEndpoint)
            cswRead = connection.bulkTransfer(inEndpoint, cswBytes, cswBytes.size, timeoutMs)
        }
        if (cswRead != CSW_SIZE) {
            resetRecovery()
            throw IOException("Failed to read USB BOT CSW (read=$cswRead)")
        }

        val csw = ByteBuffer.wrap(cswBytes).order(ByteOrder.LITTLE_ENDIAN)
        val sig = csw.int
        val respTag = csw.int
        val residue = csw.int
        val status = csw.get().toInt() and 0xFF

        if (sig != CSW_SIGNATURE || respTag != tag) {
            resetRecovery()
            throw IOException(
                "Invalid CSW header (sig=0x${sig.toString(16)}, expectedTag=$tag, gotTag=$respTag)"
            )
        }

        if (status == CSW_STATUS_PHASE_ERROR) {
            resetRecovery()
            throw IOException("USB BOT phase error reported by drive")
        }

        CommandResult(
            status = status,
            dataResidue = residue,
            bytesTransferred = totalTransferred
        )
    }

    private fun clearHalt(endpoint: UsbEndpoint) {
        connection.controlTransfer(
            0x02, // USB_RECIP_ENDPOINT | Host-to-device
            0x01, // CLEAR_FEATURE
            0x00, // ENDPOINT_HALT
            endpoint.address,
            null,
            0,
            2000
        )
    }

    private fun resetRecovery() {
        // Bulk-Only Mass Storage Reset (0xFF)
        connection.controlTransfer(
            0x21, // Class | Interface | Host-to-device
            0xFF,
            0x00,
            usbInterface.id,
            null,
            0,
            2000
        )
        clearHalt(inEndpoint)
        clearHalt(outEndpoint)
    }

    override fun close() {
        synchronized(lock) {
            try {
                connection.releaseInterface(usbInterface)
            } catch (_: Exception) {
            }
            try {
                connection.close()
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        private const val CBW_SIGNATURE = 0x43425355 // "USBC"
        private const val CSW_SIGNATURE = 0x53425355 // "USBS"
        private const val CBW_SIZE = 31
        private const val CSW_SIZE = 13

        const val CSW_STATUS_PASSED = 0x00
        const val CSW_STATUS_FAILED = 0x01
        const val CSW_STATUS_PHASE_ERROR = 0x02

        private const val DEFAULT_TIMEOUT_MS = 15_000
        private const val MAX_BULK_CHUNK_BYTES = 16 * 1024 // 16 KB safe for Android USB host

        fun findMassStorageInterface(device: UsbDevice): Triple<UsbInterface, UsbEndpoint, UsbEndpoint>? {
            for (i in 0 until device.interfaceCount) {
                val iface = device.getInterface(i)
                val isMassStorage = iface.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE
                val isSupportedSubclass = iface.interfaceSubclass in listOf(2, 5, 6) // MMC, SFF-8070i, SCSI
                val isBotProtocol = iface.interfaceProtocol == 80 // 0x50 Bulk-Only Transport

                if (isMassStorage && isSupportedSubclass && isBotProtocol) {
                    var inEp: UsbEndpoint? = null
                    var outEp: UsbEndpoint? = null
                    for (j in 0 until iface.endpointCount) {
                        val ep = iface.getEndpoint(j)
                        if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                            if (ep.direction == UsbConstants.USB_DIR_IN) {
                                inEp = ep
                            } else {
                                outEp = ep
                            }
                        }
                    }
                    if (inEp != null && outEp != null) {
                        return Triple(iface, inEp, outEp)
                    }
                }
            }
            return null
        }
    }
}
