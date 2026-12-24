package com.example

import com.example.core.protocol.LivePhotoBrandMode
import com.example.core.protocol.LivePhotoFileName
import com.example.core.protocol.LivePhotoProtocolPacker
import com.example.core.zlc.ZlcExifUtil
import com.example.core.zlc.ZlcJpegUtil
import com.example.core.zlc.ZlcMp4Util
import com.example.util.MotionPhotoHelper
import org.junit.Assert.*
import org.junit.Test

/**
 * Pure JVM tests for live photo binary packaging, XMP/MPF/EXIF protocol and file naming.
 */
class ExampleUnitTest {
  private fun minimalJpeg(): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
    // APP0 JFIF
    out.write(byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10))
    out.write("JFIF\u0000\u0001\u0001\u0000\u0000\u0001\u0000\u0001\u0000\u0000".toByteArray(Charsets.ISO_8859_1))
    // DQT
    out.write(byteArrayOf(0xFF.toByte(), 0xDB.toByte(), 0x00, 0x04, 0x00, 0x01))
    // SOF0 16x16
    out.write(byteArrayOf(0xFF.toByte(), 0xC0.toByte(), 0x00, 0x0B, 0x08, 0x00, 0x10, 0x00, 0x10, 0x01, 0x01, 0x11, 0x00))
    // SOS + entropy + EOI
    out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00, 0x12, 0xFF.toByte(), 0xD9.toByte()))
    return out.toByteArray()
  }

  @Test
  fun addition_isCorrect() {
    assertEquals(4, 2 + 2)
  }

  @Test
  fun testOppoMpfSegmentStructure() {
    val imageSize = 98765
    val mpf = MotionPhotoHelper.buildMpfSegment(imageSize)

    assertEquals(74, mpf.size)
    assertEquals(0xFF.toByte(), mpf[0])
    assertEquals(0xE2.toByte(), mpf[1])
    val segLen = ((mpf[2].toInt() and 0xFF) shl 8) or (mpf[3].toInt() and 0xFF)
    assertEquals(72, segLen)
    assertEquals("MPF\u0000", String(mpf.sliceArray(4..7), Charsets.US_ASCII))

    // Little-endian TIFF header (OPPO / mpc_convert layout)
    assertEquals('I'.code.toByte(), mpf[8])
    assertEquals('I'.code.toByte(), mpf[9])
    assertEquals(0x2A.toByte(), mpf[10])
    assertEquals(0x00.toByte(), mpf[11])

    val encodedSize = ((mpf[62].toInt() and 0xFF) shl 24) or
        ((mpf[63].toInt() and 0xFF) shl 16) or
        ((mpf[64].toInt() and 0xFF) shl 8) or
        (mpf[65].toInt() and 0xFF)
    assertEquals(imageSize, encodedSize)
  }

  @Test
  fun xiaomiXmpHasCompatFieldsAndNoXpacket() {
    val seg = LivePhotoProtocolPacker.buildXiaomiMotionPhotoXmp(4321, 500_000L)
    val xml = String(seg, Charsets.UTF_8)
    assertFalse(xml.contains("xpacket"))
    assertTrue(xml.contains("GCamera:MotionPhoto=\"1\""))
    assertTrue(xml.contains("GCamera:MotionPhotoVersion=\"1\""))
    assertTrue(xml.contains("GCamera:MotionPhotoPresentationTimestampUs=\"0\""))
    assertTrue(xml.contains("GCamera:MicroVideo=\"1\""))
    assertTrue(xml.contains("GCamera:MicroVideoVersion=\"1\""))
    assertTrue(xml.contains("GCamera:MicroVideoOffset=\"4321\""))
    assertTrue(xml.contains("GCamera:MicroVideoPresentationTimestampUs=\"0\""))
    assertTrue(xml.contains("OpCamera:MotionPhotoPrimaryPresentationTimestampUs=\"0\""))
    assertTrue(xml.contains("OpCamera:MotionPhotoOwner=\"xhs\""))
    assertTrue(xml.contains("OpCamera:OLivePhotoVersion=\"2\""))
    assertTrue(xml.contains("OpCamera:VideoLength=\"4321\""))
    assertTrue(xml.contains("MiCamera:XMPMeta="))
    assertTrue(xml.contains("Item:Length=\"4321\""))
    assertFalse(xml.contains("Item:Length=\"4321\" Item:Padding"))
  }

  @Test
  fun oppoXmpHasGoogleAndOplusFieldsAndZeroTimestamp() {
    val seg = LivePhotoProtocolPacker.buildOppoXmp(2468, 500_000L)
    val xml = String(seg, Charsets.UTF_8)
    assertTrue(xml.contains("xpacket begin=\"\uFEFF\""))
    assertTrue(xml.contains("OpCamera:MotionPhotoOwner=\"oplus\""))
    assertTrue(xml.contains("OpCamera:OLivePhotoVersion=\"2\""))
    assertTrue(xml.contains("OpCamera:MotionPhotoFeatureFlag=\"1\""))
    assertTrue(xml.contains("OpCamera:VideoLength=\"2468\""))
    assertTrue(xml.contains("OpCamera:MotionPhotoPrimaryPresentationTimestampUs=\"0\""))
    assertTrue(xml.contains("GCamera:MotionPhotoPresentationTimestampUs=\"0\""))
    assertFalse(xml.contains("MicroVideo"))
  }

  @Test
  fun fusionXmpIncludesLegacyMicroVideoFieldsAndUnknownTimestamp() {
    val seg = LivePhotoProtocolPacker.buildFusionXmp(333, -1L)
    val xml = String(seg, Charsets.UTF_8)
    assertTrue(xml.contains("GCamera:MotionPhoto=\"1\""))
    assertTrue(xml.contains("GCamera:MotionPhotoPresentationTimestampUs=\"-1\""))
    assertTrue(xml.contains("GCamera:MicroVideo=\"1\""))
    assertTrue(xml.contains("GCamera:MicroVideoOffset=\"333\""))
    assertTrue(xml.contains("GCamera:MicroVideoPresentationTimestampUs=\"-1\""))
  }

  @Test
  fun injectOppoBuildsExifMpfAndJpegOrder() {
    val jpeg = minimalJpeg()
    val out = LivePhotoProtocolPacker.injectLivePhotoMetadata(jpeg, 1000, 0L, LivePhotoBrandMode.OPPO)
    val parsed = ZlcJpegUtil.parseJpeg(out, 0)
    assertEquals(out.size, parsed.eoiEnd)

    val xmp = parsed.segments.firstOrNull {
      it.marker == 0xE1 && it.payload.size > ZlcJpegUtil.XMP_HEADER.size &&
          it.payload.copyOfRange(0, ZlcJpegUtil.XMP_HEADER.size).contentEquals(ZlcJpegUtil.XMP_HEADER)
    }
    assertNotNull(xmp)
    val mpf = parsed.segments.firstOrNull {
      it.marker == 0xE2 && it.payload.copyOfRange(0, 4).contentEquals(ZlcJpegUtil.MPF_HEADER)
    }
    assertNotNull(mpf)
    val recorded = ((out[mpf!!.offset + 62].toInt() and 0xFF) shl 24) or
        ((out[mpf.offset + 63].toInt() and 0xFF) shl 16) or
        ((out[mpf.offset + 64].toInt() and 0xFF) shl 8) or
        (out[mpf.offset + 65].toInt() and 0xFF)
    assertEquals(out.size, recorded)

    val exif = parsed.segments.first {
      it.marker == 0xE1 && it.payload.copyOfRange(0, ZlcJpegUtil.EXIF_HEADER.size).contentEquals(ZlcJpegUtil.EXIF_HEADER)
    }
    val tiff = exif.payload.copyOfRange(ZlcJpegUtil.EXIF_HEADER.size, exif.payload.size)
    assertTrue(ZlcExifUtil.userCommentContains(tiff, "Oplus_8388608"))

    // XMP follows Exif/APP and MPF follows XMP.
    assertTrue(parsed.segments.indexOf(exif) < parsed.segments.indexOf(xmp!!))
    assertTrue(parsed.segments.indexOf(xmp) < parsed.segments.indexOf(mpf))
  }

  @Test
  fun injectXiaomiWrites8897AndKeepsXmpFirstWithoutMpf() {
    val jpeg = minimalJpeg()
    val out = LivePhotoProtocolPacker.injectLivePhotoMetadata(jpeg, 2000, 0L, LivePhotoBrandMode.XIAOMI)
    val parsed = ZlcJpegUtil.parseJpeg(out, 0)
    val first = parsed.segments.first()
    assertTrue(first.marker == 0xE1)
    assertTrue(first.payload.copyOfRange(0, ZlcJpegUtil.XMP_HEADER.size).contentEquals(ZlcJpegUtil.XMP_HEADER))
    assertTrue(parsed.segments.none { it.marker == 0xE2 && it.payload.copyOfRange(0, 4).contentEquals(ZlcJpegUtil.MPF_HEADER) })
    val exif = parsed.segments.firstOrNull {
      it.marker == 0xE1 && it.payload.size >= ZlcJpegUtil.EXIF_HEADER.size &&
          it.payload.copyOfRange(0, ZlcJpegUtil.EXIF_HEADER.size).contentEquals(ZlcJpegUtil.EXIF_HEADER)
    }
    assertNotNull(exif)
    val tiff = exif!!.payload.copyOfRange(ZlcJpegUtil.EXIF_HEADER.size, exif.payload.size)
    assertTrue(ZlcExifUtil.hasIfd0ByteTag(tiff, ZlcExifUtil.TAG_XIAOMI_MICRO_VIDEO, 1))
  }

  @Test
  fun exifWritePreservesExistingTagsAndAddsUserComment() {
    val base = ZlcExifUtil.buildTiff(
      ifd0Tags = listOf(ZlcExifUtil.TagSpec(0x0112, ZlcExifUtil.TYPE_SHORT, byteArrayOf(0x06, 0x00)))
    )
    val updated = ZlcExifUtil.writeTags(
      base,
      ifd0Tags = listOf(ZlcExifUtil.microVideoTag()),
      exifIfdTags = listOf(ZlcExifUtil.userCommentTag("Oplus_8388608"))
    )
    assertTrue(updated.size > base.size)
    assertTrue(ZlcExifUtil.hasIfd0ByteTag(updated, ZlcExifUtil.TAG_XIAOMI_MICRO_VIDEO, 1))
    assertTrue(ZlcExifUtil.userCommentContains(updated, "Oplus_8388608"))
  }

  private fun be32(value: Int): ByteArray = byteArrayOf(
    ((value ushr 24) and 0xFF).toByte(),
    ((value ushr 16) and 0xFF).toByte(),
    ((value ushr 8) and 0xFF).toByte(),
    (value and 0xFF).toByte(),
  )

  private fun mp4Box(type: String, payload: ByteArray): ByteArray {
    val size = 8 + payload.size
    val out = java.io.ByteArrayOutputStream(size)
    out.write(be32(size))
    out.write(type.toByteArray(Charsets.ISO_8859_1))
    out.write(payload)
    return out.toByteArray()
  }

  private fun mp4WithVideoFrameRate(timescale: Int, sampleCount: Int, sampleDelta: Int): ByteArray {
    val ftyp = mp4Box("ftyp", "isom".toByteArray(Charsets.ISO_8859_1) + ByteArray(4))
    val hdlr = mp4Box("hdlr", ByteArray(8) + "vide".toByteArray(Charsets.ISO_8859_1) + ByteArray(13))
    val mdhd = mp4Box(
      "mdhd",
      ByteArray(4) + ByteArray(8) + be32(timescale) + be32(sampleCount * sampleDelta) + ByteArray(4)
    )
    val stts = mp4Box("stts", ByteArray(4) + be32(1) + be32(sampleCount) + be32(sampleDelta))
    val stbl = mp4Box("stbl", stts)
    val minf = mp4Box("minf", stbl)
    val mdia = mp4Box("mdia", hdlr + mdhd + minf)
    val trak = mp4Box("trak", mdia)
    val moov = mp4Box("moov", trak)
    return ftyp + moov
  }

  @Test
  fun videoFrameRateParsesMdhdAndStts() {
    assertEquals(60.0, ZlcMp4Util.videoFrameRate(mp4WithVideoFrameRate(60000, 120, 1000)), 0.001)
    assertEquals(29.97, ZlcMp4Util.videoFrameRate(mp4WithVideoFrameRate(30000, 30, 1001)), 0.02)
    assertEquals(25.0, ZlcMp4Util.videoFrameRate(mp4WithVideoFrameRate(25000, 50, 1000)), 0.001)
    assertEquals(0.0, ZlcMp4Util.videoFrameRate(byteArrayOf(0, 0, 0, 8)), 0.001)
  }

  @Test
  fun motionPhotoFilenameAlwaysEndsWithMpJpg() {
    assertEquals("MyVideoMP.jpg", LivePhotoFileName.buildMotionPhotoFileName("MyVideo"))
    assertEquals("MyVideoMP.jpg", LivePhotoFileName.buildMotionPhotoFileName("MyVideo.mp4"))
    assertEquals("MyVideoMP.jpg", LivePhotoFileName.buildMotionPhotoFileName("MyVideoMP"))
    assertEquals("MyVideo_2MP.jpg", LivePhotoFileName.buildMotionPhotoFileName("MyVideo", collisionIndex = 2))
    assertEquals("MyVideo_oppoMP.jpg", LivePhotoFileName.buildMotionPhotoFileName("MyVideo", suffix = "_oppo"))
    assertEquals("bad_nameMP.jpg", LivePhotoFileName.buildMotionPhotoFileName("bad/name"))
  }
}
