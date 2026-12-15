package io.egoflow.app.device.meta

import androidx.annotation.StringRes
import com.meta.wearable.dat.camera.types.StreamError
import com.meta.wearable.dat.core.session.DeviceSessionState
import com.meta.wearable.dat.core.types.DeviceSessionError
import com.meta.wearable.dat.core.types.RegistrationState
import io.egoflow.app.core.capture.api.CaptureFailureReason
import io.egoflow.app.core.capture.api.CaptureStatus
import io.egoflow.app.core.capture.api.ProviderSetupState

// Pure translations from Meta DAT types to the vendor-neutral capture API. Kept free of Context
// so they can be unit-tested; callers resolve the string resources.

internal fun RegistrationState.toSetupState(): ProviderSetupState =
    when (this) {
      RegistrationState.UNAVAILABLE -> ProviderSetupState.UNAVAILABLE
      RegistrationState.AVAILABLE -> ProviderSetupState.NEEDS_SETUP
      RegistrationState.REGISTERING -> ProviderSetupState.SETTING_UP
      RegistrationState.REGISTERED -> ProviderSetupState.READY
      RegistrationState.UNREGISTERING -> ProviderSetupState.TEARING_DOWN
    }

internal fun DeviceSessionError.toFailureReason(): CaptureFailureReason =
    when (this) {
      DeviceSessionError.SESSION_ENDED_BY_DEVICE -> CaptureFailureReason.ENDED_BY_DEVICE
      DeviceSessionError.DEVICE_DISCONNECTED,
      DeviceSessionError.NO_ELIGIBLE_DEVICE -> CaptureFailureReason.DEVICE_DISCONNECTED
      DeviceSessionError.THERMAL_CRITICAL,
      DeviceSessionError.THERMAL_EMERGENCY -> CaptureFailureReason.THERMAL
      DeviceSessionError.BATTERY_CRITICAL -> CaptureFailureReason.BATTERY
      DeviceSessionError.PEAK_POWER_SHUTDOWN -> CaptureFailureReason.POWER
      DeviceSessionError.NOT_REGISTERED -> CaptureFailureReason.NOT_SET_UP
      DeviceSessionError.INSUFFICIENT_SDK_VERSION,
      DeviceSessionError.DAT_APP_ON_THE_GLASSES_UPDATE_REQUIRED ->
          CaptureFailureReason.UPDATE_REQUIRED
      DeviceSessionError.CAPABILITY_DENIED -> CaptureFailureReason.PERMISSION_DENIED
      else -> CaptureFailureReason.INTERNAL
    }

internal fun StreamError.toFailureReason(): CaptureFailureReason =
    when (this) {
      StreamError.HINGE_CLOSED -> CaptureFailureReason.DEVICE_NOT_READY
      StreamError.THERMAL_HOT -> CaptureFailureReason.THERMAL
      StreamError.BATTERY_LOW -> CaptureFailureReason.BATTERY
      StreamError.PEAK_POWER_LIMIT -> CaptureFailureReason.POWER
      StreamError.PERMISSIONS_DENIED -> CaptureFailureReason.PERMISSION_DENIED
      StreamError.TIMEOUT -> CaptureFailureReason.TIMEOUT
      else -> CaptureFailureReason.INTERNAL
    }

/** Clear user-facing copy for known faults; null means fall back to the SDK's own description. */
@StringRes
internal fun DeviceSessionError.messageRes(): Int? =
    when (this) {
      DeviceSessionError.THERMAL_CRITICAL,
      DeviceSessionError.THERMAL_EMERGENCY -> R.string.meta_error_thermal
      DeviceSessionError.BATTERY_CRITICAL -> R.string.meta_error_battery_critical
      DeviceSessionError.PEAK_POWER_SHUTDOWN -> R.string.meta_error_peak_power
      DeviceSessionError.DEVICE_DISCONNECTED -> R.string.meta_error_device_disconnected
      DeviceSessionError.NOT_REGISTERED -> R.string.meta_error_glasses_not_registered
      DeviceSessionError.INSUFFICIENT_SDK_VERSION -> R.string.meta_error_egoflow_update
      else -> null
    }

@StringRes
internal fun StreamError.messageRes(): Int? =
    when (this) {
      StreamError.HINGE_CLOSED -> R.string.meta_error_hinge_closed
      StreamError.THERMAL_HOT -> R.string.meta_error_thermal
      StreamError.BATTERY_LOW -> R.string.meta_error_battery_low
      StreamError.PEAK_POWER_LIMIT -> R.string.meta_error_peak_power_limit
      StreamError.TIMEOUT -> R.string.meta_error_stream_timeout
      else -> null
    }

/** The glasses-side DeviceSession for the health card's "Device" row. */
internal fun DeviceSessionState.toDeviceStatus(): CaptureStatus =
    when (this) {
      DeviceSessionState.IDLE -> CaptureStatus("IDLE", CaptureStatus.Tone.INACTIVE)
      DeviceSessionState.STARTING -> CaptureStatus("STARTING", CaptureStatus.Tone.PENDING)
      DeviceSessionState.STARTED -> CaptureStatus("RUNNING", CaptureStatus.Tone.ACTIVE)
      DeviceSessionState.PAUSED -> CaptureStatus("PAUSED", CaptureStatus.Tone.PENDING)
      DeviceSessionState.STOPPING -> CaptureStatus("STOPPING", CaptureStatus.Tone.PENDING)
      DeviceSessionState.STOPPED -> CaptureStatus("STOPPED", CaptureStatus.Tone.INACTIVE)
    }

/** Which update banner, if any, to show for the two update flags. */
@StringRes
internal fun updateRequiredMessageRes(firmware: Boolean, glassesApp: Boolean): Int? =
    when {
      firmware && glassesApp -> R.string.meta_update_required_both_message
      firmware -> R.string.meta_update_required_firmware_message
      glassesApp -> R.string.meta_update_required_glasses_app_message
      else -> null
    }
