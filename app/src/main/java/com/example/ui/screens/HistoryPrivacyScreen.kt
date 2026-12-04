package com.example.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.ConversationEntity
import com.example.ui.EchoVaultUiState
import com.example.ui.theme.MonoTelemetryStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HistoryPrivacyScreen(
    uiState: EchoVaultUiState,
    onSearchQueryChange: (String) -> Unit,
    onSelectConversation: (Long) -> Unit,
    onDeleteConversation: (Long) -> Unit,
    onClearAllHistory: () -> Unit,
    onHandsFreeChange: (Boolean) -> Unit,
    onWakeWordBgChange: (Boolean) -> Unit,
    onWakePhraseChange: (String) -> Unit,
    onStrictOfflineChange: (Boolean) -> Unit,
    onConciseVoiceChange: (Boolean) -> Unit,
    onAudioCuesChange: (Boolean) -> Unit,
    onTtsRateChange: (Float) -> Unit,
    onMaxTokensChange: (Int) -> Unit,
    onDarkThemeChange: (Boolean) -> Unit,
    onOpenBatterySettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    var confirmClearAll by remember { mutableStateOf(false) }
    var wakeInput by remember(uiState.prefs.wakePhrase) { mutableStateOf(uiState.prefs.wakePhrase) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize(),
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Privacy & Data Efficiency Banner
            item {
                PrivacyShieldCard(
                    totalMessages = uiState.storageFootprint.totalMessageCount,
                    totalSessions = uiState.conversations.size,
                    strictOfflineLock = uiState.prefs.strictOfflineLock,
                    onClearAllRequest = { confirmClearAll = true }
                )
            }

            // Room Conversation History Section
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Local Room History",
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = "${uiState.conversations.size} session(s)",
                        style = MonoTelemetryStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item {
                OutlinedTextField(
                    value = uiState.searchQuery,
                    onValueChange = onSearchQueryChange,
                    leadingIcon = {
                        Icon(Icons.Rounded.Search, contentDescription = "Search local Room messages")
                    },
                    placeholder = { Text("Search private on-device transcripts…") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("search_history_input")
                )
            }

            if (uiState.searchQuery.isNotBlank()) {
                if (uiState.searchResults.isEmpty()) {
                    item {
                        Text(
                            text = "No matching transcripts in local Room database.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }
                } else {
                    items(uiState.searchResults, key = { "search_${it.id}" }) { msg ->
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium)
                                .clickable { onSelectConversation(msg.conversationId) }
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = "${msg.role.uppercase()} • ${formatTimestamp(msg.timestamp)}",
                                    style = MonoTelemetryStyle,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = msg.content,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            } else if (uiState.conversations.isEmpty()) {
                item {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium)
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ChatBubbleOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = "Your offline voice and text questions will be stored privately here in SQLite Room.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(uiState.conversations, key = { it.id }) { conv ->
                    ConversationRowCard(
                        conversation = conv,
                        isSelected = conv.id == uiState.activeConversationId,
                        onOpen = { onSelectConversation(conv.id) },
                        onDelete = { onDeleteConversation(conv.id) }
                    )
                }
            }

            // Voice, Background & Efficiency Controls
            item {
                Spacer(modifier = Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Voice & Data Efficiency Controls",
                        style = MaterialTheme.typography.titleLarge
                    )
                }
            }

            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.large)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        SettingSwitchRow(
                            title = "Continuous Hands-Free Loop",
                            subtitle = "Automatically keep background, screen-off & multi-app listening active after each answer",
                            checked = uiState.prefs.handsFreeContinuous,
                            onCheckedChange = onHandsFreeChange
                        )

                        SettingSwitchRow(
                            title = "Wake Phrase in Screen-Off Mode",
                            subtitle = "Require saying wake word before answering in background",
                            checked = uiState.prefs.wakeWordInBackground,
                            onCheckedChange = onWakeWordBgChange
                        )

                        if (uiState.prefs.wakeWordInBackground) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = wakeInput,
                                    onValueChange = { wakeInput = it },
                                    label = { Text("Wake Word") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    onClick = { onWakePhraseChange(wakeInput) },
                                    modifier = Modifier.height(48.dp)
                                ) {
                                    Text("Save")
                                }
                            }
                        }

                        SettingSwitchRow(
                            title = "Strict Offline Privacy Lock",
                            subtitle = "Zero telemetry, no cloud fallback, offline TTS synthesis preferred",
                            checked = uiState.prefs.strictOfflineLock,
                            onCheckedChange = onStrictOfflineChange
                        )

                        SettingSwitchRow(
                            title = "Concise Spoken Answers",
                            subtitle = "Keeps offline replies crisp and natural for voice playback",
                            checked = uiState.prefs.conciseVoiceReplies,
                            onCheckedChange = onConciseVoiceChange
                        )

                        SettingSwitchRow(
                            title = "Listening Audio Cues",
                            subtitle = "Plays soft chime tones when microphone arms and captures a question",
                            checked = uiState.prefs.audioCuesEnabled,
                            onCheckedChange = onAudioCuesChange,
                            switchTestTag = "audio_cues_switch"
                        )

                        SettingSwitchRow(
                            title = "Royal Gold & Red Theme",
                            subtitle = "Rich metallic gold and crimson surfaces with black text",
                            checked = uiState.prefs.darkTheme,
                            onCheckedChange = onDarkThemeChange
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "30+ Min Screen-Off Battery Mode",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = if (uiState.isBatteryUnrestricted) {
                                        "Unrestricted (Protected against Doze throttling)"
                                    } else {
                                        "Optimized (May pause voice answers after ~30 min)"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = onOpenBatterySettings,
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.onSurface
                                ),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("settings_battery_mode_button")
                            ) {
                                Text(if (uiState.isBatteryUnrestricted) "Review" else "Unrestrict")
                            }
                        }

                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Voice Reply Speed", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = String.format(Locale.US, "%.2fx", uiState.prefs.ttsSpeechRate),
                                    style = MonoTelemetryStyle,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Slider(
                                value = uiState.prefs.ttsSpeechRate,
                                onValueChange = onTtsRateChange,
                                valueRange = 0.7f..1.5f
                            )
                        }

                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Max Reply Tokens (RAM/Battery)", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "${uiState.prefs.maxTokens} tok",
                                    style = MonoTelemetryStyle,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Slider(
                                value = uiState.prefs.maxTokens.toFloat().coerceIn(256f, 1024f),
                                onValueChange = { onMaxTokensChange(it.toInt()) },
                                valueRange = 256f..1024f,
                                steps = 5
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text("Clear All Local History?") },
            text = {
                Text("This permanently deletes all saved voice and text transcripts from the on-device Room database.")
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        onClearAllHistory()
                        confirmClearAll = false
                    }
                ) {
                    Text("Delete All")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmClearAll = false },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun PrivacyShieldCard(
    totalMessages: Int,
    totalSessions: Int,
    strictOfflineLock: Boolean,
    onClearAllRequest: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f), MaterialTheme.shapes.large)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = "On-device privacy vault",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (strictOfflineLock) "Zero-Cloud Privacy Vault Active" else "Local Room Vault",
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = "$totalSessions sessions • $totalMessages local messages • Backup disabled",
                        style = MonoTelemetryStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (totalSessions > 0) {
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(
                    onClick = onClearAllRequest,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("clear_all_history_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteForever,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Wipe Local Conversation History",
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@Composable
private fun ConversationRowCard(
    conversation: ConversationEntity,
    isSelected: Boolean,
    onOpen: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                MaterialTheme.shapes.medium
            )
            .clickable(onClick = onOpen)
            .testTag("history_item_${conversation.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = conversation.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${conversation.modelName} • ${formatTimestamp(conversation.updatedAt)}",
                    style = MonoTelemetryStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("delete_history_${conversation.id}")
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Delete conversation",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    switchTestTag: String? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (switchTestTag != null) Modifier.testTag(switchTestTag) else Modifier
        )
    }
}

private fun formatTimestamp(epochMs: Long): String {
    val formatter = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
    return formatter.format(Date(epochMs))
}
