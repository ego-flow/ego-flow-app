package io.egoflow.app.capture

import io.egoflow.app.core.capture.api.CaptureCapabilities
import io.egoflow.app.core.capture.api.CaptureDevice
import io.egoflow.app.core.capture.api.CaptureFailureReason
import io.egoflow.app.core.capture.api.CaptureProviderDescriptor
import io.egoflow.app.core.capture.api.CaptureProviderId
import io.egoflow.app.core.capture.api.CaptureQuality
import io.egoflow.app.core.capture.api.CaptureResolution
import io.egoflow.app.core.capture.api.ProviderAttention
import io.egoflow.app.core.capture.api.ProviderSetup
import io.egoflow.app.core.capture.api.ProviderSetupState
import io.egoflow.app.core.transport.api.StopReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureProviderUiTest {
  private fun descriptor(
      name: String,
      setup: ProviderSetup? = null,
      capabilities: CaptureCapabilities = CaptureCapabilities(),
  ) =
      CaptureProviderDescriptor(
          id = CaptureProviderId(name),
          displayName = name,
          startActionLabel = "Start",
          backendDeviceType = name,
          foregroundServiceType = 0,
          displayOrder = 0,
          capabilities = capabilities,
          setup = setup,
      )

  private val glasses = descriptor("Glasses", setup = ProviderSetup("Connect"))
  private val camera = descriptor("Camera")
  private val device = CaptureDevice("d")

  @Test
  fun aPairedDeviceMustBeSetUpReachableAndUnblockedToStart() {
    val ready = CaptureProviderUiState(glasses, ProviderSetupState.READY, device, emptyList())
    assertTrue(ready.canStart)
    assertTrue(ready.isPairedDevice)
    assertFalse(ready.needsSetup)

    val notPaired = ready.copy(setupState = ProviderSetupState.NEEDS_SETUP)
    assertTrue(notPaired.needsSetup)
    assertFalse(notPaired.canStart)
    assertFalse(notPaired.isPairedDevice)

    assertFalse("no active device", ready.copy(activeDevice = null).canStart)
    val blocked = ProviderAttention("Update required", "Update first", blocksCapture = true)
    assertFalse("blocking attention", ready.copy(attention = listOf(blocked)).canStart)
    val advisory = ProviderAttention("Heads up", "Just so you know")
    assertTrue("advisory attention", ready.copy(attention = listOf(advisory)).canStart)
  }

  @Test
  fun aSourceWithoutSetupIsNeverAPairedDevice() {
    val state = CaptureProviderUiState(camera, ProviderSetupState.READY, device, emptyList())
    assertTrue(state.canStart)
    assertFalse(state.needsSetup)
    assertFalse(state.isPairedDevice)
  }

  @Test
  fun onlyADeviceEndedCaptureIsReportedAsAGlassesStop() {
    assertEquals(StopReason.GLASSES_STOP, CaptureFailureReason.ENDED_BY_DEVICE.toStopReason())
    CaptureFailureReason.entries
        .filter { it != CaptureFailureReason.ENDED_BY_DEVICE }
        .forEach { assertEquals(it.name, StopReason.FATAL_ERROR, it.toStopReason()) }
  }

  @Test
  fun videoQualityCopyComesFromCapabilities() {
    val selectable =
        descriptor(
            "Meta glasses",
            capabilities =
                CaptureCapabilities(
                    qualities =
                        mapOf(
                            CaptureQuality.LOW to CaptureResolution(360, 640),
                            CaptureQuality.HIGH to CaptureResolution(720, 1280),
                        ),
                ),
        )
    val fixed =
        descriptor(
            "Phone camera",
            capabilities = CaptureCapabilities(fixedResolution = CaptureResolution(480, 640)),
        )

    assertEquals(
        "Meta glasses only. Phone camera is fixed at 480x640.",
        videoQualityDescription(listOf(selectable, fixed)),
    )
    assertNull("applies to every source", videoQualityDescription(listOf(selectable)))
    assertTrue(hasSelectableVideoQuality(listOf(selectable, fixed)))
    assertFalse(hasSelectableVideoQuality(listOf(fixed)))
    assertEquals("720x1280", videoQualityResolutionLabel(listOf(selectable, fixed), CaptureQuality.HIGH))
    assertNull(videoQualityResolutionLabel(listOf(selectable, fixed), CaptureQuality.MEDIUM))
  }
}
