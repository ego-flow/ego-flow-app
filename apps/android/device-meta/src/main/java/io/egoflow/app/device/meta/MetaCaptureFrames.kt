package io.egoflow.app.device.meta

import com.meta.wearable.dat.camera.types.VideoFrame
import io.egoflow.app.core.capture.api.CaptureFrame
import io.egoflow.app.core.transport.api.VideoCodec

/**
 * Converts a Meta DAT [VideoFrame] into the vendor-neutral [CaptureFrame] the transports take.
 *
 * The SDK may reuse its buffer after the callback returns, so the bytes are copied here, once,
 * into an array the resulting frame owns. (The transports used to make this same copy.)
 *
 * Compressed frames from the glasses are HEVC; codec-config frames carry only parameter sets and
 * take the encoded path even if `isCompressed` were not set.
 */
internal fun VideoFrame.toCaptureFrame(): CaptureFrame {
  val source = buffer.duplicate()
  val bytes = ByteArray(source.remaining())
  source.get(bytes)
  return if (isCompressed || isCodecConfig) {
    CaptureFrame.Encoded(
        data = bytes,
        width = width,
        height = height,
        codec = VideoCodec.HEVC,
        presentationTimeUs = presentationTimeUs,
        isCodecConfig = isCodecConfig,
    )
  } else {
    CaptureFrame.Raw(i420 = bytes, width = width, height = height, devicePtsUs = presentationTimeUs)
  }
}
