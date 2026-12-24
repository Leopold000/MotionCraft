package com.example

import com.example.core.protocol.LivePhotoBrandMode
import com.example.core.protocol.LivePhotoFileName
import com.example.core.protocol.LivePhotoProtocolPacker
import com.example.core.zlc.ZlcExifUtil
import com.example.core.zlc.ZlcJpegUtil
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

  @Test
  fun packageLivePhotoRejectsInvalidCoverAndMissingOutput() {
    val tmpDir = java.io.File(System.getProperty("java.io.tmpdir"), "motioncraft_unit_${System.nanoTime()}")
    tmpDir.mkdirs()
    try {
      val badCover = java.io.File(tmpDir, "bad_cover.jpg")
      val video = java.io.File(tmpDir, "video.mp4")
      val out = java.io.File(tmpDir, "out.jpg")
      badCover.writeBytes("not a jpeg".toByteArray(Charsets.US_ASCII))
      video.writeBytes(byteArrayOf(0, 0, 0, 16, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte()))
      assertFalse(
        LivePhotoProtocolPacker.packageLivePhoto(
          coverFile = badCover,
          videoFile = video,
          outputFile = out,
          brandMode = LivePhotoBrandMode.XIAOMI
        )
      )
      assertFalse(out.exists())
    } finally {
      tmpDir.listFiles()?.forEach { it.delete() }
      tmpDir.delete()
    }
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
