package io.egoflow.app.core.capture.api

import io.egoflow.app.core.transport.api.VideoCodec

/**
 * One video frame from a capture source (any glasses SDK, the phone camera, ...), in a
 * vendor-neutral shape the transports consume. Capture modules convert their SDK's frame
 * type into this at the boundary, so no vendor type crosses into `:core` or `:transport-*`.
 *
 * Ownership: the byte array belongs to the frame. A producer hands over a buffer it will not
 * mutate afterwards, so a transport may queue it without copying.
 *
 * The set of frame *formats* is closed on purpose: adding a glasses vendor never adds a format,
 * it only maps its frames onto one of these.
 */
sealed interface CaptureFrame {
  val width: Int
  val height: Int

  /**
   * Planar I420 (Y, then U, then V; tightly packed). The transport encodes it with its own
   * MediaCodec pipeline.
   *
   * @property devicePtsUs capture timestamp from the device clock, in microseconds. Transports
   *   derive presentation time from it so bursty delivery (Bluetooth / Wi-Fi) keeps the real
   *   cadence. `null` means the source has no usable device clock; the transport then stamps
   *   the frame on arrival.
   */
  class Raw(
      val i420: ByteArray,
      override val width: Int,
      override val height: Int,
      val devicePtsUs: Long?,
  ) : CaptureFrame

  /**
   * Bitstream already encoded by the device (for example HEVC from the glasses). The transport
   * packages it without re-encoding, or drops it if it cannot carry pre-encoded video.
   *
   * @property isCodecConfig the frame carries only parameter sets (VPS/SPS/PPS), no picture.
   */
  class Encoded(
      val data: ByteArray,
      override val width: Int,
      override val height: Int,
      val codec: VideoCodec,
      val presentationTimeUs: Long,
      val isCodecConfig: Boolean,
  ) : CaptureFrame
}
