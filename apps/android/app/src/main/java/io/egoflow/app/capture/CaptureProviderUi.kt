package io.egoflow.app.capture

import io.egoflow.app.core.capture.api.CaptureDevice
import io.egoflow.app.core.capture.api.CaptureFailureReason
import io.egoflow.app.core.capture.api.CaptureProviderDescriptor
import io.egoflow.app.core.capture.api.CaptureProviderId
import io.egoflow.app.core.capture.api.CaptureQuality
import io.egoflow.app.core.capture.api.ProviderAttention
import io.egoflow.app.core.capture.api.ProviderSetupState
import io.egoflow.app.core.transport.api.StopReason

/** One provider as the Record screen sees it. Every decision here reads data, not provider type. */
data class CaptureProviderUiState(
    val descriptor: CaptureProviderDescriptor,
    val setupState: ProviderSetupState,
    val activeDevice: CaptureDevice?,
    val attention: List<ProviderAttention>,
) {
  val id: CaptureProviderId
    get() = descriptor.id

  /** Has a pairing step and has not completed it: show the setup button instead of start. */
  val needsSetup: Boolean
    get() = descriptor.setup != null && !setupState.isSetUp

  /** Paired device: show its connection card and a Disconnect action. */
  val isPairedDevice: Boolean
    get() = descriptor.setup != null && setupState.isSetUp

  val canStart: Boolean
    get() = !needsSetup && activeDevice != null && attention.none { it.blocksCapture }
}

/** The server-facing stop reason for a capture that ended on its own. */
internal fun CaptureFailureReason.toStopReason(): StopReason =
    if (this == CaptureFailureReason.ENDED_BY_DEVICE) StopReason.GLASSES_STOP else StopReason.FATAL_ERROR

/**
 * Explains which sources the video-quality setting applies to, or null when it applies to all of
 * them. Example: "Meta glasses only. Phone camera is fixed at 480x640."
 */
internal fun videoQualityDescription(providers: List<CaptureProviderDescriptor>): String? {
  val selectable = providers.filter { it.capabilities.qualities.isNotEmpty() }
  val fixed = providers.filter { it.capabilities.qualities.isEmpty() }
  if (selectable.isEmpty() || fixed.isEmpty()) return null
  val appliesTo = "${selectable.joinToString(" and ") { it.displayName }} only."
  val fixedAt =
      fixed.mapNotNull { provider ->
        provider.capabilities.fixedResolution?.let { "${provider.displayName} is fixed at $it." }
      }
  return (listOf(appliesTo) + fixedAt).joinToString(" ")
}

/** Whether any source lets the user pick a quality; otherwise the setting is hidden. */
internal fun hasSelectableVideoQuality(providers: List<CaptureProviderDescriptor>): Boolean =
    providers.any { it.capabilities.qualities.isNotEmpty() }

/** The resolution under a quality option, when every source that supports it agrees. */
internal fun videoQualityResolutionLabel(
    providers: List<CaptureProviderDescriptor>,
    quality: CaptureQuality,
): String? =
    providers
        .mapNotNull { it.capabilities.qualities[quality] }
        .distinct()
        .singleOrNull()
        ?.toString()
