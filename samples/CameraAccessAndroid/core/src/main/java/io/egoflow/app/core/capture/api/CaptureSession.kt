package io.egoflow.app.core.capture.api

import android.graphics.Bitmap
import io.egoflow.app.core.transport.api.VideoCodec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * One capture run, from [CaptureProvider.openSession] to [stop].
 *
 * The session hides the SDK's own lifecycle (device sessions, streams, pauses, stale callbacks)
 * and reports it through [state]. Once [state] is [CaptureState.Ended] the session has released
 * its device resources; [stop] is still safe to call and is idempotent.
 */
interface CaptureSession {
  val state: StateFlow<CaptureState>

  /**
   * Device-side status for the stream health card, worded by the provider. Null when the source
   * has no separate device link (the phone camera), in which case the UI hides the row.
   */
  val deviceStatus: StateFlow<CaptureStatus?>

  /** Non-fatal user-facing messages; the session keeps running (a recoverable pause, for example). */
  val notices: Flow<String>

  /** Takes a still. Null when the photo could not be taken. Only called if capabilities say photo. */
  suspend fun capturePhoto(): Bitmap?

  /** Stops capture and releases the device. Called on the main thread. */
  fun stop()
}

/** Receives frames on a capture thread. Implementations must not block for long. */
fun interface CaptureFrameSink {
  fun onFrame(frame: CaptureFrame)
}

sealed interface CaptureState {
  /** The session is spinning up; no frames yet. */
  data object Starting : CaptureState

  /** Frames are flowing. */
  data object Streaming : CaptureState

  /** The device paused capture and may resume it on its own. */
  data object Paused : CaptureState

  /**
   * Terminal. [message] is user-facing; null means the provider chose not to surface one (for
   * example because an update banner already explains the situation).
   */
  data class Ended(val reason: CaptureFailureReason, val message: String?) : CaptureState
}

/**
 * Why a session ended or could not start. App-level categories, not vendor codes: providers map
 * their SDK's errors here and fall back to [INTERNAL], the same way transports map theirs to
 * TransportFailureReason.
 */
enum class CaptureFailureReason {
  /** The device ended capture from its side (folded, taken off, stopped). */
  ENDED_BY_DEVICE,
  DEVICE_DISCONNECTED,
  /** The device is not in a state to capture (for example its hinge is closed). */
  DEVICE_NOT_READY,
  THERMAL,
  BATTERY,
  POWER,
  NOT_SET_UP,
  UPDATE_REQUIRED,
  PERMISSION_DENIED,
  TIMEOUT,
  INTERNAL,
}

class CaptureStartException(
    val reason: CaptureFailureReason,
    message: String,
) : Exception(message)

/** A provider-worded status line: label plus a tone the UI turns into a color. */
data class CaptureStatus(val label: String, val tone: Tone) {
  enum class Tone {
    INACTIVE,
    PENDING,
    ACTIVE,
  }
}

data class CaptureConfig(
    val quality: CaptureQuality = CaptureQuality.MEDIUM,
    val frameRate: Int = 30,
    /**
     * A codec the active transport can carry without re-encoding. A provider that can encode it
     * on the device ([CaptureCapabilities.encodedVideo]) may send [CaptureFrame.Encoded]; null
     * asks for raw frames.
     */
    val passthroughCodec: VideoCodec? = null,
)

data class CaptureCapabilities(
    /** Codecs the device can encode itself for pass-through. */
    val encodedVideo: Set<VideoCodec> = emptySet(),
    val photo: Boolean = false,
    /** Selectable output qualities. Empty means quality cannot be chosen. */
    val qualities: Map<CaptureQuality, CaptureResolution> = emptyMap(),
    /** The resolution the source always delivers, when it is fixed and known. */
    val fixedResolution: CaptureResolution? = null,
)

/** App-level quality steps. Names are persisted in settings; do not rename them. */
enum class CaptureQuality {
  LOW,
  MEDIUM,
  HIGH,
}

data class CaptureResolution(val width: Int, val height: Int) {
  override fun toString(): String = "${width}x$height"
}
