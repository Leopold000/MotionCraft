package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.protocol.LivePhotoBrandMode
import com.example.core.zlc.ZlcJpegUtil
import com.example.util.MotionPhotoHelper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExampleRobolectricTest {

  private fun minimalJpeg(): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
    out.write(byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10))
    out.write("JFIF\u0000\u0001\u0001\u0000\u0000\u0001\u0000\u0001\u0000\u0000".toByteArray(Charsets.ISO_8859_1))
    out.write(byteArrayOf(0xFF.toByte(), 0xDB.toByte(), 0x00, 0x04, 0x00, 0x01))
    out.write(byteArrayOf(0xFF.toByte(), 0xC0.toByte(), 0x00, 0x0B, 0x08, 0x00, 0x10, 0x00, 0x10, 0x01, 0x01, 0x11, 0x00))
    out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00, 0x12, 0xFF.toByte(), 0xD9.toByte()))
    return out.toByteArray()
  }

  private fun minimalMp4(): ByteArray {
    // ftyp(isom) + mdat
    val ftyp = byteArrayOf(
      0x00, 0x00, 0x00, 0x10,
      'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
      'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
      0x00, 0x00, 0x00, 0x00
    )
    val payload = "fake_mp4_video_content".toByteArray(Charsets.UTF_8)
    val mdatSize = 8 + payload.size
    val mdat = byteArrayOf(
      ((mdatSize shr 24) and 0xFF).toByte(),
      ((mdatSize shr 16) and 0xFF).toByte(),
      ((mdatSize shr 8) and 0xFF).toByte(),
      (mdatSize and 0xFF).toByte(),
      'm'.code.toByte(), 'd'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(),
    ) + payload
    return ftyp + mdat
  }

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertTrue(appName.isNotBlank())
  }

  @Test
  fun `test oppo live photo packaging with robolectric`() {
    val tmpDir = File(System.getProperty("java.io.tmpdir"), "motioncraft_test_${System.nanoTime()}").apply { mkdirs() }
    val coverFile = File(tmpDir, "cover.jpg")
    val videoFile = File(tmpDir, "video.mp4")
    val tempOut = File(tmpDir, "test_oppo_motion.jpg")
    try {
      val jpeg = minimalJpeg()
      val video = minimalMp4()
      coverFile.writeBytes(jpeg)
      videoFile.writeBytes(video)

      val success = MotionPhotoHelper.packageLivePhoto(
        coverFile = coverFile,
        videoFile = videoFile,
        outputFile = tempOut,
        presentationTimestampUs = 500_000L,
        brandMode = LivePhotoBrandMode.OPPO
      )
      assertTrue(success)
      assertTrue(tempOut.exists())

      val outputBytes = tempOut.readBytes()
      val outputStr = String(outputBytes, Charsets.ISO_8859_1)

      assertTrue(outputStr.contains("http://ns.oplus.com/photos/1.0/camera/"))
      assertTrue(outputStr.contains("OpCamera:MotionPhotoOwner=\"oplus\""))
      assertTrue(outputStr.contains("OpCamera:OLivePhotoVersion=\"2\""))
      assertTrue(outputStr.contains("OpCamera:VideoLength=\"${video.size}\""))
      assertTrue(outputStr.contains("OpCamera:MotionPhotoPrimaryPresentationTimestampUs=\"0\""))
      assertTrue(outputStr.contains("http://ns.google.com/photos/1.0/camera/"))
      assertTrue(outputStr.contains("GCamera:MotionPhoto=\"1\""))
      assertTrue(outputStr.contains("Oplus_8388608"))

      val mpfIdx = outputBytes.indexOfMpf()
      assertTrue("MPF segment must be present", mpfIdx >= 0)
      val recordedSize = ((outputBytes[mpfIdx + 62].toInt() and 0xFF) shl 24) or
          ((outputBytes[mpfIdx + 63].toInt() and 0xFF) shl 16) or
          ((outputBytes[mpfIdx + 64].toInt() and 0xFF) shl 8) or
          (outputBytes[mpfIdx + 65].toInt() and 0xFF)

      // The MP4 video starts exactly at recordedSize and ends the file.
      assertEquals(outputBytes.size - video.size, recordedSize)
    } finally {
      tempOut.delete()
      coverFile.delete()
      videoFile.delete()
      tmpDir.delete()
    }
  }

  @Test
  fun `test xiaomi live photo packaging with robolectric`() {
    val tmpDir = File(System.getProperty("java.io.tmpdir"), "motioncraft_test_${System.nanoTime()}").apply { mkdirs() }
    val coverFile = File(tmpDir, "cover.jpg")
    val videoFile = File(tmpDir, "video.mp4")
    val tempOut = File(tmpDir, "test_xiaomi_motion.jpg")
    try {
      val jpeg = minimalJpeg()
      val video = minimalMp4()
      coverFile.writeBytes(jpeg)
      videoFile.writeBytes(video)

      val success = MotionPhotoHelper.packageLivePhoto(
        coverFile = coverFile,
        videoFile = videoFile,
        outputFile = tempOut,
        presentationTimestampUs = 500_000L,
        brandMode = LivePhotoBrandMode.XIAOMI
      )
      assertTrue(success)
      val outputBytes = tempOut.readBytes()
      val parsed = ZlcJpegUtil.parseJpeg(outputBytes, 0)
      val jpegEnd = parsed.eoiEnd

      val xmpXml = ZlcJpegUtil.extractXmpXml(parsed.segments)
      assertNotNull(xmpXml)
      assertTrue(xmpXml!!.contains("OpCamera:MotionPhotoOwner=\"xhs\""))
      assertTrue(xmpXml.contains("MiCamera:XMPMeta="))
      assertTrue(xmpXml.contains("GCamera:MicroVideoOffset=\"${video.size}\""))
      assertTrue(xmpXml.contains("GCamera:MicroVideoPresentationTimestampUs=\"0\""))
      assertTrue(xmpXml.contains("OpCamera:MotionPhotoPrimaryPresentationTimestampUs=\"0\""))
      assertFalse(String(outputBytes, Charsets.ISO_8859_1).contains("MPF"))

      // Historical Xiaomi order: SOI -> XMP -> rest of JPEG -> MP4.
      assertTrue(parsed.segments.first().marker == 0xE1)
      assertEquals(outputBytes.size - video.size, jpegEnd)
    } finally {
      tempOut.delete()
      coverFile.delete()
      videoFile.delete()
      tmpDir.delete()
    }
  }

  @Test
  fun `package live photo rejects invalid cover without writing output`() {
    val tmpDir = File(System.getProperty("java.io.tmpdir"), "motioncraft_bad_${System.nanoTime()}").apply { mkdirs() }
    val badCover = File(tmpDir, "bad_cover.jpg")
    val video = File(tmpDir, "video.mp4")
    val out = File(tmpDir, "out.jpg")
    try {
      badCover.writeBytes("not a jpeg".toByteArray(Charsets.US_ASCII))
      video.writeBytes(minimalMp4())
      assertFalse(
        MotionPhotoHelper.packageLivePhoto(
          coverFile = badCover,
          videoFile = video,
          outputFile = out,
          brandMode = LivePhotoBrandMode.XIAOMI
        )
      )
      assertFalse(out.exists())
    } finally {
      out.delete()
      badCover.delete()
      video.delete()
      tmpDir.delete()
    }
  }

  private fun ByteArray.indexOfMpf(): Int {
    for (i in 0 until this.size - 7) {
      if (this[i] == 0xFF.toByte() && this[i + 1] == 0xE2.toByte() &&
        this[i + 4] == 'M'.code.toByte() && this[i + 5] == 'P'.code.toByte() &&
        this[i + 6] == 'F'.code.toByte() && this[i + 7] == 0.toByte()
      ) {
        return i
      }
    }
    return -1
  }
}
