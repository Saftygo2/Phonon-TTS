package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.DownloadProgress
import com.example.data.InstalledModel
import com.example.data.ModelCatalog
import com.example.data.RemoteModelSpec
import java.util.Locale

@Composable
fun ModelsTab(
    state: PhononUiState,
    onDownloadModel: (String) -> Unit,
    onSelectModel: (String) -> Unit,
    onDeleteModel: (String) -> Unit,
    onImportLocalFolder: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val installedById = state.installedModels.associateBy { it.id }
    val customLocalModels = state.installedModels.filter { ModelCatalog.findSpec(it.id) == null }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Spacer(Modifier.height(8.dp))
            // SAF Local Folder Import Card
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f),
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f)),
                shape = MaterialTheme.shapes.large,
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                        Text("Import lokalny (Offline / SAF)", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        "Wybierz folder z plikami modelu (config.json, tokenizer.json, model.q8.gguf, default-voice.safetensors oraz opcjonalnie voices/*.safetensors). Pliki zostaną skopiowane do pamięci wewnętrznej aplikacji.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    AnimatedVisibility(visible = state.importingStatus != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(
                                state.importingStatus.orEmpty(),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = onImportLocalFolder,
                        enabled = state.importingStatus == null && state.downloadProgress == null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("import_local_folder_button"),
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Importuj z folderu lokalnego")
                    }
                }
            }
        }

        if (customLocalModels.isNotEmpty()) {
            item {
                Text(
                    "Zaimportowane lokalnie",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            items(customLocalModels, key = { it.id }) { local ->
                InstalledLocalModelCard(
                    model = local,
                    isActive = local.id == state.activeModel?.id,
                    onSelect = { onSelectModel(local.id) },
                    onDelete = { onDeleteModel(local.id) },
                )
            }
        }

        item {
            Text(
                "Modele Hugging Face (15 języków)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        items(ModelCatalog.CURATED_MODELS, key = { it.id }) { spec ->
            RemoteModelCard(
                spec = spec,
                installed = installedById[spec.id],
                isActive = spec.id == state.activeModel?.id,
                downloadProgress = state.downloadProgress?.takeIf { it.modelId == spec.id },
                isAnotherDownloading = state.downloadProgress != null && state.downloadProgress.modelId != spec.id,
                onDownload = { onDownloadModel(spec.id) },
                onSelect = { onSelectModel(spec.id) },
                onDelete = { onDeleteModel(spec.id) },
            )
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun InstalledLocalModelCard(
    model: InstalledModel,
    isActive: Boolean,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = if (isActive) 1.5.dp else 1.dp,
            color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
        shape = MaterialTheme.shapes.large,
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(model.displayName, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${formatBytes(model.sizeBytes)} • ${model.languages.joinToString(", ")} • ${model.voices.size} gł.",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_model_${model.id}"),
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Usuń model ${model.displayName}")
                }
            }
            if (isActive) {
                ActivePill()
            } else {
                OutlinedButton(
                    onClick = onSelect,
                    modifier = Modifier.testTag("activate_model_${model.id}"),
                ) {
                    Text("Ustaw jako aktywny")
                }
            }
        }
    }
}

@Composable
private fun RemoteModelCard(
    spec: RemoteModelSpec,
    installed: InstalledModel?,
    isActive: Boolean,
    downloadProgress: DownloadProgress?,
    isAnotherDownloading: Boolean,
    onDownload: () -> Unit,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
) {
    val container = if (spec.isFeatured) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
    } else {
        MaterialTheme.colorScheme.surface
    }
    val borderColor = when {
        isActive -> MaterialTheme.colorScheme.primary
        spec.isFeatured -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
        else -> MaterialTheme.colorScheme.outlineVariant
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = container),
        border = BorderStroke(if (isActive || spec.isFeatured) 1.5.dp else 1.dp, borderColor),
        shape = MaterialTheme.shapes.large,
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (spec.isFeatured) {
                            Icon(
                                Icons.Rounded.Star,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Text(spec.title, style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        spec.id,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        spec.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (installed != null) {
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.testTag("delete_model_${spec.id}"),
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Usuń ${spec.title}")
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val sizeLabel = if (installed != null) formatBytes(installed.sizeBytes) else "~${spec.approxSizeMb} MB"
                InfoTag(text = sizeLabel)
                InfoTag(text = spec.license)
                InfoTag(
                    text = if (spec.isGated) "Gated HF" else "Publiczny",
                    icon = if (spec.isGated) Icons.Rounded.Lock else Icons.Rounded.Public,
                )
            }

            if (downloadProgress != null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (downloadProgress.totalBytes > 0L) {
                        LinearProgressIndicator(
                            progress = { downloadProgress.fraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Text(
                        "Pobieranie (${downloadProgress.fileIndex}/${downloadProgress.totalFiles}): ${downloadProgress.currentFile} • ${formatBytes(downloadProgress.bytesDownloaded)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (installed == null) {
                    Button(
                        onClick = onDownload,
                        enabled = downloadProgress == null && !isAnotherDownloading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("download_model_${spec.id}"),
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (downloadProgress != null) "Pobieranie..." else "Pobierz z Hugging Face")
                    }
                } else {
                    if (isActive) {
                        ActivePill()
                    } else {
                        Button(
                            onClick = onSelect,
                            modifier = Modifier.testTag("activate_model_${spec.id}"),
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Text("Aktywuj")
                        }
                    }
                    Text(
                        "Zainstalowany (${installed.voices.size} gł.)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ActivePill() {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.small,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                Icons.Rounded.CheckCircle,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.secondary,
            )
            Text(
                "Aktywny silnik",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun InfoTag(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        shape = MaterialTheme.shapes.small,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) {
        String.format(Locale.US, "%.1f MB", mb)
    } else {
        val kb = bytes / 1024.0
        String.format(Locale.US, "%.0f KB", kb)
    }
}
