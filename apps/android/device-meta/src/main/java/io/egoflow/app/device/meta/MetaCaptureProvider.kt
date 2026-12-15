/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the license found in the
 * LICENSE file in the root directory of this source tree.
 * Modified in this repository for EgoFlow; see THIRD_PARTY_NOTICES.md.
 */

// Registration, device discovery, compatibility, and permission handling for Meta glasses,
// moved here from the app's WearablesViewModel and MainActivity so the app no longer imports
// the Meta Wearables SDK.

package io.egoflow.app.device.meta

import android.app.Activity
import android.content.Context
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistryOwner
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.AutoDeviceSelector
import com.meta.wearable.dat.core.selectors.DeviceSelector
import com.meta.wearable.dat.core.types.DeviceCompatibility
import com.meta.wearable.dat.core.types.DeviceIdentifier
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.meta.wearable.dat.core.types.RegistrationState
import io.egoflow.app.core.capture.api.AttentionAction
import io.egoflow.app.core.capture.api.CaptureCapabilities
import io.egoflow.app.core.capture.api.CaptureConfig
import io.egoflow.app.core.capture.api.CaptureDevice
import io.egoflow.app.core.capture.api.CaptureFailureReason
import io.egoflow.app.core.capture.api.CaptureFrameSink
import io.egoflow.app.core.capture.api.CapturePermission
import io.egoflow.app.core.capture.api.CaptureProvider
import io.egoflow.app.core.capture.api.CaptureProviderDeps
import io.egoflow.app.core.capture.api.CaptureProviderDescriptor
import io.egoflow.app.core.capture.api.CaptureProviderFactory
import io.egoflow.app.core.capture.api.CaptureProviderId
import io.egoflow.app.core.capture.api.CaptureQuality
import io.egoflow.app.core.capture.api.CaptureResolution
import io.egoflow.app.core.capture.api.CaptureSession
import io.egoflow.app.core.capture.api.CaptureStartException
import io.egoflow.app.core.capture.api.ProviderAttention
import io.egoflow.app.core.capture.api.ProviderSetup
import io.egoflow.app.core.capture.api.ProviderSetupState
import io.egoflow.app.core.transport.api.VideoCodec
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class MetaCaptureProviderFactory : CaptureProviderFactory {
  override fun create(deps: CaptureProviderDeps): CaptureProvider =
      MetaCaptureProvider(deps.context)
}

class MetaCaptureProvider internal constructor(private val context: Context) : CaptureProvider {
  companion object {
    private const val TAG = "MetaCaptureProvider"
    val ID = CaptureProviderId("meta")
    private const val ACTION_FIRMWARE_UPDATE = "firmware_update"
    private const val ACTION_GLASSES_APP_UPDATE = "glasses_app_update"
  }

  override val descriptor =
      CaptureProviderDescriptor(
          id = ID,
          displayName = context.getString(R.string.meta_display_name),
          startActionLabel = context.getString(R.string.meta_start_action),
          backendDeviceType = "meta_glasses_android",
          foregroundServiceType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
          displayOrder = 0,
          capabilities =
              CaptureCapabilities(
                  encodedVideo = setOf(VideoCodec.HEVC),
                  photo = true,
                  // DAT StreamConfiguration video qualities, portrait.
                  qualities =
                      mapOf(
                          CaptureQuality.LOW to CaptureResolution(360, 640),
                          CaptureQuality.MEDIUM to CaptureResolution(504, 896),
                          CaptureQuality.HIGH to CaptureResolution(720, 1280),
                      ),
              ),
          setup =
              ProviderSetup(
                  actionLabel = context.getString(R.string.meta_setup_action),
                  hint = context.getString(R.string.meta_setup_hint),
              ),
      )

  // Provider state outlives any screen, so it runs on its own app-lifetime scope.
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  private val _setupState = MutableStateFlow(ProviderSetupState.UNAVAILABLE)
  override val setupState: StateFlow<ProviderSetupState> = _setupState.asStateFlow()

  private val _activeDevice = MutableStateFlow<CaptureDevice?>(null)
  override val activeDevice: StateFlow<CaptureDevice?> = _activeDevice.asStateFlow()

  private val _attention = MutableStateFlow<List<ProviderAttention>>(emptyList())
  override val attention: StateFlow<List<ProviderAttention>> = _attention.asStateFlow()

  private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 8)
  override val notices: Flow<String> = _notices.asSharedFlow()

  // AutoDeviceSelector picks the first available wearable. Lazy because it requires
  // Wearables.initialize() to have run first.
  internal val deviceSelector: DeviceSelector by lazy { AutoDeviceSelector() }

  private var activated = false
  private val deviceMonitoringJobs = mutableMapOf<DeviceIdentifier, Job>()
  private val deviceCompatibility = mutableMapOf<DeviceIdentifier, DeviceCompatibility>()
  private var firmwareUpdateRequired = false
  private var glassesAppUpdateRequired = false

  private val permissionMutex = Mutex()

  override fun activate(activity: Activity) {
    if (activated) return
    activated = true
    Wearables.initialize(activity).onFailure { error, _ ->
      Log.e(TAG, "Wearables.initialize failed: $error")
    }
    startMonitoring()
  }

  private fun startMonitoring() {
    scope.launch {
      deviceSelector.activeDeviceFlow().collect { device ->
        _activeDevice.value = device?.let { CaptureDevice(id = it.identifier) }
      }
    }
    // React to registration changes (registered, unregistered, ...).
    scope.launch {
      Wearables.registrationState.collect { _setupState.value = it.toSetupState() }
    }
    // DAT can reject registration without opening Meta AI (for example, UNAUTHORIZED).
    scope.launch {
      Wearables.registrationErrorStream.collect { error ->
        _notices.tryEmit(error.getLocalizedDescription(context))
      }
    }
    // Updates when devices are discovered, connected, or disconnected.
    scope.launch { Wearables.devices.collect { monitorDeviceCompatibility(it) } }
  }

  private fun monitorDeviceCompatibility(devices: Set<DeviceIdentifier>) {
    // Stop monitoring devices that are no longer in the list.
    val removedDevices = deviceMonitoringJobs.keys - devices
    removedDevices.forEach { deviceId ->
      deviceMonitoringJobs.remove(deviceId)?.cancel()
      deviceCompatibility.remove(deviceId)
    }
    updateFirmwareUpdateRequired()

    // Start monitoring only the new devices.
    val newDevices = devices - deviceMonitoringJobs.keys
    newDevices.forEach { deviceId ->
      deviceMonitoringJobs[deviceId] =
          scope.launch {
            Wearables.devicesMetadata[deviceId]?.collect { metadata ->
              deviceCompatibility[deviceId] = metadata.compatibility
              updateFirmwareUpdateRequired()
            }
          }
    }
  }

  private fun updateFirmwareUpdateRequired() {
    firmwareUpdateRequired =
        deviceCompatibility.values.any { it == DeviceCompatibility.DEVICE_UPDATE_REQUIRED }
    publishAttention()
  }

  /** Set by a session when the SDK reports that the DAT app on the glasses must be updated. */
  internal fun setGlassesAppUpdateRequired(required: Boolean) {
    glassesAppUpdateRequired = required
    publishAttention()
  }

  internal val isUpdateRequired: Boolean
    get() = firmwareUpdateRequired || glassesAppUpdateRequired

  internal val isRegistered: Boolean
    get() = Wearables.registrationState.value == RegistrationState.REGISTERED

  private fun publishAttention() {
    val messageRes = updateRequiredMessageRes(firmwareUpdateRequired, glassesAppUpdateRequired)
    _attention.value =
        if (messageRes == null) {
          emptyList()
        } else {
          listOf(
              ProviderAttention(
                  title = context.getString(R.string.meta_update_required_title),
                  message = context.getString(messageRes),
                  actions =
                      buildList {
                        if (firmwareUpdateRequired) {
                          add(
                              AttentionAction(
                                  ACTION_FIRMWARE_UPDATE,
                                  context.getString(R.string.meta_update_firmware_action),
                              ),
                          )
                        }
                        if (glassesAppUpdateRequired) {
                          add(
                              AttentionAction(
                                  ACTION_GLASSES_APP_UPDATE,
                                  context.getString(R.string.meta_update_glasses_app_action),
                              ),
                          )
                        }
                      },
                  blocksCapture = true,
              ),
          )
        }
  }

  override fun startSetup(activity: Activity) {
    Wearables.startRegistration(activity)
  }

  override fun startTeardown(activity: Activity) {
    Wearables.startUnregistration(activity)
  }

  override fun resolveAttention(actionKey: String, activity: Activity): String? {
    val result =
        when (actionKey) {
          ACTION_FIRMWARE_UPDATE -> Wearables.openFirmwareUpdate(activity)
          ACTION_GLASSES_APP_UPDATE -> Wearables.openDATGlassesAppUpdate(activity)
          else -> return null
        }
    var message: String? = null
    result.onFailure { error, _ -> message = error.description }
    return message
  }

  override suspend fun ensureCapturePermission(activity: Activity): CapturePermission {
    val permission = Permission.CAMERA // The glasses camera permission is required for streaming.
    val result = Wearables.checkPermissionStatus(permission)
    var checkError: String? = null
    result.onFailure { error, _ -> checkError = error.description }
    checkError?.let {
      return CapturePermission.Denied(context.getString(R.string.meta_permission_check_failed, it))
    }
    if (result.getOrNull() == PermissionStatus.Granted) return CapturePermission.Granted

    return when (requestPermission(activity, permission)) {
      PermissionStatus.Granted -> CapturePermission.Granted
      else -> CapturePermission.Denied(context.getString(R.string.meta_permission_denied))
    }
  }

  // Registers a one-off launcher on the activity's result registry instead of in onCreate, so
  // the app does not need to know about Meta's permission contract.
  private suspend fun requestPermission(
      activity: Activity,
      permission: Permission,
  ): PermissionStatus {
    val registryOwner =
        activity as? ActivityResultRegistryOwner ?: return PermissionStatus.Denied
    return permissionMutex.withLock {
      suspendCancellableCoroutine { continuation ->
        var registered: ActivityResultLauncher<Permission>? = null
        val launcher =
            registryOwner.activityResultRegistry.register(
                "meta-wearables-permission-${UUID.randomUUID()}",
                Wearables.RequestPermissionContract(),
            ) { result ->
              registered?.unregister()
              if (continuation.isActive) {
                continuation.resume(result.getOrDefault(PermissionStatus.Denied))
              }
            }
        registered = launcher
        continuation.invokeOnCancellation { launcher.unregister() }
        launcher.launch(permission)
      }
    }
  }

  override fun openSession(config: CaptureConfig, sink: CaptureFrameSink): CaptureSession {
    // Registration can change between the permission prompt and the start.
    if (!isRegistered) {
      throw CaptureStartException(
          CaptureFailureReason.NOT_SET_UP,
          context.getString(R.string.meta_error_glasses_not_registered),
      )
    }
    return MetaCaptureSession(
            context = context,
            provider = this,
            deviceSelector = deviceSelector,
            config = config,
            sink = sink,
        )
        .also { it.start() }
  }
}
