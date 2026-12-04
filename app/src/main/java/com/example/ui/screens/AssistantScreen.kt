package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PhoneLocked
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.data.local.MessageEntity
import com.example.model.DownloadStatus
import com.example.model.LlmEngineStatus
import com.example.model.ModelType
import com.example.ui.EchoVaultUiState
import com.example.ui.components.AcousticOrb
import com.example.ui.theme.MonoTelemetryStyle
import com.example.voice.AssistantPipelineState

@Composable
fun AssistantScreen(
    uiState: EchoVaultUiState,
    onStartVoiceTurn: () -> Unit,
    onStopVoiceTurn: () -> Unit,
    onStopSpeaking: () -> Unit,
    onToggleBackgroundService: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onSubmitText: (String, Boolean) -> Unit,
    onNewConversation: () -> Unit,
    onDownloadStarterBundle: (Boolean) -> Unit,
    onNavigateToModels: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var textPrompt by remember { mutableStateOf("") }
    var pendingActionAfterPerm by remember { mutableStateOf<(() -> Unit)?>(null) }

    var hasPromptedNotifications by remember { mutableStateOf(false) }

    val requiredPermissions = remember {
        buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasPromptedNotifications = true
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        if (micGranted) {
            pendingActionAfterPerm?.invoke()
        }
        pendingActionAfterPerm = null
    }

    fun runWithMicPermission(action: () -> Unit) {
        val micGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPromptedNotifications || ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        if (micGranted && notifGranted) {
            action()
        } else {
            pendingActionAfterPerm = action
            permissionLauncher.launch(requiredPermissions)
        }
    }

    val hasAnyLlm = uiState.downloadedModels.any { it.type == ModelType.LLM.name && it.isReady }
    val hasAnyStt = uiState.downloadedModels.any { it.type == ModelType.STT.name && it.isReady }
    val listState = rememberLazyListState()

    LaunchedEffect(uiState.activeMessages.size, uiState.pipelineState) {
        val targetIndex = (uiState.activeMessages.size - 1).coerceAtLeast(0)
        if (uiState.activeMessages.isNotEmpty()) {
            listState.animateScrollToItem(targetIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize()
        ) {
            Spacer(modifier = Modifier.height(8.dp))

            // Top Privacy & Active Model Status Bar
            TopStatusHeader(
                llmStatus = uiState.llmStatus,
                isSttReady = uiState.isSttModelLoaded,
                strictOfflineLock = uiState.prefs.strictOfflineLock,
                onNewConversation = onNewConversation,
                onNavigateToModels = onNavigateToModels
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Screen-Off & Multi-App Background Voice Mode Strip
            ScreenOffControlCard(
                isBackgroundActive = uiState.isBackgroundServiceActive,
                wakeWordEnabled = uiState.prefs.wakeWordInBackground,
                wakePhrase = uiState.prefs.wakePhrase,
                onToggle = { runWithMicPermission(onToggleBackgroundService) }
            )

            AnimatedVisibility(
                visible = !uiState.isBatteryUnrestricted &&
                    (uiState.isBackgroundServiceActive || uiState.prefs.handsFreeContinuous)
            ) {
                Column {
                    Spacer(modifier = Modifier.height(8.dp))
                    BatteryShieldCard(onOpenBatterySettings = onOpenBatterySettings)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            val isAnyDownloading = uiState.downloads.values.any {
                it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.EXTRACTING
            }

            // Center Area: Transcript or Starter Hero
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                if (!hasAnyLlm || !hasAnyStt) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            StarterSetupCard(
                                hasLlm = hasAnyLlm,
                                hasStt = hasAnyStt,
                                isDownloading = isAnyDownloading,
                                onDownloadBalanced = { onDownloadStarterBundle(false) },
                                onDownloadUltraLight = { onDownloadStarterBundle(true) },
                                onOpenModelHub = onNavigateToModels
                            )
                        }
                        items(uiState.activeMessages, key = { it.id }) { message ->
                            MessageBubble(message = message)
                        }
                    }
                } else if (uiState.activeMessages.isEmpty() &&
                    uiState.pipelineState is AssistantPipelineState.Idle
                ) {
                    EmptyVoiceHero(
                        activeModelName = (uiState.llmStatus as? LlmEngineStatus.Ready)?.modelName
                            ?: "Offline Brain Ready"
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(uiState.activeMessages, key = { it.id }) { msg ->
                            MessageBubble(message = msg)
                        }

                        // Live streaming state bubble
                        when (val state = uiState.pipelineState) {
                            is AssistantPipelineState.Listening -> {
                                item(key = "live_listening") {
                                    LiveTranscriptCard(
                                        label = "Listening Offline…",
                                        text = state.partialTranscript.ifBlank { "Speak your question aloud…" },
                                        isAccent = true
                                    )
                                }
                            }
                            is AssistantPipelineState.Thinking -> {
                                item(key = "live_thinking") {
                                    LiveTranscriptCard(
                                        label = "Thinking On-Device…",
                                        text = state.partialReply.ifBlank { "Generating private offline response…" },
                                        isAccent = false
                                    )
                                }
                            }
                            else -> Unit
                        }
                    }
                }
            }

            // Error callout if any
            AnimatedVisibility(visible = uiState.pipelineState is AssistantPipelineState.Error) {
                val errMsg = (uiState.pipelineState as? AssistantPipelineState.Error)?.message.orEmpty()
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp)
                        .border(1.dp, MaterialTheme.colorScheme.error, MaterialTheme.shapes.medium)
                ) {
                    Text(
                        text = errMsg,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // Voice Dock & Text Fallback Bar
            VoiceControlDock(
                pipelineState = uiState.pipelineState,
                micAmplitude = uiState.micAmplitude,
                textPrompt = textPrompt,
                onTextPromptChange = { textPrompt = it },
                onMicClick = {
                    runWithMicPermission {
                        when (uiState.pipelineState) {
                            is AssistantPipelineState.Listening -> onStopVoiceTurn()
                            is AssistantPipelineState.Speaking -> onStopSpeaking()
                            else -> onStartVoiceTurn()
                        }
                    }
                },
                onStopSpeaking = onStopSpeaking,
                onSendText = {
                    if (textPrompt.isNotBlank()) {
                        onSubmitText(textPrompt, true)
                        textPrompt = ""
                    }
                }
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun TopStatusHeader(
    llmStatus: LlmEngineStatus,
    isSttReady: Boolean,
    strictOfflineLock: Boolean,
    onNewConversation: () -> Unit,
    onNavigateToModels: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Surface(
            onClick = onNavigateToModels,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
            modifier = Modifier
                .weight(1f, fill = false)
                .testTag("offline_status_pill")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = "Offline privacy lock",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                val modelLabel = when (llmStatus) {
                    is LlmEngineStatus.Ready -> llmStatus.modelName
                    is LlmEngineStatus.Loading -> "Loading ${llmStatus.modelName}…"
                    is LlmEngineStatus.Error -> "Model Error"
                    LlmEngineStatus.Unloaded -> "No Brain Model"
                }
                val sttBadge = if (isSttReady) "Ear Ready" else "No Ear"
                Text(
                    text = if (strictOfflineLock) "$modelLabel • $sttBadge" else "$modelLabel (Net Unlocked)",
                    style = MonoTelemetryStyle,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        IconButton(
            onClick = onNewConversation,
            modifier = Modifier
                .size(48.dp)
                .testTag("new_conversation_button")
        ) {
            Icon(
                imageVector = Icons.Rounded.AddComment,
                contentDescription = "Start new offline conversation",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ScreenOffControlCard(
    isBackgroundActive: Boolean,
    wakeWordEnabled: Boolean,
    wakePhrase: String,
    onToggle: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (isBackgroundActive) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
        },
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = if (isBackgroundActive) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                } else {
                    MaterialTheme.colorScheme.outline
                },
                shape = MaterialTheme.shapes.medium
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.PhoneLocked,
                contentDescription = "Screen-off and other apps voice mode",
                tint = if (isBackgroundActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isBackgroundActive) {
                        "Background & Screen-Off Active"
                    } else {
                        "Background, Screen-Off & Other Apps"
                    },
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = if (isBackgroundActive) {
                        if (wakeWordEnabled) {
                            "Say \"$wakePhrase\" + question while screen is off or in other apps"
                        } else {
                            "Voice-to-voice stays active with screen off or using other apps"
                        }
                    } else {
                        "Keep offline voice-to-voice working in other apps or screen off"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Switch(
                checked = isBackgroundActive,
                onCheckedChange = { onToggle() },
                modifier = Modifier.testTag("screen_off_mode_switch")
            )
        }
    }
}

@Composable
private fun BatteryShieldCard(
    onOpenBatterySettings: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.65f),
                shape = MaterialTheme.shapes.medium
            )
            .testTag("battery_shield_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.BatteryAlert,
                contentDescription = "Battery optimization warning for long screen-off voice",
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Unrestricted Battery Recommended",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = "Allow Unrestricted battery for EchoVault so offline answers never pause after 30 minutes screen-off.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            FilledTonalButton(
                onClick = onOpenBatterySettings,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("open_battery_settings_button")
            ) {
                Text("Unrestrict")
            }
        }
    }
}

@Composable
private fun StarterSetupCard(
    hasLlm: Boolean,
    hasStt: Boolean,
    isDownloading: Boolean,
    onDownloadBalanced: () -> Unit,
    onDownloadUltraLight: () -> Unit,
    onOpenModelHub: () -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.large)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(132.dp)
            ) {
                Image(
                    painter = painterResource(id = R.drawable.img_voice_vault_hero_1796122114947),
                    contentDescription = "EchoVault offline acoustic engine",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    Color.Transparent,
                                    MaterialTheme.colorScheme.surface
                                )
                            )
                        )
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                ) {
                    Text(
                        text = "PRIVACY-FIRST OFFLINE SETUP",
                        style = MonoTelemetryStyle,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Download Low-GB Offline Voice & AI",
                    style = MaterialTheme.typography.titleLarge
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = buildString {
                        if (!hasStt && !hasLlm) {
                            append("Get the 128 MB accurate English speech ear plus a compact on-device Q&A brain, or pick Indian/High-Accuracy voice models in Model Hub.")
                        } else if (!hasStt) {
                            append("Your offline brain model is ready. Download an offline Voice Ear (US, Indian, or High-Accuracy) in Model Hub for screen-off voice capture.")
                        } else {
                            append("Your offline voice ear is ready. Pick a low-GB on-device brain model or link your own in Model Hub.")
                        }
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(14.dp))

                Button(
                    onClick = onDownloadBalanced,
                    enabled = !isDownloading,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("download_recommended_bundle_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CloudDownload,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isDownloading) {
                            "Downloading in Model Hub…"
                        } else {
                            "Recommended: Qwen2.5 0.5B + Accurate Voice (678 MB)"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onDownloadUltraLight,
                        enabled = !isDownloading,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("download_ultralight_bundle_button")
                    ) {
                        Text("Ultra-Light (207 MB)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onOpenModelHub,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("open_model_hub_button")
                    ) {
                        Text("Link / Custom", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyVoiceHero(activeModelName: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AcousticOrb(
            pipelineState = AssistantPipelineState.Idle,
            amplitude = 0f,
            size = 164.dp
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "Ready to Listen Offline",
            style = MaterialTheme.typography.headlineMedium
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "$activeModelName is loaded locally. Tap the microphone to ask any question—works offline, screen off, and across other apps.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(max = 360.dp)
        )
    }
}

@Composable
private fun MessageBubble(message: MessageEntity) {
    val isUser = message.role == "user"
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isUser) 18.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 18.dp
            ),
            color = if (isUser) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            modifier = Modifier
                .widthIn(max = 520.dp)
                .border(
                    width = 1.dp,
                    color = if (isUser) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                    } else {
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
                    },
                    shape = RoundedCornerShape(
                        topStart = 18.dp,
                        topEnd = 18.dp,
                        bottomStart = if (isUser) 18.dp else 4.dp,
                        bottomEnd = if (isUser) 4.dp else 18.dp
                    )
                )
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (isUser) {
                            if (message.inputMode == "voice") "YOU • VOICE" else "YOU • TEXT"
                        } else {
                            "ECHOVAULT • OFFLINE"
                        },
                        style = MonoTelemetryStyle,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (!isUser && message.latencyMs > 0L) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "${message.latencyMs}ms",
                            style = MonoTelemetryStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = message.content,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (isUser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun LiveTranscriptCard(
    label: String,
    text: String,
    isAccent: Boolean
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = if (isAccent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                shape = MaterialTheme.shapes.medium
            )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Hearing,
                    contentDescription = null,
                    tint = if (isAccent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = label,
                    style = MonoTelemetryStyle,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge
            )
        }
    }
}

@Composable
private fun VoiceControlDock(
    pipelineState: AssistantPipelineState,
    micAmplitude: Float,
    textPrompt: String,
    onTextPromptChange: (String) -> Unit,
    onMicClick: () -> Unit,
    onStopSpeaking: () -> Unit,
    onSendText: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.large)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Big voice-to-voice button
                val isListening = pipelineState is AssistantPipelineState.Listening
                val isSpeaking = pipelineState is AssistantPipelineState.Speaking
                val isThinking = pipelineState is AssistantPipelineState.Thinking

                Button(
                    onClick = onMicClick,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = when {
                            isListening -> MaterialTheme.colorScheme.error
                            isSpeaking -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.primary
                        }
                    ),
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .testTag("voice_mic_button"),
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Icon(
                        imageVector = when {
                            isListening -> Icons.Rounded.Stop
                            isSpeaking -> Icons.Rounded.VolumeOff
                            else -> Icons.Rounded.Mic
                        },
                        contentDescription = if (isListening) "Stop listening" else "Start offline voice question",
                        modifier = Modifier.size(26.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            isListening -> "Listening offline… Tap to send"
                            isThinking -> "Answering locally…"
                            isSpeaking -> "Speaking reply aloud…"
                            else -> "Tap Mic for Voice-to-Voice"
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = when {
                            isListening -> "Smart VAD listening • Mic ${(micAmplitude * 100).toInt()}%"
                            isThinking -> "Running quantized weights in RAM"
                            isSpeaking -> "Offline Text-to-Speech active"
                            else -> "Auto speech detection • Or type below"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (isSpeaking) {
                    IconButton(
                        onClick = onStopSpeaking,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("stop_speaking_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MicOff,
                            contentDescription = "Mute voice reply",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = textPrompt,
                    onValueChange = onTextPromptChange,
                    placeholder = { Text("Ask any question offline…") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onSendText() }),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("text_question_input")
                )

                IconButton(
                    onClick = onSendText,
                    enabled = textPrompt.isNotBlank(),
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("send_question_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Send,
                        contentDescription = "Send question offline",
                        tint = if (textPrompt.isNotBlank()) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
        }
    }
}
