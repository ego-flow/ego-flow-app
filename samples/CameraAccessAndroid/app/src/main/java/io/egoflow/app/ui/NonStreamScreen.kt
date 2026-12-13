/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the license found in the
 * LICENSE file in the root directory of this source tree.
 * Modified in this repository for EgoFlow; see THIRD_PARTY_NOTICES.md.
 */

package io.egoflow.app.ui

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.CircleAlert
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Unplug
import io.egoflow.app.R
import io.egoflow.app.capture.CaptureProviderUiState
import io.egoflow.app.core.capture.api.ProviderSetupState
import io.egoflow.app.ui.theme.LocalEgoFlowColors
import io.egoflow.app.wearables.WearablesViewModel
import kotlinx.coroutines.launch

// Amber pair for the "update required" banner -- fixed so it stays legible in either theme,
// mirroring the reference CameraAccess sample.
private val AttentionBackground = Color(0xFFFFF4D6)
private val AttentionForeground = Color(0xFF8A4B00)

/**
 * The Record tab before a stream starts. Renders every capture provider from data: a start (or
 * setup) button each, a connection card and Disconnect action for each paired device, and the
 * providers' attention banners. No provider is named here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NonStreamScreen(
    viewModel: WearablesViewModel,
    repository: RecordRepositorySummary?,
    onOpenRepositories: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val gettingStartedSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var disconnectTarget by remember { mutableStateOf<CaptureProviderUiState?>(null) }
    val activity = LocalActivity.current
    val context = LocalContext.current
    val providers = uiState.providers
    val pairedDevices = providers.filter { it.isPairedDevice }
    val setupHint = providers
        .filter { it.needsSetup }
        .mapNotNull { it.descriptor.setup?.hint }
        .joinToString("\n")
        .ifEmpty { null }

    fun withActivity(action: (Activity) -> Unit) {
        activity?.let(action)
            ?: Toast.makeText(context, "Activity not available", Toast.LENGTH_SHORT).show()
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp)
                .padding(bottom = if (setupHint != null) 148.dp else 132.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (pairedDevices.isNotEmpty()) {
                Spacer(modifier = Modifier.size(32.dp))
            }
            pairedDevices.forEach { provider ->
                DeviceConnectionStatus(
                    deviceName = provider.descriptor.displayName,
                    isReady = provider.activeDevice != null,
                )
            }
            RecordSettingsPanel(
                repository = repository,
                streamingActive = uiState.isStreaming,
                onOpenRepositories = onOpenRepositories,
                captureProviders = providers.map { it.descriptor },
            )
            providers.forEach { provider ->
                provider.attention.forEach { attention ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AttentionBanner(title = attention.title, message = attention.message)
                        attention.actions.forEach { action ->
                            PillButton(
                                label = action.label,
                                onClick = {
                                    withActivity {
                                        viewModel.resolveAttention(provider.id, action.key, it)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }

        if (pairedDevices.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 16.dp, end = 16.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                pairedDevices.forEach { provider ->
                    DisconnectButton(
                        label = if (pairedDevices.size == 1) {
                            stringResource(R.string.unregister_button_title)
                        } else {
                            "${stringResource(R.string.unregister_button_title)} ${provider.descriptor.displayName}"
                        },
                        onClick = { disconnectTarget = provider },
                        enabled = provider.setupState == ProviderSetupState.READY,
                    )
                }
            }
        }

        RecordStartActions(
            actions = providers.map { provider ->
                val setup = provider.descriptor.setup
                if (provider.needsSetup && setup != null) {
                    RecordStartAction(
                        label = setup.actionLabel,
                        enabled = true,
                        onClick = { withActivity { viewModel.startSetup(provider.id, it) } },
                    )
                } else {
                    RecordStartAction(
                        label = provider.descriptor.startActionLabel,
                        enabled = provider.canStart,
                        onClick = { withActivity { viewModel.startCapture(provider.id, it) } },
                    )
                }
            },
            modifier = Modifier.align(Alignment.BottomCenter),
            message = setupHint,
        )

        if (uiState.isGettingStartedSheetVisible) {
            ModalBottomSheet(
                onDismissRequest = { viewModel.hideGettingStartedSheet() },
                sheetState = gettingStartedSheetState,
            ) {
                GettingStartedSheetContent(
                    onContinue = {
                        scope.launch {
                            gettingStartedSheetState.hide()
                            viewModel.hideGettingStartedSheet()
                        }
                    },
                )
            }
        }

        disconnectTarget?.let { provider ->
            val deviceName = provider.descriptor.displayName
            AlertDialog(
                onDismissRequest = { disconnectTarget = null },
                title = { Text("Disconnect $deviceName?") },
                text = {
                    Text("This unregisters $deviceName from the app. You'll need to reconnect before you can stream again.")
                },
                confirmButton = {
                    TextButton(onClick = {
                        withActivity { viewModel.startTeardown(provider.id, it) }
                        disconnectTarget = null
                    }) {
                        Text(stringResource(R.string.unregister_button_title), color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { disconnectTarget = null }) { Text("Cancel") }
                },
            )
        }
    }
}

@Composable
private fun AttentionBanner(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(AttentionBackground)
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = Lucide.CircleAlert,
            contentDescription = null,
            tint = AttentionForeground,
            modifier = Modifier.size(24.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = AttentionForeground,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = AttentionForeground,
            )
        }
    }
}

@Composable
private fun DeviceConnectionStatus(
    deviceName: String,
    isReady: Boolean,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalEgoFlowColors.current
    val dotColor = if (isReady) statusColors.statusGreen else statusColors.statusYellow
    val title = if (isReady) "$deviceName connected" else "Waiting for $deviceName"
    val detail = if (isReady) {
        "Ready to start recording from $deviceName."
    } else {
        "Keep $deviceName nearby and active before starting."
    }
    val cardShape = RoundedCornerShape(16.dp)
    val transition = rememberInfiniteTransition(label = "device-status")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse",
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, dotColor.copy(alpha = 0.35f), cardShape)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .graphicsLayer { alpha = 0.2f + pulse * 0.35f }
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                ),
            )
            Text(
                text = detail,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
            )
        }
    }
}

@Composable
private fun DisconnectButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(20.dp)
    val contentColor = if (enabled) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, contentColor.copy(alpha = 0.5f), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = Lucide.Unplug,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            color = contentColor,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}

@Composable
private fun GettingStartedSheetContent(onContinue: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.getting_started_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.getting_started_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            StepItem(
                number = 1,
                title = stringResource(R.string.getting_started_step_repo_title),
                description = stringResource(R.string.getting_started_step_repo_desc),
            )
            StepItem(
                number = 2,
                title = stringResource(R.string.getting_started_step_live_title),
                description = stringResource(R.string.getting_started_step_live_desc),
            )
            StepItem(
                number = 3,
                title = stringResource(R.string.getting_started_step_photo_title),
                description = stringResource(R.string.getting_started_step_photo_desc),
            )
        }

        PillButton(
            label = stringResource(R.string.getting_started_continue),
            onClick = onContinue,
            modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
        )
    }
}

@Composable
private fun StepItem(
    number: Int,
    title: String,
    description: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = number.toString(),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimary,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
