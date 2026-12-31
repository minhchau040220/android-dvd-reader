package com.example.dvdreader.fs

import com.example.dvdreader.usb.BlockDevice
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Pure Kotlin UDF (ECMA-167 / OSTA UDF) read-only filesystem reader.
 * Supports DVD-Video and modern data DVDs with large (>4 GB) files.
 */
class UdfFileSystem private constructor(
    override val device: BlockDevice,
    private val partitionStartLba: Long,
    private val blockSize: Int,
    private val rootIcbBlock: Long,
    override val volumeInfo: DiscVolumeInfo
) : DiscFileSystem {

    override fun listDirectory(path: String): List<DiscFileEntry> {
        val normalized = normalizePath(path)
        val dirIcb = if (normalized == "/") {
            rootIcbBlock
        } else {
            val entry = findEntryWithIcb(normalized) ?: throw IOException("Directory not found: $path")
            if (!entry.first.isDirectory) throw IOException("Not a directory: $path")
            entry.second
        }
        return readDirectoryByIcb(dirIcb, normalized).map { it.first }
    }

    override fun findEntry(path: String): DiscFileEntry? {
        val normalized = normalizePath(path)
        if (normalized == "/") {
            return DiscFileEntry(
                name = "/",
                path = "/",
                isDirectory = true,
                sizeBytes = 0L,
                extents = emptyList()
            )
        }
        return findEntryWithIcb(normalized)?.first
    }

    private fun findEntryWithIcb(normalized: String): Pair<DiscFileEntry, Long>? {
        val segments = normalized.split('/').filter { it.isNotEmpty() }
        var currentIcb = rootIcbBlock
        var currentPath = "/"
        var lastPair: Pair<DiscFileEntry, Long>? = null

        for (segment in segments) {
            val children = readDirectoryByIcb(currentIcb, currentPath)
            val match = children.firstOrNull { it.first.name.equals(segment, ignoreCase = true) }
                ?: return null
            lastPair = match
            currentIcb = match.second
            currentPath = match.first.path
        }
        return lastPair
    }

    private data class ParsedFileEntry(
        val isDirectory: Boolean,
        val infoLength: Long,
        val extents: List<FileExtent>,
        val embeddedData: ByteArray?,
        val timestamp: String?
    )

    private fun readFileEntryAt(partitionRelativeBlock: Long): ParsedFileEntry {
        val lba = partitionStartLba + partitionRelativeBlock
        val sector = device.readBytes(lba * blockSize, blockSize)
        val bb = ByteBuffer.wrap(sector).order(ByteOrder.LITTLE_ENDIAN)
        val tagId = bb.getShort(0).toInt() and 0xFFFF
        if (tagId != TAG_FILE_ENTRY && tagId != TAG_EXTENDED_FILE_ENTRY) {
            throw IOException("Unexpected UDF tag $tagId at block $partitionRelativeBlock (expected File Entry)")
        }

        // ICB Tag file type is at offset 16 + 11 = 27
        val fileType = sector[27].toInt() and 0xFF
        val flags = bb.getShort(34).toInt() and 0xFFFF
        val adType = flags and 0x07
        val isDir = fileType == 4

        val infoLength = bb.getLong(56)
        val eaOffset: Int
        val lenEa: Int
        val lenAd: Int
        val timeOffset: Int

        if (tagId == TAG_EXTENDED_FILE_ENTRY) {
            timeOffset = 88
            lenEa = bb.getInt(208)
            lenAd = bb.getInt(212)
            eaOffset = 216
        } else {
            timeOffset = 72
            lenEa = bb.getInt(168)
            lenAd = bb.getInt(172)
            eaOffset = 176
        }

        val timestamp = parseUdfTimestamp(sector, timeOffset)
        val adStart = eaOffset + lenEa
        if (adStart + lenAd > sector.size) {
            throw IOException("UDF allocation descriptors exceed sector size")
        }

        val extents = mutableListOf<FileExtent>()
        var embeddedData: ByteArray? = null

        when (adType) {
            AD_TYPE_EMBEDDED -> {
                embeddedData = sector.copyOfRange(adStart, adStart + lenAd)
            }
            AD_TYPE_SHORT -> {
                var pos = adStart
                while (pos + 8 <= adStart + lenAd) {
                    val rawLen = bb.getInt(pos)
                    val len = rawLen and 0x3FFFFFFF
                    val extentType = (rawLen ushr 30) and 0x03
                    val blockPos = bb.getInt(pos + 4).toLong() and 0xFFFFFFFFL
                    if (len == 0) break
                    if (extentType == 0) {
                        extents.add(FileExtent((partitionStartLba + blockPos) * blockSize, len.toLong()))
                    }
                    pos += 8
                }
            }
            AD_TYPE_LONG -> {
                var pos = adStart
                while (pos + 16 <= adStart + lenAd) {
                    val rawLen = bb.getInt(pos)
                    val len = rawLen and 0x3FFFFFFF
                    val extentType = (rawLen ushr 30) and 0x03
                    val blockPos = bb.getInt(pos + 4).toLong() and 0xFFFFFFFFL
                    if (len == 0) break
                    if (extentType == 0) {
                        extents.add(FileExtent((partitionStartLba + blockPos) * blockSize, len.toLong()))
                    }
                    pos += 16
                }
            }
        }

        return ParsedFileEntry(
            isDirectory = isDir,
            infoLength = infoLength,
            extents = extents,
            embeddedData = embeddedData,
            timestamp = timestamp
        )
    }

    private fun readDirectoryByIcb(dirIcbBlock: Long, parentPath: String): List<Pair<DiscFileEntry, Long>> {
        val dirFe = readFileEntryAt(dirIcbBlock)
        val dirBytes = if (dirFe.embeddedData != null) {
            dirFe.embeddedData
        } else {
            val out = ByteArray(dirFe.infoLength.toInt())
            var copied = 0
            for (ext in dirFe.extents) {
                if (copied >= out.size) break
                val take = minOf(ext.lengthBytes.toInt(), out.size - copied)
                val chunk = device.readBytes(ext.byteOffsetOnDisc, take)
                System.arraycopy(chunk, 0, out, copied, chunk.size)
                copied += chunk.size
            }
            out
        }

        val bb = ByteBuffer.wrap(dirBytes).order(ByteOrder.LITTLE_ENDIAN)
        val results = mutableListOf<Pair<DiscFileEntry, Long>>()
        var pos = 0

        while (pos + 38 <= dirBytes.size) {
            val tagId = bb.getShort(pos).toInt() and 0xFFFF
            if (tagId != TAG_FILE_IDENTIFIER_DESCRIPTOR) break

            val fileCharacteristics = dirBytes[pos + 18].toInt() and 0xFF
            val isParent = (fileCharacteristics and 0x08) != 0
            val isDeleted = (fileCharacteristics and 0x04) != 0
            val lenFi = dirBytes[pos + 19].toInt() and 0xFF
            val childIcbBlock = bb.getInt(pos + 24).toLong() and 0xFFFFFFFFL // ICB.location.logicalBlockNum
            val lenIu = bb.getShort(pos + 36).toInt() and 0xFFFF

            val nameStart = pos + 38 + lenIu
            val nameEnd = nameStart + lenFi
            if (nameEnd > dirBytes.size) break

            if (!isParent && !isDeleted && lenFi > 0) {
                val name = decodeOstaCompressedUnicode(dirBytes, nameStart, lenFi)
                if (name.isNotEmpty()) {
                    val childFe = try {
                        readFileEntryAt(childIcbBlock)
                    } catch (_: Exception) {
                        null
                    }
                    if (childFe != null) {
                        val fullPath = if (parentPath == "/") "/$name" else "$parentPath/$name"
                        val entry = DiscFileEntry(
                            name = name,
                            path = fullPath,
                            isDirectory = childFe.isDirectory,
                            sizeBytes = childFe.infoLength,
                            extents = childFe.extents,
                            lastModified = childFe.timestamp,
                            embeddedData = childFe.embeddedData
                        )
                        results.add(entry to childIcbBlock)
                    }
                }
            }

            val fidLen = 38 + lenIu + lenFi
            // Pad to 4-byte boundary
            val paddedLen = (fidLen + 3) and 3.inv()
            pos += paddedLen
        }

        return results.sortedWith(
            compareByDescending<Pair<DiscFileEntry, Long>> { it.first.isDirectory }
                .thenBy { it.first.name.lowercase() }
        )
    }

    private fun normalizePath(path: String): String {
        val trimmed = path.trim()
        if (trimmed.isEmpty() || trimmed == "/") return "/"
        return "/" + trimmed.split('/').filter { it.isNotEmpty() }.joinToString("/")
    }

    companion object {
        private const val TAG_PRIMARY_VOLUME_DESCRIPTOR = 1
        private const val TAG_ANCHOR_VOLUME_DESCRIPTOR = 2
        private const val TAG_PARTITION_DESCRIPTOR = 5
        private const val TAG_LOGICAL_VOLUME_DESCRIPTOR = 6
        private const val TAG_TERMINATING_DESCRIPTOR = 8
        private const val TAG_FILE_SET_DESCRIPTOR = 256
        private const val TAG_FILE_IDENTIFIER_DESCRIPTOR = 257
        private const val TAG_FILE_ENTRY = 261
        private const val TAG_EXTENDED_FILE_ENTRY = 266

        private const val AD_TYPE_SHORT = 0
        private const val AD_TYPE_LONG = 1
        private const val AD_TYPE_EMBEDDED = 3

        fun tryMount(device: BlockDevice): UdfFileSystem? {
            val secSize = device.sectorSize
            if (device.sectorCount <= 260) return null

            // Check AVDP at sector 256
            val avdp = device.readBytes(256L * secSize, secSize)
            val avdpBb = ByteBuffer.wrap(avdp).order(ByteOrder.LITTLE_ENDIAN)
            val avdpTag = avdpBb.getShort(0).toInt() and 0xFFFF
            if (avdpTag != TAG_ANCHOR_VOLUME_DESCRIPTOR) return null

            val mainVdsLen = avdpBb.getInt(16).toLong() and 0xFFFFFFFFL
            val mainVdsLoc = avdpBb.getInt(20).toLong() and 0xFFFFFFFFL
            val vdsSectors = (mainVdsLen / secSize).toInt().coerceIn(1, 64)

            var volumeLabel = "DVD Disc"
            var partitionStart = -1L
            var blockSize = secSize
            var fsdLocationBlock = 0L

            for (i in 0 until vdsSectors) {
                val sec = device.readBytes((mainVdsLoc + i) * secSize, secSize)
                val bb = ByteBuffer.wrap(sec).order(ByteOrder.LITTLE_ENDIAN)
                when (bb.getShort(0).toInt() and 0xFFFF) {
                    TAG_PRIMARY_VOLUME_DESCRIPTOR -> {
                        val raw = decodeDString(sec, 24, 32)
                        if (raw.isNotEmpty()) volumeLabel = raw
                    }
                    TAG_PARTITION_DESCRIPTOR -> {
                        partitionStart = bb.getInt(188).toLong() and 0xFFFFFFFFL
                    }
                    TAG_LOGICAL_VOLUME_DESCRIPTOR -> {
                        val lbs = bb.getInt(212)
                        if (lbs > 0) blockSize = lbs
                        val id = decodeDString(sec, 84, 128)
                        if (id.isNotEmpty()) volumeLabel = id
                        // LogicalVolumeContentsUse is a long_ad at offset 248 (len at 248, loc at 252)
                        fsdLocationBlock = bb.getInt(252).toLong() and 0xFFFFFFFFL
                    }
                    TAG_TERMINATING_DESCRIPTOR -> break
                }
            }

            if (partitionStart < 0) return null

            // Read File Set Descriptor (FSD)
            val fsd = device.readBytes((partitionStart + fsdLocationBlock) * blockSize, blockSize)
            val fsdBb = ByteBuffer.wrap(fsd).order(ByteOrder.LITTLE_ENDIAN)
            if ((fsdBb.getShort(0).toInt() and 0xFFFF) != TAG_FILE_SET_DESCRIPTOR) return null

            // RootDirectoryICB is a long_ad at offset 400 (len at 400, loc at 404)
            val rootIcbBlock = fsdBb.getInt(404).toLong() and 0xFFFFFFFFL

            val baseInfo = DiscVolumeInfo(
                label = volumeLabel,
                fileSystemType = "UDF",
                totalSectors = device.sectorCount,
                sectorSize = blockSize,
                totalBytes = device.totalSizeBytes,
                hasVideoTs = false
            )
            val fs = UdfFileSystem(device, partitionStart, blockSize, rootIcbBlock, baseInfo)
            val hasVideoTs = try {
                fs.listDirectory("/").any { it.isDirectory && it.name.equals("VIDEO_TS", ignoreCase = true) }
            } catch (_: Exception) {
                false
            }
            return if (hasVideoTs) {
                UdfFileSystem(device, partitionStart, blockSize, rootIcbBlock, baseInfo.copy(hasVideoTs = true))
            } else fs
        }

        private fun decodeDString(buf: ByteArray, offset: Int, fieldLen: Int): String {
            if (fieldLen <= 1 || offset + fieldLen > buf.size) return ""
            val actualLen = buf[offset + fieldLen - 1].toInt() and 0xFF
            if (actualLen <= 1 || actualLen > fieldLen) return ""
            return decodeOstaCompressedUnicode(buf, offset, actualLen)
        }

        private fun decodeOstaCompressedUnicode(buf: ByteArray, offset: Int, len: Int): String {
            if (len <= 1) return ""
            val compId = buf[offset].toInt() and 0xFF
            return when (compId) {
                8 -> String(buf, offset + 1, len - 1, Charsets.ISO_8859_1)
                16 -> {
                    val strLen = (len - 1) and 1.inv()
                    String(buf, offset + 1, strLen, Charsets.UTF_16BE)
                }
                else -> String(buf, offset, len, Charsets.ISO_8859_1)
            }.trimEnd('\u0000')
        }

        private fun parseUdfTimestamp(buf: ByteArray, offset: Int): String? {
            if (offset + 12 > buf.size) return null
            val bb = ByteBuffer.wrap(buf, offset, 12).order(ByteOrder.LITTLE_ENDIAN)
            val year = bb.getShort(2).toInt()
            val month = buf[offset + 4].toInt() and 0xFF
            val day = buf[offset + 5].toInt() and 0xFF
            val hour = buf[offset + 6].toInt() and 0xFF
            val minute = buf[offset + 7].toInt() and 0xFF
            return if (year in 1970..2099 && month in 1..12 && day in 1..31) {
                String.format(Locale.US, "%04d-%02d-%02d %02d:%02d", year, month, day, hour, minute)
            } else null
        }
    }
}
