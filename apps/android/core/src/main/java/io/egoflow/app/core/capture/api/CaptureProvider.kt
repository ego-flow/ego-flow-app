package io.egoflow.app.core.capture.api

import android.app.Activity
import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Capture seam: one [CaptureProvider] per capture SDK (Meta glasses, the phone camera, ...).
 *
 * Mirrors the Transport seam. Interfaces live here in `:core` with no vendor dependency; each
 * `:device-*` module implements them and registers a [CaptureProviderFactory] under
 * `META-INF/services/io.egoflow.app.core.capture.api.CaptureProviderFactory`. The app discovers
 * providers with `ServiceLoader`, so adding a device means adding a module, not editing app code.
 *
 * Everything the app needs to tell providers apart (labels, backend device type, foreground
 * service type, what the device can do) comes from [descriptor]. App code must not branch on
 * which provider it is holding.
 *
 * Threading: members are called on the main thread. State flows may be collected anywhere.
 */
interface CaptureProvider {
  val descriptor: CaptureProviderDescriptor

  /** Whether the provider is paired/registered and ready to open sessions. */
  val setupState: StateFlow<ProviderSetupState>

  /** The device a new session would capture from, or null while none is reachable. */
  val activeDevice: StateFlow<CaptureDevice?>

  /** Things the user must act on (an update, for example), already worded by the provider. */
  val attention: StateFlow<List<ProviderAttention>>

  /** One-off user-facing messages that are not tied to a session (a failed setup, for example). */
  val notices: Flow<String>
    get() = emptyFlow()

  /** Called once the app's runtime permissions are granted: initialize the SDK and start monitoring. */
  fun activate(activity: Activity) {}

  /** Starts pairing/registration. Only called when [CaptureProviderDescriptor.setup] is non-null. */
  fun startSetup(activity: Activity) {}

  /** Starts unpairing/unregistration. Only called when [CaptureProviderDescriptor.setup] is non-null. */
  fun startTeardown(activity: Activity) {}

  /**
   * Runs the [AttentionAction] with [actionKey] from [attention].
   *
   * @return a user-facing error message, or null when the action started.
   */
  fun resolveAttention(actionKey: String, activity: Activity): String? = null

  /** Checks, and if needed requests, whatever permission capture needs on this device. */
  suspend fun ensureCapturePermission(activity: Activity): CapturePermission

  /**
   * Opens a capture session and starts it. Frames go to [sink] on a capture thread, never the
   * main thread. Failures after this returns arrive as [CaptureState.Ended].
   *
   * @throws CaptureStartException when a precondition fails before anything starts.
   */
  fun openSession(config: CaptureConfig, sink: CaptureFrameSink): CaptureSession
}

/** Entry point `ServiceLoader` instantiates; needs a public no-argument constructor. */
interface CaptureProviderFactory {
  fun create(deps: CaptureProviderDeps): CaptureProvider
}

/** What a provider gets from the app. An interface so tests can supply one without a Context. */
interface CaptureProviderDeps {
  /** Application context. */
  val context: Context
}

fun CaptureProviderDeps(context: Context): CaptureProviderDeps =
    object : CaptureProviderDeps {
      override val context: Context = context.applicationContext ?: context
    }

/** Stable provider identifier, defined by each provider module ("meta", "phone", ...). */
@JvmInline value class CaptureProviderId(val value: String)

data class CaptureProviderDescriptor(
    val id: CaptureProviderId,
    /** Short name used in labels: "Meta glasses", "Phone camera". */
    val displayName: String,
    /** Label of the button that starts a session: "Start streaming". */
    val startActionLabel: String,
    /** Sent to the backend as the stream's device type (a free-form string there). */
    val backendDeviceType: String,
    /** `ServiceInfo.FOREGROUND_SERVICE_TYPE_*` the streaming service needs while capturing. */
    val foregroundServiceType: Int,
    /** Lower sorts first. The first provider gets the primary start button. */
    val displayOrder: Int,
    val capabilities: CaptureCapabilities,
    /** Non-null for providers that must be paired or registered before capture. */
    val setup: ProviderSetup? = null,
)

data class ProviderSetup(
    /** Label of the button that starts setup: "Connect my glasses". */
    val actionLabel: String,
    /** Shown next to that button, for example where setup will continue. */
    val hint: String? = null,
)

enum class ProviderSetupState {
  /** The SDK is not initialized or not usable on this phone. */
  UNAVAILABLE,
  NEEDS_SETUP,
  SETTING_UP,
  READY,
  TEARING_DOWN,
  ;

  /** Paired for the purpose of the UI: unpairing is still in progress while TEARING_DOWN. */
  val isSetUp: Boolean
    get() = this == READY || this == TEARING_DOWN
}

data class CaptureDevice(val id: String, val name: String? = null)

/** A provider-worded call to action, rendered as a banner with one button per action. */
data class ProviderAttention(
    val title: String,
    val message: String,
    val actions: List<AttentionAction> = emptyList(),
    /** While true, sessions cannot start. */
    val blocksCapture: Boolean = false,
)

data class AttentionAction(val key: String, val label: String)

sealed interface CapturePermission {
  data object Granted : CapturePermission

  data class Denied(val message: String) : CapturePermission
}
