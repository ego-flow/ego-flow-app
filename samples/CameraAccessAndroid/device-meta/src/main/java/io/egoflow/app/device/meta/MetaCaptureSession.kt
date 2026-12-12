/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the license found in the
 * LICENSE file in the root directory of this source tree.
 * Modified in this repository for EgoFlow; see THIRD_PARTY_NOTICES.md.
 */

// The DAT DeviceSession + Camera stream lifecycle, moved here from the app's StreamViewModel.
// Everything Meta-specific about one capture run (stale-callback filtering, resume after a
// device pause, the start timeout, error mapping, HEIC photos) stays inside this class; the app
// only sees CaptureState, CaptureFrame and CaptureStatus.

package io.egoflow.app.device.meta

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.meta.wearable.dat.camera.Camera
import com.meta.wearable.dat.camera.Stream
import com.meta.wearable.dat.camera.addCamera
import com.meta.wearable.dat.camera.types.PhotoData
import com.meta.wearable.dat.camera.types.StreamConfiguration
import com.meta.wearable.dat.camera.types.StreamError
import com.meta.wearable.dat.camera.types.StreamState
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.DeviceSelector
import com.meta.wearable.dat.core.session.DeviceSession
import com.meta.wearable.dat.core.session.DeviceSessionState
import com.meta.wearable.dat.core.types.DeviceSessionError
import io.egoflow.app.core.capture.api.CaptureConfig
import io.egoflow.app.core.capture.api.CaptureFailureReason
import io.egoflow.app.core.capture.api.CaptureFrameSink
import io.egoflow.app.core.capture.api.CaptureQuality
import io.egoflow.app.core.capture.api.CaptureSession
import io.egoflow.app.core.capture.api.CaptureState
import io.egoflow.app.core.capture.api.CaptureStatus
import io.egoflow.app.core.transport.api.VideoCodec
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class MetaCaptureSession(
    private val context: Context,
    private val provider: MetaCaptureProvider,
    private val deviceSelector: DeviceSelector,
    private val config: CaptureConfig,
    private val sink: CaptureFrameSink,
) : CaptureSession {

  companion object {
    private const val TAG = "MetaCaptureSession"
    private const val STREAM_START_TIMEOUT_MS = 20_000L
  }

  // Everything below runs on this scope; stop() cancels it, so callbacks from a stopped
  // session can no longer reach the app.
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  private val _state = MutableStateFlow<CaptureState>(CaptureState.Starting)
  override val state: StateFlow<CaptureState> = _state.asStateFlow()

  private val _deviceStatus = MutableStateFlow<CaptureStatus?>(null)
  override val deviceStatus: StateFlow<CaptureStatus?> = _deviceStatus.asStateFlow()

  private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 8)
  override val notices: Flow<String> = _notices.asSharedFlow()

  private var session: DeviceSession? = null
  private var camera: Camera? = null
  private val stream: Stream?
    get() = camera?.stream
  private var addCameraJob: Job? = null
  private var startTimeoutJob: Job? = null

  // Read from the frame thread as well as Main.
  @Volatile private var stopped = false
  // Tracks the prior DeviceSessionState so a device-initiated resume (PAUSED -> STARTED) can be
  // told apart from a fresh start.
  private var previousDeviceSessionState: DeviceSessionState? = null
  private var streamState: StreamState? = null
  private var streamingStartedAtMs: Long? = null
  private val framesReceived = AtomicLong(0L)

  /** Subscribes before starting the session; the camera is attached once it reaches STARTED. */
  fun start() {
    Wearables.createSession(deviceSelector)
        .onSuccess { createdSession ->
          if (stopped) {
            Log.d(TAG, "Discarding created session after stop")
            createdSession.stop()
            return@onSuccess
          }
          session = createdSession
          scope.launch {
            createdSession.errors.collect { error ->
              if (isActive(createdSession)) handleSessionError(error)
            }
          }
          observeSessionState(createdSession)
          createdSession.start()
        }
        .onFailure { error, _ ->
          if (stopped) return@onFailure
          Log.e(TAG, "Failed to create session: ${error.description}")
          end(error.toFailureReason(), sessionErrorMessage(error))
        }
  }

  private fun isActive(deviceSession: DeviceSession): Boolean =
      !stopped && session === deviceSession

  private fun isActive(deviceSession: DeviceSession, addedStream: Stream): Boolean =
      isActive(deviceSession) && stream === addedStream

  // Mirrors the DeviceSession lifecycle into deviceStatus for the health card's "Device" row,
  // and attaches the camera Stream the first time the session reaches STARTED. A later STARTED
  // (PAUSED -> STARTED on a tap-to-resume gesture) finds stream != null and is left alone so the
  // SDK resumes the existing stream rather than recreating it.
  private fun observeSessionState(deviceSession: DeviceSession) {
    scope.launch {
      deviceSession.state.collect { current ->
        if (!isActive(deviceSession)) {
          Log.d(TAG, "Ignoring stale DeviceSessionState=$current")
          return@collect
        }
        val prev = previousDeviceSessionState
        previousDeviceSessionState = current
        Log.i(TAG, "DeviceSessionState transition: $prev -> $current")
        _deviceStatus.value = current.toDeviceStatus()
        when (current) {
          DeviceSessionState.STARTED -> {
            // Reaching STARTED clears a "glasses app update required" from an earlier attempt.
            provider.setGlassesAppUpdateRequired(false)
            if (prev == DeviceSessionState.PAUSED && stream != null) {
              // Device-initiated resume (tap gesture). The SDK resumes the existing stream
              // internally -- do NOT recreate it.
              Log.d(TAG, "Session resumed from PAUSED -- stream stays alive")
            } else if (stream == null) {
              attachCamera(deviceSession)
            }
          }
          DeviceSessionState.STOPPED -> {
            // Unregistering in Meta AI can stop a session without a stream error.
            val message =
                if (!provider.isRegistered) {
                  sessionErrorMessage(DeviceSessionError.NOT_REGISTERED)
                } else {
                  context.getString(R.string.meta_error_glasses_stream_ended)
                }
            end(CaptureFailureReason.ENDED_BY_DEVICE, message)
          }
          DeviceSessionState.PAUSED -> {
            // Tap gesture paused the session -- keep the stream alive for resume.
            Log.d(TAG, "Session paused (tap gesture) -- keeping stream alive for resume")
          }
          else -> Unit
        }
      }
    }
  }

  private fun attachCamera(deviceSession: DeviceSession) {
    addCameraJob?.cancel()
    addCameraJob =
        scope.launch {
          val addResult =
              deviceSession.addCamera(
                  StreamConfiguration(
                      videoQuality = config.quality.toVideoQuality(),
                      frameRate = config.frameRate,
                      // Only ask the glasses to encode when the transport can carry HEVC as-is;
                      // the others re-encode from raw YUV.
                      compressVideo = config.passthroughCodec == VideoCodec.HEVC,
                  ),
              )
          addResult
              .onSuccess { addedCamera ->
                if (!isActive(deviceSession)) {
                  addedCamera.stop()
                  return@onSuccess
                }
                camera = addedCamera
                startStream(deviceSession, addedCamera.stream)
              }
              .onFailure { error, _ ->
                if (!isActive(deviceSession)) return@onFailure
                Log.e(TAG, "Failed to attach camera to session: ${error.description}")
                end(error.toFailureReason(), sessionErrorMessage(error))
              }
        }
  }

  private fun startStream(deviceSession: DeviceSession, addedStream: Stream) {
    // Off Main: the frame conversion copies the YUV bytes. Main should only do UI work.
    scope.launch(Dispatchers.Default) {
      addedStream.videoStream.collect {
        if (!stopped && stream === addedStream) {
          framesReceived.incrementAndGet()
          sink.onFrame(it.toCaptureFrame())
        }
      }
    }
    scope.launch {
      var prevStreamState: StreamState? = null
      val lifecycle = GlassesStreamLifecycle()
      addedStream.state.collect { current ->
        if (!isActive(deviceSession, addedStream)) {
          Log.d(TAG, "Ignoring stale StreamState=$current")
          return@collect
        }
        Log.i(TAG, "StreamState transition: $prevStreamState -> $current")
        prevStreamState = current
        if (!lifecycle.shouldHandle(current)) return@collect
        streamState = current
        when (current) {
          StreamState.STARTING,
          StreamState.STARTED -> scheduleStartTimeout(deviceSession, addedStream)
          StreamState.STREAMING,
          StreamState.PAUSED,
          StreamState.STOPPED,
          StreamState.CLOSED -> cancelStartTimeout()
          else -> Unit
        }
        when (current) {
          StreamState.STREAMING -> {
            if (streamingStartedAtMs == null) streamingStartedAtMs = SystemClock.elapsedRealtime()
            _state.value = CaptureState.Streaming
          }
          StreamState.STARTING,
          StreamState.STARTED -> _state.value = CaptureState.Starting
          StreamState.PAUSED -> _state.value = CaptureState.Paused
          StreamState.STOPPED,
          StreamState.CLOSED -> {
            // A terminal stream state can arrive without a session error.
            Log.w(TAG, "Glasses stream ended: $current, frames=${framesReceived.get()}")
            end(
                CaptureFailureReason.ENDED_BY_DEVICE,
                context.getString(R.string.meta_error_glasses_stream_ended),
            )
          }
          else -> Unit
        }
      }
    }
    scope.launch {
      addedStream.errorStream.collect { error ->
        if (!isActive(deviceSession, addedStream)) {
          Log.d(TAG, "Ignoring stale StreamError=$error")
          return@collect
        }
        if (error == StreamError.STREAM_ERROR) {
          Log.d(TAG, "Non-critical stream error, stream continues: ${error.description}")
          return@collect
        }
        if (error.isGlassesPause()) {
          // Keep the camera attached so the SDK can resume this stream.
          _notices.tryEmit(streamErrorMessage(error))
          return@collect
        }
        Log.e(TAG, "Fatal glasses stream error: $error (${error.description})")
        end(error.toFailureReason(), streamErrorMessage(error))
      }
    }
    val startResult = addedStream.start()
    if (!isActive(deviceSession, addedStream)) {
      // stop() already detached this camera.
      Log.d(TAG, "Ignoring stale stream start result")
      return
    }
    startResult.onFailure { error, _ ->
      if (!isActive(deviceSession, addedStream)) return@onFailure
      Log.e(TAG, "Failed to start glasses stream: ${error.description}")
      end(error.toFailureReason(), streamErrorMessage(error))
    }
  }

  private fun scheduleStartTimeout(deviceSession: DeviceSession, addedStream: Stream) {
    startTimeoutJob?.cancel()
    startTimeoutJob =
        scope.launch {
          delay(STREAM_START_TIMEOUT_MS)
          if (
              (streamState == StreamState.STARTING || streamState == StreamState.STARTED) &&
                  isActive(deviceSession, addedStream)
          ) {
            Log.w(
                TAG,
                "Glasses stream did not reach STREAMING within ${STREAM_START_TIMEOUT_MS}ms; " +
                    "frames received=${framesReceived.get()}",
            )
            end(
                CaptureFailureReason.TIMEOUT,
                context.getString(R.string.meta_error_glasses_stream_start_timeout),
            )
          }
        }
  }

  private fun cancelStartTimeout() {
    startTimeoutJob?.cancel()
    startTimeoutJob = null
  }

  private fun handleSessionError(error: DeviceSessionError) {
    if (error == DeviceSessionError.DWA_OUT_OF_STU_RANGE) {
      Log.w(TAG, "Non-blocking glasses compatibility warning: ${error.description}")
      return
    }
    val aliveMs = streamingStartedAtMs?.let { SystemClock.elapsedRealtime() - it }
    Log.e(
        TAG,
        "Session error: $error (${error.description}) after ${aliveMs ?: "?"}ms of STREAMING, " +
            "frames received=${framesReceived.get()}",
    )

    // The glasses ended the session from their side (folded, taken off, battery, etc.). This
    // is a normal glasses-initiated stop -- never infer an app-update requirement from it.
    // Update-required is reported explicitly by the SDK via the dedicated error below.
    if (error == DeviceSessionError.SESSION_ENDED_BY_DEVICE) {
      // If an update banner is already up, a follow-up device-ended error is just noise --
      // don't overwrite the message.
      val message = if (provider.isUpdateRequired) null else sessionErrorMessage(error)
      end(CaptureFailureReason.ENDED_BY_DEVICE, message)
      return
    }

    if (error == DeviceSessionError.DAT_APP_ON_THE_GLASSES_UPDATE_REQUIRED) {
      provider.setGlassesAppUpdateRequired(true)
    }
    end(error.toFailureReason(), sessionErrorMessage(error))
  }

  private fun sessionErrorMessage(error: DeviceSessionError): String =
      error.messageRes()?.let { context.getString(it) } ?: error.description

  private fun streamErrorMessage(error: StreamError): String =
      error.messageRes()?.let { context.getString(it) } ?: error.description

  /** Terminal: publish why, then release the glasses. */
  private fun end(reason: CaptureFailureReason, message: String?) {
    if (stopped) return
    _state.value = CaptureState.Ended(reason, message)
    stop()
  }

  override suspend fun capturePhoto(): Bitmap? {
    val activeStream = stream ?: return null
    var captured: PhotoData? = null
    activeStream
        .capturePhoto()
        .onSuccess { photoData ->
          Log.d(TAG, "Photo capture successful")
          captured = photoData
        }
        .onFailure { error, _ -> Log.e(TAG, "Photo capture failed: ${error.description}") }
    val photoData = captured ?: return null
    return withContext(Dispatchers.Default) { decodePhoto(photoData) }
  }

  override fun stop() {
    if (stopped) return
    stopped = true
    scope.cancel()
    // The camera owns the stream in DAT 1.x. Detach it before ending the session.
    val activeCamera = camera
    val activeSession = session
    camera = null
    session = null
    activeCamera?.stop()
    if (activeSession != null && activeSession.state.value != DeviceSessionState.STOPPED) {
      activeSession.stop()
    }
  }
}

private fun CaptureQuality.toVideoQuality(): VideoQuality =
    when (this) {
      CaptureQuality.LOW -> VideoQuality.LOW
      CaptureQuality.MEDIUM -> VideoQuality.MEDIUM
      CaptureQuality.HIGH -> VideoQuality.HIGH
    }
