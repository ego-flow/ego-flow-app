package io.egoflow.app.device.phone

import android.graphics.Bitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import io.egoflow.app.core.capture.api.CaptureFrame
import io.egoflow.app.core.capture.api.CaptureState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneCaptureSessionTest {
  private class FakeCamera : PhoneCamera {
    override var onFrame: ((ByteArray, Int, Int) -> Unit)? = null
    var startedWith: LifecycleOwner? = null
    var stopCount = 0

    override fun start(lifecycleOwner: LifecycleOwner) {
      startedWith = lifecycleOwner
    }

    override fun stop() {
      stopCount++
    }

    override fun captureLatestFrameBitmap(): Bitmap? = null
  }

  private val owner =
      object : LifecycleOwner {
        override val lifecycle: Lifecycle
          get() = throw UnsupportedOperationException()
      }

  @Test
  fun framesAreRawI420WithoutADeviceClockAndKeepTheirArray() {
    val camera = FakeCamera()
    val received = mutableListOf<CaptureFrame>()
    val session = PhoneCaptureSession(camera, { received += it }, lifecycleOwner = { owner })

    session.start()
    val i420 = ByteArray(480 * 640 * 3 / 2)
    camera.onFrame!!.invoke(i420, 480, 640)

    assertSame(owner, camera.startedWith)
    assertEquals(CaptureState.Streaming, session.state.value)
    assertNull("phone has no device link", session.deviceStatus.value)
    val frame = received.single() as CaptureFrame.Raw
    assertSame("no copy on the hot path", i420, frame.i420)
    assertEquals(480, frame.width)
    assertEquals(640, frame.height)
    assertNull("stamped on arrival by the transport", frame.devicePtsUs)
  }

  @Test
  fun stopReleasesTheCameraOnceAndDropsLateFrames() {
    val camera = FakeCamera()
    val received = mutableListOf<CaptureFrame>()
    val session = PhoneCaptureSession(camera, { received += it }, lifecycleOwner = { owner })
    session.start()
    val lateCallback = camera.onFrame!!

    session.stop()
    session.stop()
    lateCallback(ByteArray(6), 2, 2)

    assertEquals(1, camera.stopCount)
    assertNull(camera.onFrame)
    assertTrue(received.isEmpty())
  }
}
