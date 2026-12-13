package io.egoflow.app.device.meta

import com.meta.wearable.dat.camera.types.StreamError
import com.meta.wearable.dat.camera.types.StreamState

// Only errors emitted during a running stream can signal a recoverable pause.
// A failed Stream.start() still requires cleanup, regardless of the error code.
internal fun StreamError.isGlassesPause(): Boolean =
    when (this) {
      StreamError.HINGE_CLOSED,
      StreamError.THERMAL_HOT,
      StreamError.BATTERY_LOW,
      StreamError.PEAK_POWER_LIMIT -> true
      else -> false
    }

// A new stream replays STOPPED when subscribed before start(). StateFlow may skip
// STARTING, so STARTED or PAUSED also establishes an active stream.
internal class GlassesStreamLifecycle {
  private var hasStarted = false

  fun shouldHandle(state: StreamState): Boolean {
    if (state == StreamState.STOPPED || state == StreamState.CLOSED) return hasStarted
    hasStarted = true
    return true
  }
}
