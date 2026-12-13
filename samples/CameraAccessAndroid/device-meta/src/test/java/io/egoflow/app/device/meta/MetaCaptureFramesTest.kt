package io.egoflow.app.device.meta

import com.meta.wearable.dat.camera.types.VideoFrame
import io.egoflow.app.core.capture.api.CaptureFrame
import io.egoflow.app.core.transport.api.VideoCodec
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MetaCaptureFramesTest {
  @Test
  fun rawFrameKeepsDeviceTimestampAndOwnsACopyOfTheBytes() {
    val buffer = ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4, 5, 6))
    val frame = VideoFrame(buffer, 2, 2, 33_000L, false, false).toCaptureFrame()

    assertTrue(frame is CaptureFrame.Raw)
    frame as CaptureFrame.Raw
    assertEquals(2, frame.width)
    assertEquals(2, frame.height)
    assertEquals(33_000L, frame.devicePtsUs)
    assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), frame.i420)

    // The SDK may reuse its buffer; the frame must not see later writes.
    buffer.put(0, 9)
    assertEquals(1.toByte(), frame.i420[0])
  }

  @Test
  fun compressedFrameBecomesEncodedHevc() {
    val frame =
        VideoFrame(ByteBuffer.wrap(byteArrayOf(7, 8)), 720, 1280, 66_000L, true, false)
            .toCaptureFrame()

    assertTrue(frame is CaptureFrame.Encoded)
    frame as CaptureFrame.Encoded
    assertEquals(VideoCodec.HEVC, frame.codec)
    assertEquals(66_000L, frame.presentationTimeUs)
    assertEquals(false, frame.isCodecConfig)
  }

  @Test
  fun codecConfigTakesTheEncodedPathEvenWithoutCompressedFlag() {
    val frame =
        VideoFrame(ByteBuffer.wrap(byteArrayOf(0, 0, 1)), 720, 1280, 0L, false, true)
            .toCaptureFrame()

    assertTrue(frame is CaptureFrame.Encoded)
    assertTrue((frame as CaptureFrame.Encoded).isCodecConfig)
  }

  @Test
  fun onlyTheRemainingBytesOfTheBufferAreTaken() {
    val buffer = ByteBuffer.wrap(byteArrayOf(0, 0, 5, 6, 7, 8))
    buffer.position(2)
    val frame = VideoFrame(buffer, 2, 1, 1L, false, false).toCaptureFrame() as CaptureFrame.Raw

    assertArrayEquals(byteArrayOf(5, 6, 7, 8), frame.i420)
    assertEquals("source buffer position is untouched", 2, buffer.position())
  }
}
