package io.egoflow.app.capture

import android.app.Activity
import android.graphics.Bitmap
import io.egoflow.app.core.capture.api.CaptureCapabilities
import io.egoflow.app.core.capture.api.CaptureConfig
import io.egoflow.app.core.capture.api.CaptureDevice
import io.egoflow.app.core.capture.api.CaptureFrameSink
import io.egoflow.app.core.capture.api.CapturePermission
import io.egoflow.app.core.capture.api.CaptureProvider
import io.egoflow.app.core.capture.api.CaptureProviderDeps
import io.egoflow.app.core.capture.api.CaptureProviderDescriptor
import io.egoflow.app.core.capture.api.CaptureProviderFactory
import io.egoflow.app.core.capture.api.CaptureProviderId
import io.egoflow.app.core.capture.api.CaptureSession
import io.egoflow.app.core.capture.api.CaptureState
import io.egoflow.app.core.capture.api.CaptureStatus
import io.egoflow.app.core.capture.api.ProviderAttention
import io.egoflow.app.core.capture.api.ProviderSetupState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * A device that exists only in tests, registered through this source set's
 * META-INF/services file: it stands in for "the next glasses" and must be picked up without any
 * change to app code.
 */
class FakeCaptureProviderFactory : CaptureProviderFactory {
  override fun create(deps: CaptureProviderDeps): CaptureProvider = FakeCaptureProvider()
}

class FakeCaptureProvider(
    id: String = FAKE_ID.value,
    displayOrder: Int = 50,
) : CaptureProvider {
  companion object {
    val FAKE_ID = CaptureProviderId("fake")
  }

  override val descriptor =
      CaptureProviderDescriptor(
          id = CaptureProviderId(id),
          displayName = "Fake glasses",
          startActionLabel = "Start fake",
          backendDeviceType = "fake_glasses",
          foregroundServiceType = 0,
          displayOrder = displayOrder,
          capabilities = CaptureCapabilities(),
      )

  override val setupState: StateFlow<ProviderSetupState> = MutableStateFlow(ProviderSetupState.READY)
  override val activeDevice: StateFlow<CaptureDevice?> = MutableStateFlow(CaptureDevice("fake-1"))
  override val attention: StateFlow<List<ProviderAttention>> = MutableStateFlow(emptyList())

  override suspend fun ensureCapturePermission(activity: Activity): CapturePermission =
      CapturePermission.Granted

  override fun openSession(config: CaptureConfig, sink: CaptureFrameSink): CaptureSession =
      object : CaptureSession {
        override val state: StateFlow<CaptureState> = MutableStateFlow(CaptureState.Streaming)
        override val deviceStatus: StateFlow<CaptureStatus?> = MutableStateFlow(null)
        override val notices: Flow<String> = emptyFlow()

        override suspend fun capturePhoto(): Bitmap? = null

        override fun stop() {}
      }
}

/** Deps for providers that never touch the context. */
object NoContextDeps : CaptureProviderDeps {
  override val context
    get() = throw UnsupportedOperationException("not available in JVM tests")
}
