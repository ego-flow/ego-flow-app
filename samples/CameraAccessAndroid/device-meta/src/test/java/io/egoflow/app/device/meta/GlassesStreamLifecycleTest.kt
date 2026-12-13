package io.egoflow.app.device.meta

import com.meta.wearable.dat.camera.types.StreamError
import com.meta.wearable.dat.camera.types.StreamState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassesStreamLifecycleTest {
  @Test
  fun ignoresInitialStoppedButHandlesStopAfterPauseAndResume() {
    val lifecycle = GlassesStreamLifecycle()
    assertFalse(lifecycle.shouldHandle(StreamState.STOPPED))
    assertTrue(lifecycle.shouldHandle(StreamState.STARTING))
    assertTrue(lifecycle.shouldHandle(StreamState.STREAMING))
    assertTrue(lifecycle.shouldHandle(StreamState.PAUSED))
    assertTrue(lifecycle.shouldHandle(StreamState.STREAMING))
    assertTrue(lifecycle.shouldHandle(StreamState.STOPPED))
  }

  @Test
  fun terminalStateIsHandledEvenIfStartingWasSkipped() {
    for (first in listOf(StreamState.STARTED, StreamState.PAUSED, StreamState.STREAMING)) {
      val lifecycle = GlassesStreamLifecycle()
      assertTrue(lifecycle.shouldHandle(first))
      assertTrue(lifecycle.shouldHandle(StreamState.CLOSED))
    }
  }

  @Test
  fun onlyRecoverableDeviceConditionsArePauses() {
    assertEquals(
        setOf(
            StreamError.HINGE_CLOSED,
            StreamError.THERMAL_HOT,
            StreamError.BATTERY_LOW,
            StreamError.PEAK_POWER_LIMIT,
        ),
        StreamError.entries.filter { it.isGlassesPause() }.toSet(),
    )
  }
}
