package com.example.dvdreader.fs

import com.example.dvdreader.usb.BlockDevice
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.util.Locale

/**
 * Pure Kotlin ISO 9660 + Joliet (UTF-16BE) read-only filesystem parser.
 */
class Iso9660FileSystem private constructor(
    override val device: BlockDevice,
    private val rootExtentLba: Long,
    private val rootExtentSize: Long,
    private val useJoliet: Boolean,
    override val volumeInfo: DiscVolumeInfo
) : DiscFileSystem {

    private data class RawRecord(
        val name: String,
        val isDirectory: Boolean,
        val lba: Long,
        val size: Long,
        val hasMoreExtents: Boolean,
        val timestamp: String?
    )

    override fun listDirectory(path: String): List<DiscFileEntry> {
        val normalized = normalizePath(path)
        if (normalized == "/") {
            return readDirectoryAt(rootExtentLba, rootExtentSize, "/")
        }
        val entry = findEntry(normalized) ?: throw IOException("Directory not found: $path")
        if (!entry.isDirectory) throw IOException("Not a directory: $path")
        val firstExtent = entry.extents.firstOrNull() ?: return emptyList()
        val lba = firstExtent.byteOffsetOnDisc / device.sectorSize
        return readDirectoryAt(lba, entry.sizeBytes, normalized)
    }

    override fun findEntry(path: String): DiscFileEntry? {
        val normalized = normalizePath(path)
        if (normalized == "/") {
            return DiscFileEntry(
                name = "/",
                path = "/",
                isDirectory = true,
                sizeBytes = rootExtentSize,
                extents = listOf(FileExtent(rootExtentLba * device.sectorSize, rootExtentSize))
            )
        }
        val segments = normalized.split('/').filter { it.isNotEmpty() }
        var currentPath = "/"
        var currentEntry: DiscFileEntry? = null
        for (segment in segments) {
            val children = listDirectory(currentPath)
            val match = children.firstOrNull { it.name.equals(segment, ignoreCase = true) }
                ?: return null
            currentEntry = match
            currentPath = match.path
        }
        return currentEntry
    }

    private fun readDirectoryAt(lba: Long, sizeBytes: Long, parentPath: String): List<DiscFileEntry> {
        val rawBytes = device.readBytes(lba * device.sectorSize, sizeBytes.toInt())
        val rawRecords = mutableListOf<RawRecord>()

        var offset = 0
        while (offset < rawBytes.size) {
            val recordLen = rawBytes[offset].toInt() and 0xFF
            if (recordLen == 0) {
                // Skip padding to the next sector boundary
                val nextSector = ((offset / device.sectorSize) + 1) * device.sectorSize
                offset = nextSector
                continue
            }
            if (offset + recordLen > rawBytes.size || recordLen < 34) {
                break
            }

            val extentLba = readUint32LE(rawBytes, offset + 2)
            val dataLen = readUint32LE(rawBytes, offset + 10)
            val flags = rawBytes[offset + 25].toInt() and 0xFF
            val isDir = (flags and 0x02) != 0
            val multiExtent = (flags and 0x80) != 0
            val nameLen = rawBytes[offset + 32].toInt() and 0xFF

            val year = 1900 + (rawBytes[offset + 18].toInt() and 0xFF)
            val month = rawBytes[offset + 19].toInt() and 0xFF
            val day = rawBytes[offset + 20].toInt() and 0xFF
            val hour = rawBytes[offset + 21].toInt() and 0xFF
            val minute = rawBytes[offset + 22].toInt() and 0xFF
            val timestamp = if (year in 1970..2099 && month in 1..12 && day in 1..31) {
                String.format(Locale.US, "%04d-%02d-%02d %02d:%02d", year, month, day, hour, minute)
            } else null

            val nameBytesEnd = minOf(offset + 33 + nameLen, offset + recordLen)
            val isSpecialDot = nameLen == 1 && (rawBytes[offset + 33] == 0.toByte() || rawBytes[offset + 33] == 1.toByte())
            if (!isSpecialDot) {
                val rawName = decodeFileName(rawBytes, offset + 33, nameBytesEnd - (offset + 33))
                val cleanName = if (!isDir) rawName.substringBefore(';') else rawName
                if (cleanName.isNotEmpty()) {
                    rawRecords.add(
                        RawRecord(
                            name = cleanName,
                            isDirectory = isDir,
                            lba = extentLba,
                            size = dataLen,
                            hasMoreExtents = multiExtent,
                            timestamp = timestamp
                        )
                    )
                }
            }
            offset += recordLen
        }

        // Group multi-extent files
        val entries = mutableListOf<DiscFileEntry>()
        var i = 0
        while (i < rawRecords.size) {
            val first = rawRecords[i]
            val extents = mutableListOf(FileExtent(first.lba * device.sectorSize, first.size))
            var totalSize = first.size
            var hasMore = first.hasMoreExtents
            while (hasMore && i + 1 < rawRecords.size && rawRecords[i + 1].name == first.name) {
                i++
                val next = rawRecords[i]
                extents.add(FileExtent(next.lba * device.sectorSize, next.size))
                totalSize += next.size
                hasMore = next.hasMoreExtents
            }
            val fullPath = if (parentPath == "/") "/${first.name}" else "$parentPath/${first.name}"
            entries.add(
                DiscFileEntry(
                    name = first.name,
                    path = fullPath,
                    isDirectory = first.isDirectory,
                    sizeBytes = totalSize,
                    extents = extents,
                    lastModified = first.timestamp
                )
            )
            i++
        }

        return entries.sortedWith(compareByDescending<DiscFileEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    private fun decodeFileName(buf: ByteArray, offset: Int, len: Int): String {
        if (len <= 0) return ""
        return if (useJoliet) {
            String(buf, offset, len, Charsets.UTF_16BE).trimEnd('\u0000')
        } else {
            String(buf, offset, len, Charsets.ISO_8859_1).trimEnd('\u0000')
        }
    }

    private fun normalizePath(path: String): String {
        val trimmed = path.trim()
        if (trimmed.isEmpty() || trimmed == "/") return "/"
        return "/" + trimmed.split('/').filter { it.isNotEmpty() }.joinToString("/")
    }

    companion object {
        private val UTF16BE: Charset = Charsets.UTF_16BE

        fun tryMount(device: BlockDevice): Iso9660FileSystem? {
            if (device.totalSizeBytes < 17L * device.sectorSize) return null

            var pvd: ByteArray? = null
            var svdJoliet: ByteArray? = null

            // Scan volume descriptors starting at sector 16
            for (sector in 16..48) {
                val vd = device.readBytes(sector.toLong() * device.sectorSize, 2048)
                if (vd.size < 2048) break
                val ident = String(vd, 1, 5, Charsets.US_ASCII)
                if (ident != "CD001") break

                when (vd[0].toInt() and 0xFF) {
                    1 -> pvd = vd // Primary Volume Descriptor
                    2 -> {
                        // Supplementary Volume Descriptor — check for Joliet escape sequences
                        val esc0 = vd[88].toInt() and 0xFF
                        val esc1 = vd[89].toInt() and 0xFF
                        val esc2 = vd[90].toInt() and 0xFF
                        val isJoliet = esc0 == 0x25 && esc1 == 0x2F && esc2 in listOf(0x40, 0x43, 0x45)
                        if (isJoliet) svdJoliet = vd
                    }
                    255 -> break // Volume Descriptor Set Terminator
                }
            }

            val chosen = svdJoliet ?: pvd ?: return null
            val useJoliet = svdJoliet != null

            val rootOffset = 156
            val rootLba = readUint32LE(chosen, rootOffset + 2)
            val rootSize = readUint32LE(chosen, rootOffset + 10)
            val label = if (useJoliet) {
                String(chosen, 40, 32, UTF16BE).trimEnd(' ', '\u0000')
            } else {
                String(chosen, 40, 32, Charsets.ISO_8859_1).trimEnd(' ', '\u0000')
            }.ifEmpty { "DVD Disc" }

            val publisher = String(chosen, 318, 128, if (useJoliet) UTF16BE else Charsets.ISO_8859_1)
                .trimEnd(' ', '\u0000').ifEmpty { null }
            val app = String(chosen, 574, 128, if (useJoliet) UTF16BE else Charsets.ISO_8859_1)
                .trimEnd(' ', '\u0000').ifEmpty { null }

            val fsType = if (useJoliet) "ISO 9660 + Joliet" else "ISO 9660"
            val tempInfo = DiscVolumeInfo(
                label = label,
                fileSystemType = fsType,
                totalSectors = device.sectorCount,
                sectorSize = device.sectorSize,
                totalBytes = device.totalSizeBytes,
                hasVideoTs = false,
                publisher = publisher,
                application = app
            )
            val fs = Iso9660FileSystem(device, rootLba, rootSize, useJoliet, tempInfo)
            val hasVideoTs = try {
                fs.listDirectory("/").any { it.isDirectory && it.name.equals("VIDEO_TS", ignoreCase = true) }
            } catch (_: Exception) {
                false
            }
            return if (hasVideoTs) {
                Iso9660FileSystem(device, rootLba, rootSize, useJoliet, tempInfo.copy(hasVideoTs = true))
            } else fs
        }

        private fun readUint32LE(buf: ByteArray, offset: Int): Long {
            return ByteBuffer.wrap(buf, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
        }
    }
}
