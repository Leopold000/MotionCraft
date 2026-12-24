package com.example.core.zlc

import java.io.ByteArrayOutputStream

/**
 * Lossless Exif/TIFF tag writer used for vendor live-photo markers.
 *
 * The existing TIFF bytes are never moved or rewritten. New ExifIFD / IFD0 tables and
 * oversized values are appended at the end of the original TIFF block and only the
 * IFD0 pointer in the TIFF header is updated. This keeps vendor MakerNotes, thumbnails,
 * orientation and GPS offsets valid.
 */
object ZlcExifUtil {
    const val TYPE_BYTE = 1
    const val TYPE_ASCII = 2
    const val TYPE_SHORT = 3
    const val TYPE_LONG = 4
    const val TYPE_RATIONAL = 5
    const val TYPE_UNDEFINED = 7

    const val TAG_EXIF_IFD = 0x8769
    const val TAG_XIAOMI_MICRO_VIDEO = 0x8897
    const val TAG_USER_COMMENT = 0x9286

    private const val MAX_TIFF_BODY = 65527

    class ExifFormatException(message: String) : Exception(message)

    data class TagSpec(val tag: Int, val type: Int, val value: ByteArray) {
        val count: Int
            get() = value.size / typeSize(type)
    }

    private data class Entry(val type: Int, val count: Long, val raw: ByteArray)

    private data class ParsedIfd(val entries: Map<Int, Entry>, val nextOffset: Long)

    private data class Header(val littleEndian: Boolean, val ifd0Offset: Int)

    fun microVideoTag(): TagSpec = TagSpec(TAG_XIAOMI_MICRO_VIDEO, TYPE_BYTE, byteArrayOf(1))

    fun userCommentTag(text: String): TagSpec {
        val prefix = "ASCII\u0000\u0000\u0000".toByteArray(Charsets.ISO_8859_1)
        return TagSpec(TAG_USER_COMMENT, TYPE_UNDEFINED, prefix + text.toByteArray(Charsets.US_ASCII))
    }

    fun writeTags(
        tiff: ByteArray,
        ifd0Tags: List<TagSpec> = emptyList(),
        exifIfdTags: List<TagSpec> = emptyList(),
    ): ByteArray {
        if (ifd0Tags.isEmpty() && exifIfdTags.isEmpty()) return tiff
        val header = parseHeader(tiff)
        val little = header.littleEndian
        val parsed0 = readIfd(tiff, header.ifd0Offset, little)

        var exifEntries = emptyMap<Int, Entry>()
        var exifNext = 0L
        if (exifIfdTags.isNotEmpty()) {
            val exifPointerEntry = parsed0.entries[TAG_EXIF_IFD]
            if (exifPointerEntry != null) {
                val pointer = decodePointer(tiff, exifPointerEntry, little)
                if (pointer != null && pointer != 0) {
                    val parsedExif = readIfd(tiff, pointer, little)
                    exifEntries = parsedExif.entries
                    exifNext = parsedExif.nextOffset
                }
            }
        }

        val base = tiff.size + (tiff.size % 2)
        val region = ByteArrayOutputStream()
        fun currentOffset(): Int = base + region.size()
        fun align() {
            if (currentOffset() % 2 != 0) region.write(0)
        }
        fun place(payload: ByteArray): Int {
            align()
            val off = currentOffset()
            region.write(payload)
            return off
        }

        val exifValueOffsets = HashMap<Int, Int>()
        for (spec in exifIfdTags) {
            if (spec.value.size > 4) {
                exifValueOffsets[spec.tag] = place(spec.value)
            }
        }

        var newExifOffset = 0
        if (exifIfdTags.isNotEmpty()) {
            align()
            newExifOffset = currentOffset()
            val merged = LinkedHashMap<Int, Entry>()
            merged.putAll(exifEntries)
            for (spec in exifIfdTags) {
                val raw4 = if (spec.value.size <= 4) {
                    pad4(spec.value)
                } else {
                    u32Bytes(exifValueOffsets[spec.tag]!!.toLong(), little)
                }
                merged[spec.tag] = Entry(spec.type, spec.count.toLong(), raw4)
            }
            region.write(serializeIfd(merged, exifNext, little))
        }

        val mergedIfd0 = LinkedHashMap<Int, Entry>()
        mergedIfd0.putAll(parsed0.entries)
        for (spec in ifd0Tags) {
            mergedIfd0[spec.tag] = Entry(spec.type, spec.count.toLong(), ByteArray(4))
        }
        if (exifIfdTags.isNotEmpty()) {
            mergedIfd0[TAG_EXIF_IFD] = Entry(TYPE_LONG, 1L, ByteArray(4))
        }

        align()
        val newIfd0Offset = currentOffset()
        val valuesStart = newIfd0Offset + 2 + 12 * mergedIfd0.size + 4
        var cursor = valuesStart.toLong()
        val pending = ArrayList<Pair<Int, ByteArray>>()
        val finalIfd0 = LinkedHashMap<Int, Entry>()
        val specsByTag = ifd0Tags.associateBy { it.tag }

        for (tag in mergedIfd0.keys.sorted()) {
            val entry = mergedIfd0[tag]!!
            if (tag == TAG_EXIF_IFD && exifIfdTags.isNotEmpty()) {
                finalIfd0[tag] = Entry(TYPE_LONG, 1L, u32Bytes(newExifOffset.toLong(), little))
                continue
            }
            val spec = specsByTag[tag]
            if (spec == null) {
                finalIfd0[tag] = entry
                continue
            }
            if (spec.value.size <= 4) {
                finalIfd0[tag] = Entry(spec.type, spec.count.toLong(), pad4(spec.value))
            } else {
                if (cursor % 2L != 0L) cursor++
                finalIfd0[tag] = Entry(spec.type, spec.count.toLong(), u32Bytes(cursor, little))
                pending.add(cursor.toInt() to spec.value)
                cursor += spec.value.size
            }
        }

        region.write(serializeIfd(finalIfd0, parsed0.nextOffset, little))
        for ((offset, payload) in pending) {
            while (currentOffset() < offset) region.write(0)
            region.write(payload)
        }

        val result = ByteArrayOutputStream(tiff.size + 2 + region.size())
        result.write(tiff)
        if (tiff.size % 2 != 0) result.write(0)
        result.write(region.toByteArray())
        val out = result.toByteArray()
        putU32(out, 4, newIfd0Offset.toLong(), little)
        if (out.size > MAX_TIFF_BODY) {
            throw ExifFormatException("Exif block too large: ${out.size} bytes")
        }
        return out
    }

    fun buildTiff(
        ifd0Tags: List<TagSpec> = emptyList(),
        exifIfdTags: List<TagSpec> = emptyList(),
    ): ByteArray {
        if (ifd0Tags.isEmpty() && exifIfdTags.isEmpty()) {
            return byteArrayOf(0x49, 0x49, 0x2A, 0x00, 0x08, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
        }
        val little = true
        val base = 8
        val region = ByteArrayOutputStream()
        fun currentOffset(): Int = base + region.size()
        fun align() {
            if (currentOffset() % 2 != 0) region.write(0)
        }
        fun place(payload: ByteArray): Int {
            align()
            val off = currentOffset()
            region.write(payload)
            return off
        }

        val exifValueOffsets = HashMap<Int, Int>()
        for (spec in exifIfdTags) {
            if (spec.value.size > 4) {
                exifValueOffsets[spec.tag] = place(spec.value)
            }
        }

        var newExifOffset = 0
        if (exifIfdTags.isNotEmpty()) {
            align()
            newExifOffset = currentOffset()
            val merged = LinkedHashMap<Int, Entry>()
            for (spec in exifIfdTags) {
                val raw4 = if (spec.value.size <= 4) {
                    pad4(spec.value)
                } else {
                    u32Bytes(exifValueOffsets[spec.tag]!!.toLong(), little)
                }
                merged[spec.tag] = Entry(spec.type, spec.count.toLong(), raw4)
            }
            region.write(serializeIfd(merged, 0L, little))
        }

        align()
        val newIfd0Offset = currentOffset()
        val specsByTag = ifd0Tags.associateBy { it.tag }
        val entryCount = specsByTag.size + if (exifIfdTags.isNotEmpty()) 1 else 0
        var cursor = (newIfd0Offset + 2 + 12 * entryCount + 4).toLong()
        val pending = ArrayList<Pair<Int, ByteArray>>()
        val entries = LinkedHashMap<Int, Entry>()
        for (tag in specsByTag.keys.sorted()) {
            val spec = specsByTag[tag]!!
            if (spec.value.size <= 4) {
                entries[tag] = Entry(spec.type, spec.count.toLong(), pad4(spec.value))
            } else {
                if (cursor % 2L != 0L) cursor++
                entries[tag] = Entry(spec.type, spec.count.toLong(), u32Bytes(cursor, little))
                pending.add(cursor.toInt() to spec.value)
                cursor += spec.value.size
            }
        }
        if (exifIfdTags.isNotEmpty()) {
            entries[TAG_EXIF_IFD] = Entry(TYPE_LONG, 1L, u32Bytes(newExifOffset.toLong(), little))
        }
        region.write(serializeIfd(entries, 0L, little))
        for ((offset, payload) in pending) {
            while (currentOffset() < offset) region.write(0)
            region.write(payload)
        }

        val out = ByteArrayOutputStream()
        out.write('I'.code)
        out.write('I'.code)
        out.write(u16Bytes(42, little))
        out.write(u32Bytes(newIfd0Offset.toLong(), little))
        out.write(region.toByteArray())
        val bytes = out.toByteArray()
        if (bytes.size > MAX_TIFF_BODY) {
            throw ExifFormatException("Generated Exif block too large: ${bytes.size} bytes")
        }
        return bytes
    }

    fun hasIfd0ByteTag(tiff: ByteArray, tag: Int, expected: Int): Boolean {
        return try {
            val header = parseHeader(tiff)
            val parsed = readIfd(tiff, header.ifd0Offset, header.littleEndian)
            val entry = parsed.entries[tag] ?: return false
            if (entry.type != TYPE_BYTE || entry.count < 1L) return false
            val value = decodeValue(tiff, entry, header.littleEndian) ?: return false
            value.isNotEmpty() && (value[0].toInt() and 0xFF) == expected
        } catch (_: Exception) {
            false
        }
    }

    fun readUserComment(tiff: ByteArray): ByteArray? {
        return try {
            val header = parseHeader(tiff)
            val little = header.littleEndian
            val ifd0 = readIfd(tiff, header.ifd0Offset, little)
            val exifPointer = ifd0.entries[TAG_EXIF_IFD] ?: return null
            val pointer = decodePointer(tiff, exifPointer, little) ?: return null
            if (pointer == 0) return null
            val exifIfd = readIfd(tiff, pointer, little)
            val entry = exifIfd.entries[TAG_USER_COMMENT] ?: return null
            decodeValue(tiff, entry, little)
        } catch (_: Exception) {
            null
        }
    }

    fun userCommentContains(tiff: ByteArray, text: String): Boolean {
        val raw = readUserComment(tiff) ?: return false
        return String(raw, Charsets.ISO_8859_1).contains(text)
    }

    private fun parseHeader(tiff: ByteArray): Header {
        if (tiff.size < 8) throw ExifFormatException("TIFF data too short")
        val little = when {
            tiff[0] == 'I'.code.toByte() && tiff[1] == 'I'.code.toByte() -> true
            tiff[0] == 'M'.code.toByte() && tiff[1] == 'M'.code.toByte() -> false
            else -> throw ExifFormatException("Invalid TIFF byte order")
        }
        val magic = readU16(tiff, 2, little)
        if (magic != 42) throw ExifFormatException("Invalid TIFF magic: $magic")
        val offsetLong = readU32(tiff, 4, little)
        if (offsetLong > Int.MAX_VALUE) throw ExifFormatException("IFD0 offset out of range")
        return Header(little, offsetLong.toInt())
    }

    private fun readIfd(tiff: ByteArray, offset: Int, little: Boolean): ParsedIfd {
        if (offset < 0 || offset + 2 > tiff.size) throw ExifFormatException("IFD offset out of range: $offset")
        val count = readU16(tiff, offset, little)
        if (count > 4096) throw ExifFormatException("IFD entry count invalid: $count")
        val end = offset.toLong() + 2L + 12L * count + 4L
        if (end > tiff.size) throw ExifFormatException("IFD entries out of range")
        val entries = LinkedHashMap<Int, Entry>()
        for (index in 0 until count) {
            val base = offset + 2 + 12 * index
            val tag = readU16(tiff, base, little)
            val type = readU16(tiff, base + 2, little)
            val itemCount = readU32(tiff, base + 4, little)
            entries[tag] = Entry(type, itemCount, tiff.copyOfRange(base + 8, base + 12))
        }
        val nextOffset = readU32(tiff, end.toInt() - 4, little)
        return ParsedIfd(entries, nextOffset)
    }

    private fun decodePointer(tiff: ByteArray, entry: Entry, little: Boolean): Int? {
        if (entry.count != 1L) return null
        return when (entry.type) {
            TYPE_LONG -> readU32(entry.raw, 0, little).toInt()
            TYPE_SHORT -> readU16(entry.raw, 0, little)
            TYPE_BYTE -> entry.raw[0].toInt() and 0xFF
            else -> {
                val value = decodeValue(tiff, entry, little) ?: return null
                if (value.size == 4) readU32(value, 0, little).toInt()
                else if (value.size == 2) readU16(value, 0, little)
                else if (value.size == 1) value[0].toInt() and 0xFF
                else null
            }
        }
    }

    private fun decodeValue(tiff: ByteArray, entry: Entry, little: Boolean): ByteArray? {
        val sizeLong = typeSize(entry.type).toLong() * entry.count
        if (sizeLong < 0L || sizeLong > Int.MAX_VALUE) return null
        val size = sizeLong.toInt()
        if (size <= 4) return entry.raw.copyOfRange(0, size)
        val offsetLong = readU32(entry.raw, 0, little)
        if (offsetLong > Int.MAX_VALUE) return null
        val offset = offsetLong.toInt()
        if (offset < 0 || offset + size > tiff.size) return null
        return tiff.copyOfRange(offset, offset + size)
    }

    private fun serializeIfd(entries: Map<Int, Entry>, nextOffset: Long, little: Boolean): ByteArray {
        val out = ByteArrayOutputStream(2 + entries.size * 12 + 4)
        out.write(u16Bytes(entries.size, little))
        for (tag in entries.keys.sorted()) {
            val entry = entries[tag]!!
            out.write(u16Bytes(tag, little))
            out.write(u16Bytes(entry.type, little))
            out.write(u32Bytes(entry.count, little))
            out.write(pad4(entry.raw))
        }
        out.write(u32Bytes(nextOffset, little))
        return out.toByteArray()
    }

    private fun typeSize(type: Int): Int = when (type) {
        TYPE_BYTE, TYPE_ASCII, TYPE_UNDEFINED -> 1
        TYPE_SHORT -> 2
        TYPE_LONG -> 4
        TYPE_RATIONAL -> 8
        else -> 1
    }

    private fun pad4(value: ByteArray): ByteArray {
        val out = ByteArray(4)
        val len = minOf(4, value.size)
        value.copyInto(out, 0, 0, len)
        return out
    }

    private fun readU16(data: ByteArray, offset: Int, little: Boolean): Int {
        if (offset < 0 || offset + 2 > data.size) throw ExifFormatException("TIFF read out of range")
        val b0 = data[offset].toInt() and 0xFF
        val b1 = data[offset + 1].toInt() and 0xFF
        return if (little) b0 or (b1 shl 8) else (b0 shl 8) or b1
    }

    private fun readU32(data: ByteArray, offset: Int, little: Boolean): Long {
        if (offset < 0 || offset + 4 > data.size) throw ExifFormatException("TIFF read out of range")
        val d0 = data[offset].toLong() and 0xFF
        val d1 = data[offset + 1].toLong() and 0xFF
        val d2 = data[offset + 2].toLong() and 0xFF
        val d3 = data[offset + 3].toLong() and 0xFF
        return if (little) {
            d0 or (d1 shl 8) or (d2 shl 16) or (d3 shl 24)
        } else {
            (d0 shl 24) or (d1 shl 16) or (d2 shl 8) or d3
        }
    }

    private fun putU32(data: ByteArray, offset: Int, value: Long, little: Boolean) {
        if (offset < 0 || offset + 4 > data.size) return
        val bytes = u32Bytes(value, little)
        bytes.copyInto(data, offset)
    }

    private fun u16Bytes(value: Int, little: Boolean): ByteArray {
        return if (little) {
            byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte())
        } else {
            byteArrayOf(((value shr 8) and 0xFF).toByte(), (value and 0xFF).toByte())
        }
    }

    private fun u32Bytes(value: Long, little: Boolean): ByteArray {
        val b0 = (value and 0xFF).toByte()
        val b1 = ((value shr 8) and 0xFF).toByte()
        val b2 = ((value shr 16) and 0xFF).toByte()
        val b3 = ((value shr 24) and 0xFF).toByte()
        return if (little) byteArrayOf(b0, b1, b2, b3) else byteArrayOf(b3, b2, b1, b0)
    }
}
