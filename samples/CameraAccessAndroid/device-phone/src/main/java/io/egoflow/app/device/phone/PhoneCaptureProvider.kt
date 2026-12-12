package io.egoflow.app.device.phone

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import io.egoflow.app.core.capture.api.CaptureCapabilities
import io.egoflow.app.core.capture.api.CaptureConfig
import io.egoflow.app.core.capture.api.CaptureDevice
import io.egoflow.app.core.capture.api.CaptureFrame
import io.egoflow.app.core.capture.api.CaptureFrameSink
import io.egoflow.app.core.capture.api.CapturePermission
import io.egoflow.app.core.capture.api.CaptureProvider
import io.egoflow.app.core.capture.api.CaptureProviderDeps
import io.egoflow.app.core.capture.api.CaptureProviderDescriptor
import io.egoflow.app.core.capture.api.CaptureProviderFactory
import io.egoflow.app.core.capture.api.CaptureProviderId
import io.egoflow.app.core.capture.api.CaptureResolution
import io.egoflow.app.core.capture.api.CaptureSession
import io.egoflow.app.core.capture.api.CaptureState
import io.egoflow.app.core.capture.api.CaptureStatus
import io.egoflow.app.core.capture.api.ProviderAttention
import io.egoflow.app.core.capture.api.ProviderSetupState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow

class PhoneCaptureProviderFactory : CaptureProviderFactory {
  override fun create(deps: CaptureProviderDeps): CaptureProvider = PhoneCaptureProvider(deps.context)
}

/** The phone's back camera. Always set up and present; no pairing, no device link. */
class PhoneCaptureProvider internal constructor(private val context: Context) : CaptureProvider {
  companion object {
    val ID = CaptureProviderId("phone")
  }

  override val descriptor =
      CaptureProviderDescriptor(
          id = ID,
          displayName = context.getString(R.string.phone_display_name),
          startActionLabel = context.getString(R.string.phone_start_action),
          backendDeviceType = "phone_android",
          foregroundServiceType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA,
          displayOrder = 100,
          capabilities =
              CaptureCapabilities(
                  photo = true,
                  // CameraX ImageAnalysis default, delivered upright.
                  fixedResolution = CaptureResolution(480, 640),
              ),
      )

  override val setupState: StateFlow<ProviderSetupState> =
      MutableStateFlow(ProviderSetupState.READY).asStateFlow()

  override val activeDevice: StateFlow<CaptureDevice?> =
      MutableStateFlow(CaptureDevice(id = "back-camera")).asStateFlow()

  override val attention: StateFlow<List<ProviderAttention>> =
      MutableStateFlow(emptyList<ProviderAttention>()).asStateFlow()

  // The app's permission gate requires CAMERA before any screen shows, so this only re-checks.
  override suspend fun ensureCapturePermission(activity: Activity): CapturePermission =
      if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
        CapturePermission.Granted
      } else {
        CapturePermission.Denied(context.getString(R.string.phone_permission_denied))
      }

  override fun openSession(config: CaptureConfig, sink: CaptureFrameSink): CaptureSession =
      PhoneCaptureSession(PhoneCameraManager(context), sink).also { it.start() }
}

/**
 * CameraX frames repacked to upright I420. The camera has no clock the transports can use, so
 * frames carry no device timestamp and are stamped on arrival. Quality and pass-through settings
 * do not apply: the camera delivers a fixed resolution of raw frames.
 */
internal class PhoneCaptureSession(
    private val manager: PhoneCamera,
    private val sink: CaptureFrameSink,
    // Bound to the process, not a screen: survives Activity recreation and stops when the app
    // leaves the foreground, like the screen-bound camera did.
    private val lifecycleOwner: () -> LifecycleOwner = { ProcessLifecycleOwner.get() },
) : CaptureSession {
  // Capture is live as soon as the camera is asked to start, as before.
  override val state: StateFlow<CaptureState> =
      MutableStateFlow<CaptureState>(CaptureState.Streaming).asStateFlow()

  override val deviceStatus: StateFlow<CaptureStatus?> =
      MutableStateFlow<CaptureStatus?>(null).asStateFlow()

  override val notices: Flow<String> = emptyFlow()

  @Volatile private var stopped = false

  fun start() {
    manager.onFrame = { i420, width, height ->
      // CameraX delivers on its own executor (not Main). Each array is fresh and never mutated
      // afterwards, so the frame can own it.
      if (!stopped) sink.onFrame(CaptureFrame.Raw(i420, width, height, devicePtsUs = null))
    }
    manager.start(lifecycleOwner())
  }

  // Built once, on tap, from the latest frame (the hot path never produces a Bitmap).
  override suspend fun capturePhoto(): Bitmap? = manager.captureLatestFrameBitmap()

  override fun stop() {
    if (stopped) return
    stopped = true
    manager.onFrame = null
    manager.stop()
  }
}
