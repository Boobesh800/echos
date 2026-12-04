package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import com.example.data.local.LocalModelEntity
import com.example.model.CatalogModel
import com.example.model.DownloadProgress
import com.example.model.DownloadStatus
import com.example.model.ModelCatalog
import com.example.model.ModelType
import com.example.ui.EchoVaultUiState
import com.example.ui.components.formatBytes
import com.example.ui.theme.MonoTelemetryStyle

@Composable
fun ModelsScreen(
    uiState: EchoVaultUiState,
    onDownloadCatalogModel: (CatalogModel, String?) -> Unit,
    onDownloadCustomLink: (String, String, ModelType, String?) -> Unit,
    onImportLocalUri: (Uri, ModelType, String?) -> Unit,
    onCancelDownload: (String) -> Unit,
    onActivateModel: (LocalModelEntity) -> Unit,
    onDeleteModel: (LocalModelEntity) -> Unit,
    modifier: Modifier = Modifier
) {
    var customUrl by remember { mutableStateOf("") }
    var customName by remember { mutableStateOf("") }
    var customToken by remember { mutableStateOf("") }
    var customType by remember { mutableStateOf(ModelType.LLM) }
    var tokenDialogModel by remember { mutableStateOf<CatalogModel?>(null) }
    var modalTokenInput by remember { mutableStateOf("") }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onImportLocalUri(uri, customType, customName.ifBlank { null })
        }
    }

    val downloadedById = remember(uiState.downloadedModels) {
        uiState.downloadedModels.associateBy { it.id }
    }
    val customModels = remember(uiState.downloadedModels) {
        uiState.downloadedModels.filter { it.isCustom }
    }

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
            // Storage & Data Efficiency Card
            item {
                StorageEfficiencyCard(
                    usedBytes = uiState.storageFootprint.modelsBytesUsed,
                    freeBytes = uiState.storageFootprint.availableBytesOnDevice,
                    modelCount = uiState.downloadedModels.size
                )
            }

            // Section 1: Offline Speech-to-Text Ear
            item {
                SectionHeader(
                    title = "Offline Voice Ears (Speech-to-Text)",
                    subtitle = "Choose US, Indian, LGraph, or High-Accuracy models for screen-off voice"
                )
            }

            items(ModelCatalog.sttModels, key = { it.id }) { model ->
                val localEntity = downloadedById[model.id]
                val progress = uiState.downloads[model.id]
                val isActive = uiState.prefs.activeSttModelId == model.id ||
                    (uiState.isSttModelLoaded && localEntity != null && uiState.prefs.activeSttModelId.isEmpty())

                CatalogModelCard(
                    model = model,
                    localEntity = localEntity,
                    progress = progress,
                    isActive = isActive && localEntity != null,
                    onDownload = { onDownloadCatalogModel(model, null) },
                    onCancel = { onCancelDownload(model.id) },
                    onActivate = { localEntity?.let(onActivateModel) },
                    onDelete = { localEntity?.let(onDeleteModel) }
                )
            }

            // Section 2: Low-GB Offline Brain Models
            item {
                Spacer(modifier = Modifier.height(4.dp))
                SectionHeader(
                    title = "Low-GB Offline Brain Models (LLM)",
                    subtitle = "Quantized on-device models under 2 GB for private Q&A"
                )
            }

            items(ModelCatalog.llmModels, key = { it.id }) { model ->
                val localEntity = downloadedById[model.id]
                val progress = uiState.downloads[model.id]
                val isActive = uiState.prefs.activeLlmModelId == model.id

                CatalogModelCard(
                    model = model,
                    localEntity = localEntity,
                    progress = progress,
                    isActive = isActive && localEntity != null,
                    onDownload = {
                        if (model.requiresAuthToken) {
                            modalTokenInput = ""
                            tokenDialogModel = model
                        } else {
                            onDownloadCatalogModel(model, null)
                        }
                    },
                    onCancel = { onCancelDownload(model.id) },
                    onActivate = { localEntity?.let(onActivateModel) },
                    onDelete = { localEntity?.let(onDeleteModel) }
                )
            }

            // Custom / Linked Models Installed
            if (customModels.isNotEmpty()) {
                item {
                    Spacer(modifier = Modifier.height(4.dp))
                    SectionHeader(
                        title = "Linked & Imported Models",
                        subtitle = "Custom URL downloads and local files stored in EchoVault"
                    )
                }
                items(customModels, key = { it.id }) { model ->
                    val isActive = uiState.prefs.activeLlmModelId == model.id ||
                        uiState.prefs.activeSttModelId == model.id
                    CustomLocalModelCard(
                        model = model,
                        isActive = isActive,
                        onActivate = { onActivateModel(model) },
                        onDelete = { onDeleteModel(model) }
                    )
                }
            }

            // Section 3: Link Custom Model URL or Import From Device
            item {
                Spacer(modifier = Modifier.height(4.dp))
                CustomLinkAndImportCard(
                    customName = customName,
                    onCustomNameChange = { customName = it },
                    customUrl = customUrl,
                    onCustomUrlChange = { customUrl = it },
                    customToken = customToken,
                    onCustomTokenChange = { customToken = it },
                    customType = customType,
                    onCustomTypeChange = { customType = it },
                    onDownloadLink = {
                        if (customUrl.isNotBlank()) {
                            onDownloadCustomLink(
                                customName,
                                customUrl,
                                customType,
                                customToken.ifBlank { null }
                            )
                            customUrl = ""
                            customName = ""
                            customToken = ""
                        }
                    },
                    onImportFile = {
                        filePickerLauncher.launch(arrayOf("*/*"))
                    }
                )
            }
        }
    }

    if (tokenDialogModel != null) {
        val model = tokenDialogModel!!
        AlertDialog(
            onDismissRequest = { tokenDialogModel = null },
            title = { Text("Hugging Face Token for ${model.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "This model requires accepting its license on Hugging Face. Paste your read-only HF access token below (used only for this download, never stored in the cloud).",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedTextField(
                        value = modalTokenInput,
                        onValueChange = { modalTokenInput = it },
                        label = { Text("hf_... Token (optional if public)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    onDownloadCatalogModel(model, modalTokenInput.ifBlank { null })
                    tokenDialogModel = null
                }) {
                    Text("Download")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { tokenDialogModel = null },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun StorageEfficiencyCard(
    usedBytes: Long,
    freeBytes: Long,
    modelCount: Int
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.large)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Storage,
                    contentDescription = "Local model storage footprint",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(12.dp)
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Offline Model Vault",
                    style = MaterialTheme.typography.titleLarge
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "$modelCount local model(s) • ${formatBytes(usedBytes)} used • ${formatBytes(freeBytes)} free",
                    style = MonoTelemetryStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, subtitle: String) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(text = title, style = MaterialTheme.typography.titleLarge)
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun CatalogModelCard(
    model: CatalogModel,
    localEntity: LocalModelEntity?,
    progress: DownloadProgress?,
    isActive: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onActivate: () -> Unit,
    onDelete: () -> Unit
) {
    val isDownloading = progress?.status == DownloadStatus.DOWNLOADING ||
        progress?.status == DownloadStatus.EXTRACTING

    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = if (isActive) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                shape = MaterialTheme.shapes.medium
            )
            .testTag("model_card_${model.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (model.type == ModelType.STT) Icons.Rounded.GraphicEq else Icons.Rounded.Memory,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = model.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (model.isRecommended) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    text = "LOW-GB PICK",
                                    style = MonoTelemetryStyle,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    Text(
                        text = "${model.languageTag} • ${model.approxSizeLabel} • ${model.minRamLabel}",
                        style = MonoTelemetryStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = model.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (isDownloading && progress != null) {
                Spacer(modifier = Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { progress.progressFraction },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(4.dp))
                val statusLabel = if (progress.status == DownloadStatus.EXTRACTING) {
                    "Unpacking offline model archive…"
                } else {
                    val speedStr = if (progress.speedBytesPerSec > 0) {
                        " • ${formatBytes(progress.speedBytesPerSec)}/s"
                    } else {
                        ""
                    }
                    "${formatBytes(progress.bytesDownloaded)} / ${formatBytes(progress.totalBytes)}$speedStr"
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = statusLabel,
                        style = MonoTelemetryStyle,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    TextButton(
                        onClick = onCancel,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "Cancel download", modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Cancel")
                    }
                }
            } else if (progress?.status == DownloadStatus.FAILED && !progress.errorMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = progress.errorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (localEntity == null) {
                    Button(
                        onClick = onDownload,
                        enabled = !isDownloading,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("download_model_${model.id}")
                    ) {
                        Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Download (${model.approxSizeLabel})")
                    }
                } else {
                    if (isActive) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "Active offline model",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Active Offline",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    } else {
                        Button(
                            onClick = onActivate,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("activate_model_${model.id}")
                        ) {
                            Text("Activate Offline")
                        }
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("delete_model_${model.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Delete downloaded model",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CustomLocalModelCard(
    model: LocalModelEntity,
    isActive: Boolean,
    onActivate: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                MaterialTheme.shapes.medium
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = model.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "${model.type} • ${formatBytes(model.sizeBytes)} • ${model.family}",
                    style = MonoTelemetryStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!isActive) {
                Button(onClick = onActivate, modifier = Modifier.height(48.dp)) {
                    Text("Use")
                }
            } else {
                Text(
                    text = "ACTIVE",
                    style = MonoTelemetryStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 8.dp)
                )
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Delete custom model",
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun CustomLinkAndImportCard(
    customName: String,
    onCustomNameChange: (String) -> Unit,
    customUrl: String,
    onCustomUrlChange: (String) -> Unit,
    customToken: String,
    onCustomTokenChange: (String) -> Unit,
    customType: ModelType,
    onCustomTypeChange: (ModelType) -> Unit,
    onDownloadLink: () -> Unit,
    onImportFile: () -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.large)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Link,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Link Custom Model URL or Local File",
                    style = MaterialTheme.typography.titleLarge
                )
            }
            Text(
                text = "Paste a direct .task / .bin LLM link or Vosk .zip voice link, or import an existing model file from device storage.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = customType == ModelType.LLM,
                    onClick = { onCustomTypeChange(ModelType.LLM) },
                    label = { Text("Brain (.task / .bin)") }
                )
                FilterChip(
                    selected = customType == ModelType.STT,
                    onClick = { onCustomTypeChange(ModelType.STT) },
                    label = { Text("Voice Ear (.zip)") }
                )
            }

            OutlinedTextField(
                value = customName,
                onValueChange = onCustomNameChange,
                label = { Text("Display Name (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = customUrl,
                onValueChange = onCustomUrlChange,
                label = { Text("Direct HTTPS Model Link") },
                placeholder = { Text("https://huggingface.co/.../resolve/main/model.task") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("custom_model_url_input")
            )

            OutlinedTextField(
                value = customToken,
                onValueChange = onCustomTokenChange,
                label = { Text("Bearer Token (optional, for gated models)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onDownloadLink,
                    enabled = customUrl.isNotBlank(),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("download_custom_link_button")
                ) {
                    Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Download Link")
                }

                OutlinedButton(
                    onClick = onImportFile,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("import_local_file_button")
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Import File")
                }
            }
        }
    }
}
