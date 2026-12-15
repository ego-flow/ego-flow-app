package io.egoflow.app.device.meta

import com.meta.wearable.dat.camera.types.StreamError
import com.meta.wearable.dat.core.session.DeviceSessionState
import com.meta.wearable.dat.core.types.DeviceSessionError
import com.meta.wearable.dat.core.types.RegistrationState
import io.egoflow.app.core.capture.api.CaptureFailureReason
import io.egoflow.app.core.capture.api.CaptureStatus
import io.egoflow.app.core.capture.api.ProviderSetupState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MetaMappingsTest {
  @Test
  fun everyRegistrationStateMapsAndOnlyRegisteredStatesCountAsSetUp() {
    val mapped = RegistrationState.entries.associateWith { it.toSetupState() }

    assertEquals(ProviderSetupState.UNAVAILABLE, mapped[RegistrationState.UNAVAILABLE])
    assertEquals(ProviderSetupState.NEEDS_SETUP, mapped[RegistrationState.AVAILABLE])
    assertEquals(ProviderSetupState.SETTING_UP, mapped[RegistrationState.REGISTERING])
    assertEquals(ProviderSetupState.READY, mapped[RegistrationState.REGISTERED])
    assertEquals(ProviderSetupState.TEARING_DOWN, mapped[RegistrationState.UNREGISTERING])
    // The old WearablesUiState.isRegistered was REGISTERED || UNREGISTERING.
    assertEquals(
        setOf(RegistrationState.REGISTERED, RegistrationState.UNREGISTERING),
        mapped.filterValues { it.isSetUp }.keys,
    )
  }

  @Test
  fun onlySessionEndedByDeviceCountsAsADeviceStop() {
    // ENDED_BY_DEVICE becomes StopReason.GLASSES_STOP in the app; everything else is fatal,
    // matching the old StreamViewModel.
    val deviceStops =
        DeviceSessionError.entries.filter {
          it.toFailureReason() == CaptureFailureReason.ENDED_BY_DEVICE
        }
    assertEquals(listOf(DeviceSessionError.SESSION_ENDED_BY_DEVICE), deviceStops)
    assertTrue(
        StreamError.entries.none { it.toFailureReason() == CaptureFailureReason.ENDED_BY_DEVICE },
    )
  }

  @Test
  fun sessionErrorsMapToTheirCategories() {
    assertEquals(CaptureFailureReason.THERMAL, DeviceSessionError.THERMAL_CRITICAL.toFailureReason())
    assertEquals(CaptureFailureReason.THERMAL, DeviceSessionError.THERMAL_EMERGENCY.toFailureReason())
    assertEquals(CaptureFailureReason.BATTERY, DeviceSessionError.BATTERY_CRITICAL.toFailureReason())
    assertEquals(CaptureFailureReason.POWER, DeviceSessionError.PEAK_POWER_SHUTDOWN.toFailureReason())
    assertEquals(
        CaptureFailureReason.DEVICE_DISCONNECTED,
        DeviceSessionError.DEVICE_DISCONNECTED.toFailureReason(),
    )
    assertEquals(CaptureFailureReason.NOT_SET_UP, DeviceSessionError.NOT_REGISTERED.toFailureReason())
    assertEquals(
        CaptureFailureReason.UPDATE_REQUIRED,
        DeviceSessionError.DAT_APP_ON_THE_GLASSES_UPDATE_REQUIRED.toFailureReason(),
    )
    assertEquals(CaptureFailureReason.INTERNAL, DeviceSessionError.UNEXPECTED_ERROR.toFailureReason())
  }

  @Test
  fun knownFaultsHaveFriendlyCopyAndTheRestFallBackToTheSdkDescription() {
    assertEquals(R.string.meta_error_thermal, DeviceSessionError.THERMAL_EMERGENCY.messageRes())
    assertEquals(
        R.string.meta_error_glasses_not_registered,
        DeviceSessionError.NOT_REGISTERED.messageRes(),
    )
    assertEquals(R.string.meta_error_egoflow_update, DeviceSessionError.INSUFFICIENT_SDK_VERSION.messageRes())
    assertNull(DeviceSessionError.SESSION_ENDED_BY_DEVICE.messageRes())
    assertEquals(R.string.meta_error_hinge_closed, StreamError.HINGE_CLOSED.messageRes())
    assertEquals(R.string.meta_error_peak_power_limit, StreamError.PEAK_POWER_LIMIT.messageRes())
    assertNull(StreamError.CRITICAL_STREAM_ERROR.messageRes())
  }

  @Test
  fun deviceStatusKeepsTheHealthCardLabels() {
    assertEquals(
        CaptureStatus("RUNNING", CaptureStatus.Tone.ACTIVE),
        DeviceSessionState.STARTED.toDeviceStatus(),
    )
    assertEquals(
        CaptureStatus("PAUSED", CaptureStatus.Tone.PENDING),
        DeviceSessionState.PAUSED.toDeviceStatus(),
    )
    assertEquals(CaptureStatus.Tone.INACTIVE, DeviceSessionState.STOPPED.toDeviceStatus().tone)
    // Every state has a label.
    DeviceSessionState.entries.forEach { assertFalse(it.toDeviceStatus().label.isBlank()) }
  }

  @Test
  fun updateBannerCopyFollowsTheTwoFlags() {
    assertNull(updateRequiredMessageRes(firmware = false, glassesApp = false))
    assertEquals(
        R.string.meta_update_required_firmware_message,
        updateRequiredMessageRes(firmware = true, glassesApp = false),
    )
    assertEquals(
        R.string.meta_update_required_glasses_app_message,
        updateRequiredMessageRes(firmware = false, glassesApp = true),
    )
    assertEquals(
        R.string.meta_update_required_both_message,
        updateRequiredMessageRes(firmware = true, glassesApp = true),
    )
  }
}
