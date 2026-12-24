package com.example.core.protocol

import android.util.Log
import com.example.core.zlc.ZlcBinaryUtils
import com.example.core.zlc.ZlcExifUtil
import com.example.core.zlc.ZlcGooglePlugin
import com.example.core.zlc.ZlcJpegUtil
import com.example.core.zlc.ZlcMp4Util
import com.example.core.zlc.ZlcSamsungPlugin
import com.example.core.zlc.ZlcSamsungSef
import com.example.core.zlc.ZlcVivoSinglePlugin
import java.io.ByteArrayOutputStream
import java.io.File

object LivePhotoProtocolPacker {
    private const val TAG = "ProtocolPacker"
    private const val OPPO_USER_COMMENT = "Oplus_8388608"
    private const val XMP_PACKET_BEGIN =
        "<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>"
    private const val XMP_PACKET_END = "<?xpacket end=\"w\"?>"

    /**
     * OPPO / CIPA DC-007 MPF APP2 segment (74 bytes total).
     *
     * Layout matches the Xiaomi/OPPO-compatible little-endian TIFF writer used by the
     * reference converter: "MPF\0" + II TIFF(66 bytes) inside an APP2 segment, where the
     * primary image entry stores its size as big-endian uint32 at segment offset 62..65.
     */
    fun buildMpfSegment(totalJpegSize: Int): ByteArray {
        val payload = buildMpfPayload(totalJpegSize)
        val out = ByteArrayOutputStream(4 + payload.size)
        out.write(0xFF)
        out.write(0xE2)
        val segLen = payload.size + 2
        out.write((segLen shr 8) and 0xFF)
        out.write(segLen and 0xFF)
        out.write(payload)
        return out.toByteArray()
    }

    private fun buildMpfPayload(totalJpegSize: Int): ByteArray {
        val tiff = ByteArrayOutputStream(66)
        // TIFF header: little-endian II, magic 42, IFD0 at offset 8.
        tiff.write(byteArrayOf(0x49, 0x49, 0x2A, 0x00, 0x08, 0x00, 0x00, 0x00))
        // IFD: 3 entries.
        tiff.write(u16LE(3))
        // Entry 1: MPFVersion (0xB000), UNDEFINED, count 4, inline "0100".
        tiff.write(u16LE(0xB000))
        tiff.write(u16LE(7))
        tiff.write(u32LE(4))
        tiff.write("0100".toByteArray(Charsets.US_ASCII))
        // Entry 2: NumberOfImages (0xB001), LONG, count 1, value 1.
        tiff.write(u16LE(0xB001))
        tiff.write(u16LE(4))
        tiff.write(u32LE(1))
        tiff.write(u32LE(1))
        // Entry 3: MPEntry (0xB002), UNDEFINED, count 16, offset 50.
        tiff.write(u16LE(0xB002))
        tiff.write(u16LE(7))
        tiff.write(u32LE(16))
        tiff.write(u32LE(50))
        // Next IFD offset = 0.
        tiff.write(u32LE(0))
        // MP entry (big-endian fields per CIPA DC-007): attributes, size, offset, deps.
        tiff.write(u32BE(0x00030000))
        tiff.write(u32BE(totalJpegSize.toLong() and 0xFFFFFFFFL))
        tiff.write(u32BE(0))
        tiff.write(u16BE(0))
        tiff.write(u16BE(0))

        val tiffBytes = tiff.toByteArray()
        check(tiffBytes.size == 66) { "MPF TIFF must be 66 bytes, got ${tiffBytes.size}" }
        return ZlcBinaryUtils.concat(ZlcJpegUtil.MPF_HEADER, tiffBytes)
    }

    fun wrapXmpPayload(xmpContent: String): ByteArray {
        val payload = ZlcJpegUtil.buildXmpApp1Payload(xmpContent)
        val out = ByteArrayOutputStream(4 + payload.size)
        out.write(0xFF)
        out.write(0xE1)
        val segLen = payload.size + 2
        out.write((segLen shr 8) and 0xFF)
        out.write(segLen and 0xFF)
        out.write(payload)
        return out.toByteArray()
    }

    // ---------------------------------------------------------------------
    // XMP content builders
    // ---------------------------------------------------------------------

    private fun xiaomiMotionPhotoXmpXml(videoLength: Int): String {
        val len = videoLength.coerceAtLeast(0)
        // Historical Xiaomi layout: compact single-line XMP without xpacket header.
        // All timestamps are 0 for Xiaomi. No MPF is written in this mode.
        return "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"Adobe XMP Core 5.1.0-jc003\">" +
            "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
            "<rdf:Description rdf:about=\"\"    " +
            "xmlns:GCamera=\"http://ns.google.com/photos/1.0/camera/\"    " +
            "xmlns:OpCamera=\"http://ns.oplus.com/photos/1.0/camera/\"    " +
            "xmlns:MiCamera=\"http://ns.xiaomi.com/photos/1.0/camera/\"    " +
            "xmlns:Container=\"http://ns.google.com/photos/1.0/container/\"    " +
            "xmlns:Item=\"http://ns.google.com/photos/1.0/container/item/\"  " +
            "GCamera:MotionPhoto=\"1\"  " +
            "GCamera:MotionPhotoVersion=\"1\"  " +
            "GCamera:MotionPhotoPresentationTimestampUs=\"0\"  " +
            "OpCamera:MotionPhotoPrimaryPresentationTimestampUs=\"0\"  " +
            "OpCamera:MotionPhotoOwner=\"xhs\"  " +
            "OpCamera:OLivePhotoVersion=\"2\"  " +
            "OpCamera:VideoLength=\"$len\"  " +
            "GCamera:MicroVideoVersion=\"1\"  " +
            "GCamera:MicroVideo=\"1\"  " +
            "GCamera:MicroVideoOffset=\"$len\"  " +
            "GCamera:MicroVideoPresentationTimestampUs=\"0\"  " +
            "MiCamera:XMPMeta=\"&lt;?xml version='1.0' encoding='UTF-8' standalone='yes' ?&gt;\">  " +
            "<Container:Directory>    <rdf:Seq>      " +
            "<rdf:li rdf:parseType=\"Resource\">        " +
            "<Container:Item          Item:Mime=\"image/jpeg\"          Item:Semantic=\"Primary\"          Item:Length=\"0\"          Item:Padding=\"0\"/>      " +
            "</rdf:li>      " +
            "<rdf:li rdf:parseType=\"Resource\">        " +
            "<Container:Item          Item:Mime=\"video/mp4\"          Item:Semantic=\"MotionPhoto\"          Item:Length=\"$len\"/>      " +
            "</rdf:li>    </rdf:Seq>  </Container:Directory></rdf:Description></rdf:RDF></x:xmpmeta>"
    }

    private fun oppoXmpXml(videoLength: Int): String {
        val len = videoLength.coerceAtLeast(0)
        return """
$XMP_PACKET_BEGIN
<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Adobe XMP Core 5.1.0-jc003">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about=""
        xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
        xmlns:OpCamera="http://ns.oplus.com/photos/1.0/camera/"
        xmlns:Container="http://ns.google.com/photos/1.0/container/"
        xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
        GCamera:MotionPhoto="1"
        GCamera:MotionPhotoVersion="1"
        GCamera:MotionPhotoPresentationTimestampUs="0"
        OpCamera:MotionPhotoPrimaryPresentationTimestampUs="0"
        OpCamera:MotionPhotoOwner="oplus"
        OpCamera:OLivePhotoVersion="2"
        OpCamera:VideoLength="$len"
        OpCamera:MotionPhotoFeatureFlag="1">
      <Container:Directory>
        <rdf:Seq>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$len" Item:Padding="0"/>
          </rdf:li>
        </rdf:Seq>
      </Container:Directory>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>
$XMP_PACKET_END
""".trimEnd()
    }

    private fun fusionXmpXml(videoLength: Int, presentationTimestampUs: Long): String {
        val len = videoLength.coerceAtLeast(0)
        val ts = if (presentationTimestampUs >= 0L) presentationTimestampUs else -1L
        return """
$XMP_PACKET_BEGIN
<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Adobe XMP Core 5.1.0-jc003">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about=""
        xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
        xmlns:OpCamera="http://ns.oplus.com/photos/1.0/camera/"
        xmlns:VCamera="http://ns.vivo.com/photos/1.0/camera/"
        xmlns:Container="http://ns.google.com/photos/1.0/container/"
        xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
        GCamera:MotionPhoto="1"
        GCamera:MotionPhotoVersion="1"
        GCamera:MotionPhotoPresentationTimestampUs="$ts"
        GCamera:MicroVideo="1"
        GCamera:MicroVideoVersion="1"
        GCamera:MicroVideoOffset="$len"
        GCamera:MicroVideoPresentationTimestampUs="$ts"
        OpCamera:MotionPhotoPrimaryPresentationTimestampUs="$ts"
        OpCamera:MotionPhotoOwner="oplus"
        OpCamera:OLivePhotoVersion="2"
        OpCamera:VideoLength="$len"
        OpCamera:MotionPhotoFeatureFlag="1"
        VCamera:VMotionPhotoVersion="1"
        VCamera:VMotionPhotoSource="1"
        VCamera:VMediaKitVersion="1.0.0.9">
      <Container:Directory>
        <rdf:Seq>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$len" Item:Padding="0"/>
          </rdf:li>
        </rdf:Seq>
      </Container:Directory>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>
$XMP_PACKET_END
""".trimEnd()
    }

    fun buildXiaomiMotionPhotoXmp(videoLength: Int, presentationTimestampUs: Long = 0L): ByteArray =
        wrapXmpPayload(xiaomiMotionPhotoXmpXml(videoLength))

    fun buildOppoXmp(videoLength: Int, presentationTimestampUs: Long = 0L): ByteArray =
        wrapXmpPayload(oppoXmpXml(videoLength))

    fun buildFusionXmp(videoLength: Int, presentationTimestampUs: Long = 0L): ByteArray =
        wrapXmpPayload(fusionXmpXml(videoLength, presentationTimestampUs))

    fun buildOplusFallbackExifSegment(userComment: String = OPPO_USER_COMMENT): ByteArray {
        val tiff = ZlcExifUtil.buildTiff(
            exifIfdTags = listOf(ZlcExifUtil.userCommentTag(userComment))
        )
        val payload = ZlcBinaryUtils.concat(ZlcJpegUtil.EXIF_HEADER, tiff)
        val out = ByteArrayOutputStream(4 + payload.size)
        out.write(0xFF)
        out.write(0xE1)
        val segLen = payload.size + 2
        out.write((segLen shr 8) and 0xFF)
        out.write(segLen and 0xFF)
        out.write(payload)
        return out.toByteArray()
    }

    // ---------------------------------------------------------------------
    // JPEG metadata injection
    // ---------------------------------------------------------------------

    private fun isXmpSegment(s: ZlcJpegUtil.Segment): Boolean =
        s.marker == 0xE1 && ZlcBinaryUtils.arrayEquals(s.payload, 0, ZlcJpegUtil.XMP_HEADER)

    private fun isMpfSegment(s: ZlcJpegUtil.Segment): Boolean =
        s.marker == 0xE2 && ZlcBinaryUtils.arrayEquals(s.payload, 0, ZlcJpegUtil.MPF_HEADER)

    private fun isExifSegment(s: ZlcJpegUtil.Segment): Boolean =
        s.marker == 0xE1 && ZlcBinaryUtils.arrayEquals(s.payload, 0, ZlcJpegUtil.EXIF_HEADER)

    private fun tiffOfExif(s: ZlcJpegUtil.Segment): ByteArray =
        s.payload.copyOfRange(ZlcJpegUtil.EXIF_HEADER.size, s.payload.size)

    private fun exifSegmentFromTiff(tiff: ByteArray): ZlcJpegUtil.Segment {
        val payload = ZlcBinaryUtils.concat(ZlcJpegUtil.EXIF_HEADER, tiff)
        return ZlcJpegUtil.Segment(0xE1, payload, 0, payload.size + 4)
    }

    private fun xmpSegmentFromXml(xml: String): ZlcJpegUtil.Segment {
        val payload = ZlcJpegUtil.buildXmpApp1Payload(xml)
        return ZlcJpegUtil.Segment(0xE1, payload, 0, payload.size + 4)
    }

    private fun leadingAppEnd(segments: List<ZlcJpegUtil.Segment>): Int {
        var i = 0
        while (i < segments.size && segments[i].marker in 0xE0..0xEF) i++
        return i
    }

    fun injectLivePhotoMetadata(
        jpegBytes: ByteArray,
        videoLength: Int,
        presentationTimestampUs: Long = 0L,
        brandMode: LivePhotoBrandMode = LivePhotoBrandMode.FUSION
    ): ByteArray {
        if (jpegBytes.size < 2 || jpegBytes[0] != 0xFF.toByte() || jpegBytes[1] != 0xD8.toByte()) {
            return jpegBytes
        }
        val parsed = ZlcJpegUtil.parseJpeg(jpegBytes, 0)
        val segments = parsed.segments
            .filter { it.marker != 0xDA && !isXmpSegment(it) && !isMpfSegment(it) }
            .toMutableList()

        when (brandMode) {
            LivePhotoBrandMode.XIAOMI -> {
                val exifIdx = segments.indexOfFirst { isExifSegment(it) }
                try {
                    if (exifIdx >= 0) {
                        val updated = ZlcExifUtil.writeTags(
                            tiffOfExif(segments[exifIdx]),
                            ifd0Tags = listOf(ZlcExifUtil.microVideoTag())
                        )
                        segments[exifIdx] = exifSegmentFromTiff(updated)
                    } else {
                        val tiff = ZlcExifUtil.buildTiff(ifd0Tags = listOf(ZlcExifUtil.microVideoTag()))
                        segments.add(leadingAppEnd(segments), exifSegmentFromTiff(tiff))
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Xiaomi Exif 0x8897 tag injection skipped: ${e.message}")
                }
                // Historical Xiaomi ordering kept intact: SOI -> XMP -> remaining JPEG -> MP4.
                segments.add(0, xmpSegmentFromXml(xiaomiMotionPhotoXmpXml(videoLength)))
                return ZlcJpegUtil.rebuildJpeg(segments, parsed.scanAndEoi)
            }

            LivePhotoBrandMode.OPPO -> {
                val exifIdx = segments.indexOfFirst { isExifSegment(it) }
                try {
                    if (exifIdx >= 0) {
                        val updated = ZlcExifUtil.writeTags(
                            tiffOfExif(segments[exifIdx]),
                            exifIfdTags = listOf(ZlcExifUtil.userCommentTag(OPPO_USER_COMMENT))
                        )
                        segments[exifIdx] = exifSegmentFromTiff(updated)
                    } else {
                        val tiff = ZlcExifUtil.buildTiff(
                            exifIfdTags = listOf(ZlcExifUtil.userCommentTag(OPPO_USER_COMMENT))
                        )
                        segments.add(leadingAppEnd(segments), exifSegmentFromTiff(tiff))
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "OPPO UserComment injection skipped: ${e.message}")
                }
                val exifAnchor = segments.indexOfFirst { isExifSegment(it) }
                val xmpInsert = if (exifAnchor >= 0) exifAnchor + 1 else leadingAppEnd(segments)
                segments.add(xmpInsert, xmpSegmentFromXml(oppoXmpXml(videoLength)))
                // MPF is appended after the leading APPn block (which now ends with XMP).
                val mpfInsert = leadingAppEnd(segments)
                val placeholder = ZlcJpegUtil.Segment(0xE2, buildMpfPayload(0), 0, 74)
                segments.add(mpfInsert, placeholder)
                val provisional = ZlcJpegUtil.rebuildJpeg(segments, parsed.scanAndEoi)
                val realPayload = buildMpfPayload(provisional.size)
                segments[mpfInsert] = ZlcJpegUtil.Segment(0xE2, realPayload, 0, realPayload.size + 4)
                return ZlcJpegUtil.rebuildJpeg(segments, parsed.scanAndEoi)
            }

            else -> {
                // Generic / Google / Fusion: XMP goes after Exif (or after leading APPn if no Exif).
                val exifAnchor = segments.indexOfFirst { isExifSegment(it) }
                val xmpInsert = if (exifAnchor >= 0) exifAnchor + 1 else leadingAppEnd(segments)
                segments.add(
                    xmpInsert,
                    xmpSegmentFromXml(fusionXmpXml(videoLength, presentationTimestampUs))
                )
                return ZlcJpegUtil.rebuildJpeg(segments, parsed.scanAndEoi)
            }
        }
    }

    // ---------------------------------------------------------------------
    // Packaging + verification
    // ---------------------------------------------------------------------

    private fun resolveTimestampUs(requested: Long, videoBytes: ByteArray): Long {
        var ts = if (requested < 0L) 0L else requested
        val durationUs = try {
            ZlcMp4Util.inspectVideo(videoBytes)["duration_us"] as? Long
        } catch (_: Exception) {
            null
        }
        if (ts != 0L && durationUs != null && ts > durationUs) {
            ts = 0L
        }
        return ts
    }

    private fun cleanStandardVideo(rawVideo: ByteArray, cacheDir: File): ByteArray {
        val sanitized = try {
            ZlcMp4Util.sanitizeVideoTracksIfNeeded(rawVideo, cacheDir)
        } catch (_: Exception) {
            rawVideo
        }
        val pureEnd = ZlcMp4Util.findPureMp4End(sanitized, 0)
        return if (pureEnd in 256 until sanitized.size) {
            sanitized.copyOfRange(0, pureEnd)
        } else {
            sanitized
        }
    }

    private fun verifyPackaged(
        bytes: ByteArray,
        brandMode: LivePhotoBrandMode,
        videoLength: Int,
    ): Boolean {
        return try {
            if (bytes.size < 4 || bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) return false
            val parsed = ZlcJpegUtil.parseJpeg(bytes, 0)
            val jpegEnd = parsed.eoiEnd
            if (jpegEnd <= 2 || jpegEnd > bytes.size) return false

            when (brandMode) {
                LivePhotoBrandMode.SAMSUNG -> {
                    ZlcSamsungSef.parse(bytes) != null
                }
                LivePhotoBrandMode.VIVO, LivePhotoBrandMode.GOOGLE -> {
                    if (jpegEnd + 8 > bytes.size) return false
                    ZlcMp4Util.hasFtyp(bytes.copyOfRange(jpegEnd, bytes.size))
                }
                LivePhotoBrandMode.XIAOMI, LivePhotoBrandMode.OPPO, LivePhotoBrandMode.FUSION -> {
                    if (jpegEnd + videoLength != bytes.size) return false
                    if (!ZlcMp4Util.hasFtyp(bytes.copyOfRange(jpegEnd, bytes.size))) return false
                    val xs = parsed.segments.filter { isXmpSegment(it) }
                    if (xs.size != 1) return false
                    val xmp = ZlcJpegUtil.extractXmpXml(parsed.segments) ?: return false
                    if (!xmp.contains("MotionPhoto=\"1\"")) return false
                    if (!xmp.contains("Item:Length=\"$videoLength\"")) return false
                    val mpfs = parsed.segments.filter { isMpfSegment(it) }
                    when (brandMode) {
                        LivePhotoBrandMode.OPPO -> {
                            if (mpfs.size != 1) return false
                            val mpfOffset = mpfs[0].offset
                            if (mpfOffset < 0 || mpfOffset + 66 > bytes.size) return false
                            val recorded = ZlcBinaryUtils.readU32BE(bytes, mpfOffset + 62)
                            if (recorded != jpegEnd.toLong()) return false
                            val exif = parsed.segments.firstOrNull { isExifSegment(it) }
                            if (exif == null || !ZlcExifUtil.userCommentContains(tiffOfExif(exif), OPPO_USER_COMMENT)) {
                                Log.w(TAG, "OPPO UserComment missing or unreadable; keeping package")
                            }
                        }
                        LivePhotoBrandMode.XIAOMI -> {
                            if (mpfs.isNotEmpty()) return false
                            if (!xmp.contains("MicroVideoOffset=\"$videoLength\"")) return false
                            if (parsed.segments.firstOrNull()?.let { isXmpSegment(it) } != true) return false
                            val exif = parsed.segments.firstOrNull { isExifSegment(it) }
                            if (exif == null || !ZlcExifUtil.hasIfd0ByteTag(tiffOfExif(exif), ZlcExifUtil.TAG_XIAOMI_MICRO_VIDEO, 1)) {
                                Log.w(TAG, "Xiaomi Exif 0x8897 missing or unreadable; keeping package")
                            }
                        }
                        else -> {
                            if (mpfs.isNotEmpty()) return false
                            if (!xmp.contains("MicroVideoOffset=\"$videoLength\"")) return false
                        }
                    }
                    true
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Package verification failed: ${e.message}")
            false
        }
    }

    fun packageLivePhoto(
        coverFile: File,
        videoFile: File,
        outputFile: File,
        presentationTimestampUs: Long = 0L,
        brandMode: LivePhotoBrandMode = LivePhotoBrandMode.FUSION
    ): Boolean {
        return try {
            if (!coverFile.exists() || !videoFile.exists() || videoFile.length() <= 0L) {
                return false
            }
            val cacheDir = outputFile.parentFile ?: coverFile.parentFile ?: File(".")
            val coverBytes = coverFile.readBytes()
            val rawVideoBytes = videoFile.readBytes()
            val trimmed = cleanStandardVideo(rawVideoBytes, cacheDir)
            val resolvedTs = resolveTimestampUs(presentationTimestampUs, trimmed)

            val packed: ByteArray
            val videoLengthForCheck: Int
            when (brandMode) {
                LivePhotoBrandMode.SAMSUNG -> {
                    val cleanVideo = ZlcMp4Util.removeBoxesFromMoov(
                        ZlcMp4Util.stripVivoUuid(trimmed),
                        setOf("lpex")
                    )
                    packed = ZlcSamsungPlugin.pack(coverBytes, cleanVideo)
                    videoLengthForCheck = cleanVideo.size
                }
                LivePhotoBrandMode.VIVO -> {
                    val cleanVideo = ZlcMp4Util.stripVivoUuid(trimmed)
                    packed = ZlcVivoSinglePlugin.pack(coverBytes, cleanVideo, resolvedTs)
                    videoLengthForCheck = cleanVideo.size
                }
                LivePhotoBrandMode.GOOGLE -> {
                    val cleanVideo = ZlcMp4Util.stripVivoUuid(trimmed)
                    packed = ZlcGooglePlugin.pack(coverBytes, cleanVideo, resolvedTs)
                    videoLengthForCheck = cleanVideo.size
                }
                LivePhotoBrandMode.FUSION, LivePhotoBrandMode.OPPO, LivePhotoBrandMode.XIAOMI -> {
                    val cleanVideo = ZlcMp4Util.removeBoxesFromMoov(
                        ZlcMp4Util.stripVivoUuid(trimmed),
                        setOf("lpex")
                    )
                    val modifiedJpeg = injectLivePhotoMetadata(
                        jpegBytes = coverBytes,
                        videoLength = cleanVideo.size,
                        presentationTimestampUs = resolvedTs,
                        brandMode = brandMode
                    )
                    val out = ByteArrayOutputStream(modifiedJpeg.size + cleanVideo.size)
                    out.write(modifiedJpeg)
                    out.write(cleanVideo)
                    packed = out.toByteArray()
                    videoLengthForCheck = cleanVideo.size
                }
            }

            if (!verifyPackaged(packed, brandMode, videoLengthForCheck)) {
                Log.w(TAG, "Packaged output failed structural verification for $brandMode")
                return false
            }
            outputFile.outputStream().buffered(64 * 1024).use { out ->
                out.write(packed)
                out.flush()
            }
            outputFile.exists() && outputFile.length() > 0L
        } catch (e: Exception) {
            Log.e(TAG, "Package live photo error", e)
            false
        }
    }

    // ---------------------------------------------------------------------
    // Small endian helpers
    // ---------------------------------------------------------------------

    private fun u16LE(v: Int): ByteArray =
        byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())

    private fun u32LE(v: Long): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(),
        ((v shr 24) and 0xFF).toByte(),
    )

    private fun u32LE(v: Int): ByteArray = u32LE(v.toLong() and 0xFFFFFFFFL)

    private fun u16BE(v: Int): ByteArray =
        byteArrayOf(((v shr 8) and 0xFF).toByte(), (v and 0xFF).toByte())

    private fun u32BE(v: Long): ByteArray = byteArrayOf(
        ((v shr 24) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(),
        ((v shr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte(),
    )

    private fun u32BE(v: Int): ByteArray = u32BE(v.toLong() and 0xFFFFFFFFL)
}
