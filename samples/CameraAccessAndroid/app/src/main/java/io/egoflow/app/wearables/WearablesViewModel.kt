/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the license found in the
 * LICENSE file in the root directory of this source tree.
 * Modified in this repository for EgoFlow; see THIRD_PARTY_NOTICES.md.
 */

// WearablesViewModel - capture providers and app navigation
//
// Exposes every discovered CaptureProvider (setup state, active device, attention) to the UI
// and routes setup, teardown, attention actions, and capture starts to the provider the user
// picked. It never names a provider: everything comes from CaptureProviderRegistry.

package io.egoflow.app.wearables

import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.egoflow.app.auth.EgoFlowAuthClient
import io.egoflow.app.auth.EgoFlowLoginResult
import io.egoflow.app.capture.CaptureProviderRegistry
import io.egoflow.app.capture.CaptureProviderUiState
import io.egoflow.app.core.capture.api.CapturePermission
import io.egoflow.app.core.capture.api.CaptureProvider
import io.egoflow.app.core.capture.api.CaptureProviderId
import io.egoflow.app.core.capture.api.ProviderSetupState
import io.egoflow.app.settings.AuthPrefs
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class WearablesViewModel(application: Application) : AndroidViewModel(application) {
  companion object {
    private const val TAG = "WearablesViewModel"
    // Each transition overlay stays up for at least this long so a fast
    // start/stop doesn't flash a spinner for a single frame.
    private const val TRANSITION_MIN_VISIBLE_MS = 2_000L
  }

  private val _uiState = MutableStateFlow(WearablesUiState())
  val uiState: StateFlow<WearablesUiState> = _uiState.asStateFlow()

  private val authClient = EgoFlowAuthClient()

  private val captureProviders = CaptureProviderRegistry.get(application)

  // ----- Stream transition overlay -----
  //
  // A transition (STARTING/STOPPING) clears only once BOTH conditions hold:
  //  - the underlying work finished (transportWorkDone, set by StreamViewModel)
  //  - the minimum visible time elapsed (transitionMinElapsed, set by the timer)
  // This AND keeps the overlay on screen for at least TRANSITION_MIN_VISIBLE_MS
  // even when the work completes instantly. The timer runs in viewModelScope
  // (app-scoped), so it survives StreamViewModel being cleared mid-stop.
  private var transitionTimerJob: Job? = null
  private var transitionMinElapsed = false
  private var transitionWorkDone = false
  private var notificationPermissionWarningShown = false
  // A terminal failure observed while a transition overlay is up. When set, a
  // STARTING transition resolves by returning to device selection (instead of
  // staying on the stream screen) once the min-visible timer elapses -- so a
  // start that fails instantly still shows the start UI for the full window
  // rather than flashing back home.
  private var transitionFailed = false

  init {
    observeCaptureProviders()
  }

  // Provider flows hold defaults until the provider is activated (after runtime permissions),
  // so they can be observed from the start.
  private fun observeCaptureProviders() {
    val providers = captureProviders.providers
    if (providers.isEmpty()) return
    viewModelScope.launch {
      combine(providers.map { it.uiStateFlow() }) { it.toList() }
          .collect { current ->
            val previous = _uiState.value.providers.associateBy { it.id }
            // Finishing setup (for example registering glasses) shows the getting-started sheet.
            val finishedSetup =
                current.any {
                  previous[it.id]?.setupState == ProviderSetupState.SETTING_UP &&
                      it.setupState == ProviderSetupState.READY
                }
            _uiState.update {
              it.copy(
                  providers = current.toImmutableList(),
                  isGettingStartedSheetVisible = it.isGettingStartedSheetVisible || finishedSetup,
              )
            }
          }
    }
    providers.forEach { provider ->
      viewModelScope.launch { provider.notices.collect { setRecentError(it) } }
    }
  }

  private fun CaptureProvider.uiStateFlow(): Flow<CaptureProviderUiState> =
      combine(setupState, activeDevice, attention) { setupState, device, attention ->
        CaptureProviderUiState(descriptor, setupState, device, attention)
      }

  fun startSetup(providerId: CaptureProviderId, activity: Activity) {
    captureProviders[providerId]?.startSetup(activity)
  }

  fun startTeardown(providerId: CaptureProviderId, activity: Activity) {
    captureProviders[providerId]?.startTeardown(activity)
  }

  fun resolveAttention(providerId: CaptureProviderId, actionKey: String, activity: Activity) {
    captureProviders[providerId]?.resolveAttention(actionKey, activity)?.let { setRecentError(it) }
  }

  /** Checks the provider's capture permission, then moves to the stream screen for it. */
  fun startCapture(providerId: CaptureProviderId, activity: Activity) {
    val provider = captureProviders[providerId] ?: return
    viewModelScope.launch {
      when (val permission = provider.ensureCapturePermission(activity)) {
        CapturePermission.Granted -> {
          beginStreamStart()
          _uiState.update { it.copy(isStreaming = true, activeProviderId = providerId) }
        }
        is CapturePermission.Denied -> setRecentError(permission.message)
      }
    }
  }

  fun navigateToDeviceSelection() {
    // Also clears any active transition overlay -- this is the single exit used
    // by the normal stop path (after stopSession) and by every start-failure
    // path, so dismissing the overlay here covers both.
    transitionTimerJob?.cancel()
    _uiState.update {
      it.copy(isStreaming = false, activeProviderId = null, streamTransition = StreamTransition.NONE)
    }
  }

  // [Stream transition overlay lifecycle]
  // beginStreamStart/beginStreamStop arm the overlay + min-visible timer.
  // onStreamStarted/onStreamStopped report the work as done. The overlay
  // clears only once both the timer and the work have completed.

  private fun beginStreamStart() = startTransition(StreamTransition.STARTING)

  /** Call when the user taps Stop. Arms the STOPPING overlay; navigation back
   *  to device selection happens from [onStreamStopped] once teardown finishes. */
  fun beginStreamStop() = startTransition(StreamTransition.STOPPING)

  private fun startTransition(phase: StreamTransition) {
    transitionMinElapsed = false
    transitionWorkDone = false
    transitionFailed = false
    _uiState.update { it.copy(streamTransition = phase) }
    transitionTimerJob?.cancel()
    transitionTimerJob =
        viewModelScope.launch {
          delay(TRANSITION_MIN_VISIBLE_MS)
          transitionMinElapsed = true
          finishTransitionIfReady()
        }
  }

  /** Reported by StreamViewModel when the active transport session reaches
   *  Streaming (the start has succeeded). No-op unless a start is in progress. */
  fun onStreamStarted() {
    if (_uiState.value.streamTransition != StreamTransition.STARTING) return
    transitionWorkDone = true
    finishTransitionIfReady()
  }

  /** Reported by StreamViewModel once stopSession() has finished tearing the
   *  stream down. No-op unless a stop is in progress. */
  fun onStreamStopped() {
    if (_uiState.value.streamTransition != StreamTransition.STOPPING) return
    transitionWorkDone = true
    finishTransitionIfReady()
  }

  /** Reported by StreamViewModel when a start or an active stream fails
   *  terminally. If a transition overlay is showing (e.g. the STARTING start
   *  UI), keep it up until its min-visible window elapses before bouncing back
   *  to device selection, so a fast failure doesn't flash the start UI for a
   *  single frame. With no transition in progress (a mid-stream failure),
   *  return immediately. The user-facing error is surfaced by the caller. */
  fun onStreamFailed() {
    if (_uiState.value.streamTransition == StreamTransition.NONE) {
      navigateToDeviceSelection()
      return
    }
    transitionFailed = true
    transitionWorkDone = true
    finishTransitionIfReady()
  }

  private fun finishTransitionIfReady() {
    if (!transitionMinElapsed || !transitionWorkDone) return
    when (_uiState.value.streamTransition) {
      // Start finished. On success stay on StreamScreen (just drop the
      // overlay); on failure bounce back to device selection.
      StreamTransition.STARTING ->
          if (transitionFailed) {
            navigateToDeviceSelection()
          } else {
            _uiState.update { it.copy(streamTransition = StreamTransition.NONE) }
          }
      // Stop finished -- leave the stream and clear the overlay in one step.
      StreamTransition.STOPPING -> navigateToDeviceSelection()
      StreamTransition.NONE -> Unit
    }
  }

  fun showSettings() {
    _uiState.update { it.copy(isSettingsVisible = true) }
  }

  fun hideSettings() {
    _uiState.update { it.copy(isSettingsVisible = false) }
  }

  fun selectTab(tab: MainTab) {
    _uiState.update { it.copy(selectedTab = tab) }
  }

  fun clearRecentError() {
    _uiState.update { it.copy(recentError = null) }
  }

  fun setRecentError(error: String) {
    _uiState.update { it.copy(recentError = error) }
  }

  fun clearRecentSuccess() {
    _uiState.update { it.copy(recentSuccess = null) }
  }

  fun setRecentSuccess(message: String) {
    _uiState.update { it.copy(recentSuccess = message) }
  }

  fun onPermissionsResult(permissionsResult: Map<String, Boolean>, onAllGranted: () -> Unit) {
    val granted = permissionsResult.entries.all { it.value }
    _uiState.update { it.copy(canRegister = granted) }
    if (granted) {
      onAllGranted()
    } else {
      _uiState.update {
        it.copy(
            recentError =
                "Allow camera, microphone, and Bluetooth permissions to continue.",
        )
      }
    }
  }

  fun onNotificationPermissionResult(granted: Boolean) {
    _uiState.update { it.copy(hasNotificationPermission = granted) }
    if (!granted && !notificationPermissionWarningShown) {
      notificationPermissionWarningShown = true
      setRecentError("Allow notifications in system settings to see active streaming status.")
    }
  }

  fun showGettingStartedSheet() {
    _uiState.update { it.copy(isGettingStartedSheetVisible = true) }
  }

  fun hideGettingStartedSheet() {
    _uiState.update { it.copy(isGettingStartedSheetVisible = false) }
  }

  fun login(
      baseUrl: String,
      userId: String,
      password: String,
      rememberMe: Boolean,
  ) {
    _uiState.update { it.copy(isLoginLoading = true) }
    viewModelScope.launch {
      val result = authClient.login(baseUrl, userId, password)
      when (result) {
        is EgoFlowLoginResult.Success -> {
          AuthPrefs.saveLogin(
              apiBaseUrl = baseUrl.trim(),
              userId = result.userId,
              password = password.trim(),
              rememberMe = rememberMe,
              displayName = result.displayName.orEmpty(),
          )
          _uiState.update { it.copy(isLoggedIn = true, isLoginLoading = false) }
        }
        is EgoFlowLoginResult.Failure -> {
          setRecentError(result.message)
          _uiState.update { it.copy(isLoginLoading = false) }
        }
      }
    }
  }

  fun logout() {
    AuthPrefs.clearLogin()
    _uiState.update { it.copy(isLoggedIn = false) }
  }
}
