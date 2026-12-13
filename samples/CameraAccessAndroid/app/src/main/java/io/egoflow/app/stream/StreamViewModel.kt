/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the license found in the
 * LICENSE file in the root directory of this source tree.
 * Modified in this repository for EgoFlow; see THIRD_PARTY_NOTICES.md.
 */

package io.egoflow.app.stream

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.egoflow.app.capture.CaptureProviderRegistry
import io.egoflow.app.capture.toStopReason
import io.egoflow.app.core.capture.api.CaptureConfig
import io.egoflow.app.core.capture.api.CaptureFrameSink
import io.egoflow.app.core.capture.api.CaptureProvider
import io.egoflow.app.core.capture.api.CaptureProviderId
import io.egoflow.app.core.capture.api.CaptureSession
import io.egoflow.app.core.capture.api.CaptureStartException
import io.egoflow.app.core.capture.api.CaptureState
import io.egoflow.app.core.transport.api.StopReason
import io.egoflow.app.core.transport.api.Transport
import io.egoflow.app.core.transport.api.TransportDeps
import io.egoflow.app.core.transport.api.TransportFactory
import io.egoflow.app.core.transport.api.TransportFailureReason
import io.egoflow.app.core.transport.api.TransportId
import io.egoflow.app.core.transport.api.TransportStartException
import io.egoflow.app.core.transport.api.TransportState
import io.egoflow.app.core.transport.api.VideoCodec
import io.egoflow.app.settings.SettingsManager
import io.egoflow.app.stream.rtmp.RtmpVideoCodec
import io.egoflow.app.transport.http.HttpTransportFactory
import io.egoflow.app.transport.rtmp.RtmpTransportFactory
import io.egoflow.app.transport.whip.WhipTransportFactory
import io.egoflow.app.wearables.WearablesViewModel
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * [Streaming ViewModel]
 * Receives video from a capture provider (glasses, phone camera, ...) and pushes it to a server
 * through the `Transport` interface.
 *
 * This ViewModel is source- and transport-agnostic: it drives any CaptureProvider/CaptureSession
 * pair the same way, and any Transport built by the factory SettingsManager.transportMode picks.
 * Provider differences (backend device type, foreground service type, labels) come from the
 * provider's descriptor; nothing here names a provider.
 *
 * Main flow:
 * 1. startCapture(providerId) → provider.openSession() + transport.startSession()
 * 2. Session frames → transport.sendFrame(CaptureFrame)
 * 3. Observe session.state and transport.state → update UI state
 * 4. stopStream() → session.stop() + transport.stopSession()
 * 5. Capture or transport failure → stop the stream and return to device selection (no
 *    automatic reconnect)
 */
class StreamViewModel(
    application: Application,
    private val wearablesViewModel: WearablesViewModel,
) : AndroidViewModel(application) {

  companion object {
    private const val TAG = "StreamViewModel"
    private val INITIAL_STATE = StreamUiState()
  }

  private val captureProviders = CaptureProviderRegistry.get(application)
  private var session: CaptureSession? = null
  private var activeProvider: CaptureProvider? = null
  // Kept after stop: the transport may still read it while stopSession drains.
  @Volatile private var backendDeviceType: String = ""

  private val _uiState = MutableStateFlow(INITIAL_STATE)
  val uiState: StateFlow<StreamUiState> = _uiState.asStateFlow()

  private val sessionJobs = mutableListOf<Job>()
  private var transportSessionJob: Job? = null
  private var fpsSamplerJob: Job? = null

  private var currentSessionId: String? = null
  private var stopRequested = false

  // Inbound video frames received from the active capture session.
  // AtomicLong because the producer is the session's capture thread,
  // while the 1Hz sampler reads from viewModelScope/Main.
  private val inputFrameCount = AtomicLong(0L)
  // Snapshots captured by the FPS sampler so each tick derives a delta.
  private var lastInputFrameCount = 0L
  private var lastOutputFrameCount = 0L
  private var lastSampleAtMs = 0L

  // Transport selection. The factory pattern picks RTMP or WHIP from
  // SettingsManager.transportMode. Because this ViewModel outlives a single
  // session, the active transport is held in a flow and rebuilt when the user
  // changes the protocol between sessions (see maybeRebuildTransport).
  private val deviceTypeProvider: () -> String = { backendDeviceType }
  private var builtTransportMode: TransportId = SettingsManager.transportMode
  private val transportHolder: MutableStateFlow<Transport> =
      MutableStateFlow(buildTransport(builtTransportMode))
  private val transport: Transport
    get() = transportHolder.value

  init {
    collectTransportState()
  }

  // flatMapLatest re-subscribes to the new transport's state automatically
  // whenever transportHolder swaps instances on a protocol change.
  @OptIn(ExperimentalCoroutinesApi::class)
  private fun collectTransportState() {
    viewModelScope.launch {
      transportHolder.flatMapLatest { it.state }.collect { reflectTransportState(it) }
    }
  }

  private fun buildTransport(mode: TransportId): Transport {
    val factory: TransportFactory = when (mode) {
      TransportId.WHIP -> WhipTransportFactory(deviceTypeProvider = deviceTypeProvider)
      // HTTP uploads fMP4 chunks live during capture (overlapped); the foreground
      // StreamingService (already up for the session) keeps the process alive through
      // the final drain at stop. No post-capture file handoff.
      TransportId.HTTP -> HttpTransportFactory(deviceTypeProvider = deviceTypeProvider)
      // SLAB isn't wired in this app; fall back to RTMP so the registry never
      // returns null.
      TransportId.RTMP, TransportId.SLAB ->
          RtmpTransportFactory(
              deviceTypeProvider = deviceTypeProvider,
              audioEnabledProvider = { SettingsManager.rtmpAudioEnabled },
              audioSourceProvider = { SettingsManager.audioSource },
          )
    }
    return factory.create(TransportDeps(context = getApplication()))
  }

  // Called when idle (from startTransportSession) so a Settings protocol change
  // applies to the next session. Swapping the holder rewires the state collector.
  private fun maybeRebuildTransport() {
    val desired = SettingsManager.transportMode
    if (desired == builtTransportMode) return
    builtTransportMode = desired
    transportHolder.value = buildTransport(desired)
  }

  private fun reflectTransportState(state: TransportState) {
    when (state) {
      is TransportState.Streaming -> {
        val actual = state.actualCodec.toRtmpCodec()
        _uiState.update {
          it.copy(
              transportState = state,
              activeVideoCodec = actual,
              videoCodecDidFallback =
                  it.requestedVideoCodec != null && it.requestedVideoCodec != actual,
              usesBackendSession = true,
          )
        }
        // The active transport session is live -- dismiss the "starting" overlay.
        wearablesViewModel.onStreamStarted()
      }
      is TransportState.Failed -> {
        _uiState.update { it.copy(transportState = state) }
        onTransportFailed(state)
      }
      else -> {
        // Idle / Connecting / Stopping -- mirror raw state for the overlay,
        // no other UI mutation needed.
        _uiState.update { it.copy(transportState = state) }
      }
    }
  }

  // Any transport failure is terminal -- surface the error, tear down the
  // stream, and return to device selection. (Automatic reconnect was removed.)
  private fun onTransportFailed(failure: TransportState.Failed) {
    if (stopRequested) return
    // Technical detail goes to the log; the user sees a plain-language line.
    Log.w(TAG, "Transport failed (${failure.reason}): ${failure.message}")
    wearablesViewModel.setRecentError(friendlyFailureMessage(failure.reason))
    stopStream(StopReason.FATAL_ERROR)
    wearablesViewModel.onStreamFailed()
  }

  // [Start capture]
  // Idempotent: never starts a second session (avoids the case where switching tabs brings
  // StreamScreen back into composition and re-fires the LaunchedEffect).
  fun startCapture(providerId: CaptureProviderId) {
    if (session != null) {
      Log.d(TAG, "startCapture ignored -- session already active")
      return
    }
    val provider = captureProviders[providerId]
    if (provider == null) {
      Log.e(TAG, "No capture provider with id ${providerId.value}")
      wearablesViewModel.onStreamFailed()
      return
    }
    stopRequested = false
    val config =
        CaptureConfig(
            quality = SettingsManager.videoQuality,
            frameRate = 30,
            passthroughCodec = passthroughCodec(),
        )
    // Called on the session's capture thread, never Main. No per-frame UI state updates
    // here -- the StreamUiState diff would re-render the Compose tree on every frame.
    val sink = CaptureFrameSink { frame ->
      inputFrameCount.incrementAndGet()
      transport.sendFrame(frame)
    }
    val opened =
        try {
          provider.openSession(config, sink)
        } catch (error: CaptureStartException) {
          Log.w(TAG, "Capture did not start (${error.reason}): ${error.message}")
          error.message?.let { wearablesViewModel.setRecentError(it) }
          wearablesViewModel.onStreamFailed()
          return
        }
    session = opened
    activeProvider = provider
    backendDeviceType = provider.descriptor.backendDeviceType
    _uiState.update { it.copy(activeProvider = provider.descriptor) }

    StreamingService.start(
        context = getApplication(),
        foregroundServiceType = provider.descriptor.foregroundServiceType,
        sourceName = provider.descriptor.displayName,
        transportMode = streamingServiceTransportMode(SettingsManager.transportMode),
    )
    // Transport bootstrap is independent of the capture session -- start it now so the
    // backend round-trip runs in parallel with the device spinning up.
    startTransportSession()
    startFpsSampler()
    observeSession(opened)
  }

  private fun observeSession(opened: CaptureSession) {
    sessionJobs +=
        viewModelScope.launch {
          opened.state.collect { if (session === opened) onCaptureState(it) }
        }
    sessionJobs +=
        viewModelScope.launch {
          opened.deviceStatus.collect { status ->
            if (session === opened) _uiState.update { it.copy(deviceStatus = status) }
          }
        }
    sessionJobs +=
        viewModelScope.launch {
          opened.notices.collect { if (session === opened) wearablesViewModel.setRecentError(it) }
        }
  }

  private fun onCaptureState(state: CaptureState) {
    _uiState.update {
      val startedAt =
          if (state == CaptureState.Streaming && it.streamingStartedAtMs == null) {
            SystemClock.elapsedRealtime()
          } else {
            it.streamingStartedAtMs
          }
      it.copy(captureState = state, streamingStartedAtMs = startedAt)
    }
    when (state) {
      // With the transport disabled there is no Streaming signal from it, so the source going
      // live is what clears the "starting" overlay.
      CaptureState.Streaming -> if (!SettingsManager.rtmpEnabled) wearablesViewModel.onStreamStarted()
      is CaptureState.Ended -> {
        Log.w(TAG, "Capture ended (${state.reason}), frames=${inputFrameCount.get()}")
        state.message?.let { wearablesViewModel.setRecentError(it) }
        stopStream(state.reason.toStopReason())
        wearablesViewModel.onStreamFailed()
      }
      else -> Unit
    }
  }

  // Only RTMP ships pre-encoded HEVC; WHIP and HTTP re-encode from raw YUV, so they need raw
  // frames. Providers that cannot encode on the device ignore this and send raw frames.
  private fun passthroughCodec(): VideoCodec? =
      if (SettingsManager.rtmpCompressVideo && SettingsManager.transportMode == TransportId.RTMP) {
        VideoCodec.HEVC
      } else {
        null
      }

  /** Hands off the rest of session-startup to the Transport. Wrapped
   *  in its own job so cancellation (via stopStream) interrupts a
   *  pending register + ticket round-trip cleanly. */
  private fun startTransportSession() {
    if (!SettingsManager.rtmpEnabled) {
      Log.d(TAG, "Transport disabled in settings; skipping transport.startSession")
      return
    }
    // Idle entry point -- align the active transport with the selected protocol.
    maybeRebuildTransport()
    val sid = UUID.randomUUID().toString().replace("-", "")
    currentSessionId = sid
    val codec = effectiveCodec()
    _uiState.update { it.copy(requestedVideoCodec = codec.toRtmpCodec()) }
    transportSessionJob?.cancel()
    transportSessionJob =
        viewModelScope.launch {
          try {
            transport.startSession(sid, codec)
          } catch (_: CancellationException) {
            // expected on stopStream()
          } catch (error: Exception) {
            handleTransportBootstrapFailure(error)
          }
        }
  }

  private fun effectiveCodec(): VideoCodec =
      when {
        // WHIP media is whatever the SDP negotiates (libwebrtc publishes H.264),
        // and there's no on-device HEVC pass-through, so the codec/compress
        // settings don't apply.
        SettingsManager.transportMode == TransportId.WHIP -> VideoCodec.H264
        // HTTP runs the on-device encoder, so the codec choice applies, but
        // compression (HEVC pass-through) is forced off -- the encoder produces the
        // chosen codec into the MP4 (ffmpeg finalize handles both H.264 and HEVC).
        SettingsManager.transportMode == TransportId.HTTP ->
            SettingsManager.rtmpVideoCodec.toCoreCodec()
        SettingsManager.rtmpCompressVideo -> VideoCodec.HEVC
        else -> SettingsManager.rtmpVideoCodec.toCoreCodec()
      }

  private fun streamingServiceTransportMode(mode: TransportId): TransportId =
      if (SettingsManager.rtmpEnabled) mode else TransportId.RTMP

  // [Input/output FPS sampler]
  // Reads the inbound and transport-side cumulative counters once per
  // second, computes deltas, and pushes the derived FPS into UI state.
  // Sampling (not per-frame state updates) keeps Compose recomposition
  // cost flat regardless of frame rate.
  private fun startFpsSampler() {
    fpsSamplerJob?.cancel()
    inputFrameCount.set(0L)
    lastInputFrameCount = 0L
    lastOutputFrameCount = transport.videoFramesSent()
    lastSampleAtMs = SystemClock.elapsedRealtime()
    fpsSamplerJob =
        viewModelScope.launch {
          while (true) {
            delay(1_000L)
            val nowMs = SystemClock.elapsedRealtime()
            val elapsedMs = (nowMs - lastSampleAtMs).coerceAtLeast(1L)
            lastSampleAtMs = nowMs

            val inputNow = inputFrameCount.get()
            val outputNow = transport.videoFramesSent()
            val inDelta = (inputNow - lastInputFrameCount).coerceAtLeast(0L)
            val outDelta = (outputNow - lastOutputFrameCount).coerceAtLeast(0L)
            lastInputFrameCount = inputNow
            lastOutputFrameCount = outputNow

            val inputFps = inDelta * 1000f / elapsedMs
            val outputFps = outDelta * 1000f / elapsedMs
            _uiState.update {
              it.copy(
                  inputFps = inputFps,
                  outputFps = outputFps,
                  inputFpsHistory =
                      (it.inputFpsHistory + inputFps).takeLast(FPS_HISTORY_SECONDS),
                  outputFpsHistory =
                      (it.outputFpsHistory + outputFps).takeLast(FPS_HISTORY_SECONDS),
              )
            }
          }
        }
  }

  // [Stop streaming]
  // Called on Stop-button tap or when the capture session ends.
  fun stopStream(
      reason: StopReason = StopReason.USER_STOP,
      notifyOnSuccess: Boolean = false,
  ) {
    Log.i(TAG, "stopStream requested reason=$reason notifyOnSuccess=$notifyOnSuccess")
    val stoppedProvider = activeProvider
    val serviceTransportMode = streamingServiceTransportMode(builtTransportMode)
    stopRequested = true
    transportSessionJob?.cancel()
    fpsSamplerJob?.cancel()
    fpsSamplerJob = null

    sessionJobs.forEach { it.cancel() }
    sessionJobs.clear()
    val activeSession = session
    session = null
    activeProvider = null
    activeSession?.stop()
    // Capture and device state are scoped to this stream's lifecycle -- reset them with the
    // rest of the UI state.
    _uiState.update { INITIAL_STATE }
    currentSessionId = null

    viewModelScope.launch {
      val stopOk =
          try {
            // For HTTP this drains the final fMP4 chunks + /finish; the foreground
            // StreamingService is stopped only afterwards so the process stays alive
            // through the drain.
            transport.stopSession(reason)
            true
          } catch (e: Exception) {
            wearablesViewModel.setRecentError("Failed to stop transport: ${e.message}")
            false
          }
      // Only a started capture brought the service up.
      if (stoppedProvider != null) {
        StreamingService.stop(
            context = getApplication(),
            foregroundServiceType = stoppedProvider.descriptor.foregroundServiceType,
            sourceName = stoppedProvider.descriptor.displayName,
            transportMode = serviceTransportMode,
        )
      }
      if (notifyOnSuccess && stopOk) {
        wearablesViewModel.setRecentSuccess("Streaming stopped successfully.")
      }
      // Teardown is done (cleanly or not) -- dismiss the "stopping" overlay and
      // let WearablesViewModel return to device selection. No-op unless a
      // user-initiated stop is in progress.
      wearablesViewModel.onStreamStopped()
    }
  }

  fun capturePhoto() {
    if (uiState.value.isCapturing) {
      Log.d(TAG, "Photo capture already in progress, ignoring request")
      return
    }
    val activeSession = session
    if (activeSession == null || uiState.value.captureState != CaptureState.Streaming) {
      Log.w(TAG, "Cannot capture photo: stream not active (state=${uiState.value.captureState})")
      return
    }

    Log.d(TAG, "Starting photo capture")
    _uiState.update { it.copy(isCapturing = true) }
    viewModelScope.launch {
      val photo = activeSession.capturePhoto()
      _uiState.update {
        if (photo != null && session === activeSession) {
          it.copy(isCapturing = false, capturedPhoto = photo, isShareDialogVisible = true)
        } else {
          it.copy(isCapturing = false)
        }
      }
    }
  }

  fun showShareDialog() {
    _uiState.update { it.copy(isShareDialogVisible = true) }
  }

  fun hideShareDialog() {
    _uiState.update { it.copy(isShareDialogVisible = false) }
  }

  fun sharePhoto(bitmap: Bitmap) {
    val context = getApplication<Application>()
    val imagesFolder = File(context.cacheDir, "images")
    try {
      imagesFolder.mkdirs()
      val file = File(imagesFolder, "shared_image.png")
      FileOutputStream(file).use { stream ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 90, stream)
      }

      val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
      val intent = Intent(Intent.ACTION_SEND)
      intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
      intent.putExtra(Intent.EXTRA_STREAM, uri)
      intent.type = "image/png"
      intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

      val chooser = Intent.createChooser(intent, "Share Image")
      chooser.flags = Intent.FLAG_ACTIVITY_NEW_TASK
      context.startActivity(chooser)
    } catch (e: IOException) {
      Log.e("StreamViewModel", "Failed to share photo", e)
    }
  }

  // ----- Transport failure handling -----
  //
  // A failed bootstrap (register + ticket round-trip) is terminal: there is
  // no automatic reconnect. Surface the error, tear down, and bounce back to
  // device selection so the user can retry explicitly.
  private fun handleTransportBootstrapFailure(error: Exception) {
    if (stopRequested) return
    // startSession surfaces failures as TransportStartException carrying a
    // coarse reason; fall back to INTERNAL for anything unexpected.
    val reason = (error as? TransportStartException)?.reason ?: TransportFailureReason.INTERNAL
    Log.w(TAG, "Transport bootstrap failed ($reason): ${error.message}")
    wearablesViewModel.setRecentError(friendlyFailureMessage(reason))
    stopStream(StopReason.FATAL_ERROR)
    wearablesViewModel.onStreamFailed()
  }

  /** Maps a coarse transport failure reason onto a user-facing sentence.
   *  Keep these plain-language and actionable -- raw exception text and
   *  server categories stay in the log, never the snackbar. */
  private fun friendlyFailureMessage(reason: TransportFailureReason): String = when (reason) {
    TransportFailureReason.ALREADY_ACTIVE ->
        "A stream is already running. Stop it before starting a new one."
    TransportFailureReason.AUTH ->
        "Streaming sign-in failed. Please sign in again and retry."
    TransportFailureReason.SERVER ->
        "The streaming server rejected the request. Please try again in a moment."
    TransportFailureReason.NETWORK ->
        "Streaming stopped: network connection lost. Check your connection and retry."
    TransportFailureReason.TIMEOUT ->
        "Streaming timed out. Check your network and try again."
    TransportFailureReason.TLS ->
        "Couldn't establish a secure connection to the streaming server."
    TransportFailureReason.INTERNAL ->
        "Streaming stopped due to an unexpected error. Please try again."
  }

  override fun onCleared() {
    stopStream()
    transportSessionJob?.cancel()
    super.onCleared()
  }

  class Factory(
      private val application: Application,
      private val wearablesViewModel: WearablesViewModel,
  ) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      if (modelClass.isAssignableFrom(StreamViewModel::class.java)) {
        @Suppress("UNCHECKED_CAST", "KotlinGenericsCast")
        return StreamViewModel(
            application = application,
            wearablesViewModel = wearablesViewModel,
        )
            as T
      }
      throw IllegalArgumentException("Unknown ViewModel class")
    }
  }
}

// core.VideoCodec (transport-agnostic) <-> RtmpVideoCodec (RTMP-side
// enum with mimeType/displayName/preferenceValue). The UI state and
// Settings both speak RtmpVideoCodec today; we map at the boundary.
private fun VideoCodec.toRtmpCodec(): RtmpVideoCodec =
    when (this) {
      VideoCodec.H264 -> RtmpVideoCodec.H264
      VideoCodec.HEVC -> RtmpVideoCodec.H265
    }

private fun RtmpVideoCodec.toCoreCodec(): VideoCodec =
    when (this) {
      RtmpVideoCodec.H264 -> VideoCodec.H264
      RtmpVideoCodec.H265 -> VideoCodec.HEVC
    }
