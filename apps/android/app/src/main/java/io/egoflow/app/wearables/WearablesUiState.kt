/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the license found in the
 * LICENSE file in the root directory of this source tree.
 * Modified in this repository for EgoFlow; see THIRD_PARTY_NOTICES.md.
 */

// WearablesUiState - capture provider and navigation state for the UI layer

package io.egoflow.app.wearables

import io.egoflow.app.capture.CaptureProviderUiState
import io.egoflow.app.core.capture.api.CaptureProviderId
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

data class WearablesUiState(
    // Every discovered capture provider, in display order.
    val providers: ImmutableList<CaptureProviderUiState> = persistentListOf(),
    // The provider of the stream being started or running; null when not streaming.
    val activeProviderId: CaptureProviderId? = null,
    val recentError: String? = null,
    val recentSuccess: String? = null,
    val isStreaming: Boolean = false,
    val isGettingStartedSheetVisible: Boolean = false,
    val canRegister: Boolean = false,
    val isSettingsVisible: Boolean = false,
    val isLoggedIn: Boolean = false,
    val isLoginLoading: Boolean = false,
    val hasNotificationPermission: Boolean = true,
    val selectedTab: MainTab = MainTab.RECORD,
    // Full-screen transition overlay shown while a stream is spinning up or
    // tearing down. Driven by WearablesViewModel; cleared once the underlying
    // work completes (and a minimum visible time has elapsed). See
    // StreamTransitionOverlay.
    val streamTransition: StreamTransition = StreamTransition.NONE,
)

enum class MainTab {
  REPO,
  RECORD,
  SETTINGS,
}

// Phase of the full-screen stream transition overlay.
//  STARTING -- shown from a provider's start button until the active
//              transport session reaches Streaming (or the start fails).
//  STOPPING -- shown from "Stop" until stopSession() has safely torn down.
//  NONE     -- no overlay.
enum class StreamTransition {
  NONE,
  STARTING,
  STOPPING,
}
