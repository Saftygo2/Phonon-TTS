package com.example.ui

import android.content.Intent
import android.net.Uri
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
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.CatalogVoiceEntry
import com.example.data.ModelCatalog
import com.example.phonon.LanguageCatalog
import kotlin.math.roundToInt

@Composable
fun VoicesSettingsTab(
    state: PhononUiState,
    onTokenChange: (String) -> Unit,
    onSaveToken: () -> Unit,
    onClearToken: () -> Unit,
    onHeadingPauseChange: (Int) -> Unit,
    onParagraphPauseChange: (Int) -> Unit,
    onSelectVoice: (String) -> Unit,
    onPreviewVoice: (String) -> Unit,
    onDeleteLocalVoice: (String) -> Unit,
    onRefreshCatalog: () -> Unit,
    onDownloadCatalogVoice: (CatalogVoiceEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var showToken by remember { mutableStateOf(false) }

    val openUrl: (String) -> Unit = { url ->
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    val localVoices = state.availableVoicesForActiveModel
    val localVoiceIds = localVoices.map { it.id.lowercase() }.toSet()

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Naturalne pauzy (Tytuły i akapity)
        item {
            Spacer(Modifier.height(8.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.large,
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.Rounded.PauseCircleOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text("Naturalne pauzy", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        "Automatyczne wykrywanie tytułów (linii bez końcowej interpunkcji) z dopisaniem kropki dla naturalnej intonacji oraz wstawianiem ciszy PCM między segmentami.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Pauza po tytułach i nagłówkach",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "${state.headingPauseMs} ms",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Slider(
                            value = state.headingPauseMs.toFloat(),
                            onValueChange = { raw ->
                                val snapped = ((raw / 50f).roundToInt() * 50).coerceIn(0, 1500)
                                onHeadingPauseChange(snapped)
                            },
                            valueRange = 0f..1500f,
                            steps = 29,
                            modifier = Modifier.testTag("heading_pause_slider"),
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Pauza między akapitami",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "${state.paragraphPauseMs} ms",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Slider(
                            value = state.paragraphPauseMs.toFloat(),
                            onValueChange = { raw ->
                                val snapped = ((raw / 50f).roundToInt() * 50).coerceIn(0, 1000)
                                onParagraphPauseChange(snapped)
                            },
                            valueRange = 0f..1000f,
                            steps = 19,
                            modifier = Modifier.testTag("paragraph_pause_slider"),
                        )
                    }
                }
            }
        }

        // 2. Hugging Face Token & License Instructions
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.large,
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Rounded.Key, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("Token Hugging Face (hf_...)", style = MaterialTheme.typography.titleMedium)
                        }
                        if (state.hasSavedToken) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = MaterialTheme.shapes.small,
                            ) {
                                Text(
                                    "Zapisany",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "Ważne przed pobieraniem modeli 40M i głosów:",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                "Modele gradium/phonon-40m-* (np. phonon-40m-pl) oraz katalog gradium/phonon-voices są repozytoriami z ograniczonym dostępem (gated). Zaloguj się na Hugging Face, zaakceptuj licencję CC BY-NC 4.0 na stronie wybranego modelu i wklej swój token dostępu (uprawnienia Read).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(
                                    onClick = { openUrl("https://huggingface.co/${ModelCatalog.DEFAULT_MODEL_ID}") },
                                    modifier = Modifier.testTag("open_hf_license_link"),
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Licencja phonon-40m-pl")
                                }
                                TextButton(
                                    onClick = { openUrl("https://huggingface.co/settings/tokens") },
                                    modifier = Modifier.testTag("open_hf_tokens_link"),
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Utwórz token")
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = state.hfTokenInput,
                        onValueChange = onTokenChange,
                        label = { Text("Hugging Face Access Token (opcjonalny)") },
                        placeholder = { Text("hf_xxxxxxxxxxxxxxxxxxxx") },
                        singleLine = true,
                        visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(
                                onClick = { showToken = !showToken },
                                modifier = Modifier.testTag("toggle_hf_token_visibility"),
                            ) {
                                Icon(
                                    imageVector = if (showToken) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = if (showToken) "Ukryj token" else "Pokaż token",
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("hf_token_input"),
                        shape = MaterialTheme.shapes.medium,
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = onSaveToken,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("save_hf_token_button"),
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Text("Zapisz token")
                        }
                        if (state.hasSavedToken || state.hfTokenInput.isNotEmpty()) {
                            OutlinedButton(
                                onClick = onClearToken,
                                modifier = Modifier.testTag("clear_hf_token_button"),
                                shape = MaterialTheme.shapes.medium,
                            ) {
                                Text("Wyczyść")
                            }
                        }
                    }
                }
            }
        }

        // 3. Installed Local Voices for Active Model
        item {
            Text(
                "Zainstalowane głosy (${state.activeModel?.displayName ?: "brak modelu"})",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (state.activeModel == null) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Text(
                        "Brak aktywnego modelu. Zainstaluj lub zaimportuj model, aby zarządzać jego głosami.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        } else if (localVoices.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Text(
                        "Ten model nie ma lokalnych plików głosów. Pobierz głos z katalogu poniżej.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        } else {
            items(localVoices, key = { "local_${it.id}" }) { voice ->
                val isActive = voice.id == state.activeVoiceId
                Card(
                    onClick = { onSelectVoice(voice.id) },
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ),
                    border = BorderStroke(
                        if (isActive) 1.5.dp else 1.dp,
                        if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    ),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.testTag("local_voice_card_${voice.id}"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = if (isActive) Icons.Rounded.CheckCircle else Icons.Rounded.RecordVoiceOver,
                                contentDescription = null,
                                tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Column {
                                Text(
                                    voice.displayLabel,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                )
                                Text(
                                    if (voice.isDefault) "Wbudowany plik default-voice.safetensors" else "voices/${voice.id}.safetensors",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { onPreviewVoice(voice.id) },
                                enabled = !state.isSynthesizing,
                                modifier = Modifier.testTag("settings_preview_voice_${voice.id}"),
                            ) {
                                if (state.previewingVoiceName == voice.id) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = "Podgląd głosu ${voice.displayLabel}")
                                }
                            }
                            if (!voice.isDefault) {
                                IconButton(
                                    onClick = { onDeleteLocalVoice(voice.id) },
                                    modifier = Modifier.testTag("delete_voice_${voice.id}"),
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Usuń głos ${voice.displayLabel}")
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Remote Voice Catalog (gradium/phonon-voices)
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Katalog głosów (${ModelCatalog.VOICE_CATALOG_REPO})",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    val activeLangs = state.activeModel?.languages?.joinToString(", ") { LanguageCatalog.displayName(it) }
                        ?: LanguageCatalog.displayName(state.activeLanguageIso1)
                    Text(
                        "Filtr języka: $activeLangs",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(
                    onClick = onRefreshCatalog,
                    enabled = !state.isCatalogLoading,
                    modifier = Modifier.testTag("refresh_voice_catalog_button"),
                ) {
                    if (state.isCatalogLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("Pobierz listę")
                }
            }
        }

        if (state.catalogError != null) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Text(
                        state.catalogError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }

        val remoteVoices = state.filteredCatalogVoices
        if (remoteVoices.isEmpty() && !state.isCatalogLoading) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Text(
                        "Kliknij „Pobierz listę”, aby załadować indeks voices.jsonl z Hugging Face dla aktywnego języka.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        } else {
            items(remoteVoices, key = { "remote_${it.filename}_${it.name}" }) { entry ->
                val isDownloaded = entry.name.lowercase() in localVoiceIds
                val isDownloading = state.activeVoiceDownload == entry.name
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(entry.name, style = MaterialTheme.typography.titleSmall)
                            val meta = listOfNotNull(
                                entry.language?.let { LanguageCatalog.displayName(it) },
                                entry.locale,
                                entry.description,
                            ).joinToString(" • ")
                            if (meta.isNotEmpty()) {
                                Text(
                                    meta,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        if (isDownloaded) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = MaterialTheme.shapes.small,
                            ) {
                                Text(
                                    "Pobrany",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                        } else {
                            OutlinedButton(
                                onClick = { onDownloadCatalogVoice(entry) },
                                enabled = state.activeVoiceDownload == null && state.activeModel != null,
                                modifier = Modifier.testTag("download_voice_${entry.name}"),
                            ) {
                                if (isDownloading) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(if (isDownloading) "..." else "Pobierz")
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}
