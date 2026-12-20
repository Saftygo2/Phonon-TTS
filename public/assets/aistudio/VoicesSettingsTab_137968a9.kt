package com.example.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Spellcheck
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MenuAnchorType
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.CatalogVoiceEntry
import com.example.data.ModelCatalog
import com.example.phonon.LanguageCatalog
import com.example.phonon.SamplingTemperature
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VoicesSettingsTab(
    state: PhononUiState,
    onTokenChange: (String) -> Unit,
    onSaveToken: () -> Unit,
    onClearToken: () -> Unit,
    onHeadingPauseChange: (Int) -> Unit,
    onParagraphPauseChange: (Int) -> Unit,
    onAutoProsodyEnabledChange: (Boolean) -> Unit,
    onExpressionIntensityChange: (Int) -> Unit,
    onImportVoice: () -> Unit,
    onSamplingTemperatureChange: (Int) -> Unit,
    onDynamicTemperatureEnabledChange: (Boolean) -> Unit,
    onPolishNormalizationEnabledChange: (Boolean) -> Unit,
    onAutoEnglishPronunciationEnabledChange: (Boolean) -> Unit,
    onSkipFootnotesAndSeparatorsChange: (Boolean) -> Unit,
    onSmartBatterySaverEnabledChange: (Boolean) -> Unit,
    onLookaheadPrefetchEnabledChange: (Boolean) -> Unit,
    onCustomDictOriginalChange: (String) -> Unit,
    onCustomDictPhoneticChange: (String) -> Unit,
    onAddCustomDictRule: () -> Unit,
    onRemoveCustomDictRule: (String) -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit,
    onSelectDialogueVoice: (String?) -> Unit,
    onSelectVoice: (String) -> Unit,
    onPreviewVoice: (String) -> Unit,
    onDeleteLocalVoice: (String) -> Unit,
    onRefreshCatalog: () -> Unit,
    onDownloadCatalogVoice: (CatalogVoiceEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var showToken by remember { mutableStateOf(false) }
    var dialogueDropdownExpanded by remember { mutableStateOf(false) }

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

        // 1b. Inteligentna intonacja i dialogi
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.large,
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text("Inteligentna intonacja i dialogi", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        "Lokalna analiza emocji, pytań, szeptu, wykrzyknień i dialogów w czasie rzeczywistym za pomocą DSP Sonic (WSOLA).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                "Automatyczna modulacja emocji i intonacji",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                if (state.autoProsodyEnabled) "Aktywna (tempo, wysokość, głośność)" else "Wyłączona (neutralne czytanie)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.autoProsodyEnabled,
                            onCheckedChange = onAutoProsodyEnabledChange,
                            modifier = Modifier.testTag("auto_prosody_switch"),
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                "Zaawansowana polska normalizacja tekstu (skróty, daty, liczby rzymskie, jednostki)",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                if (state.polishNormalizationEnabled) {
                                    "Aktywna: rozwija skróty, daty, godziny, waluty i skrótowce przed syntezą"
                                } else {
                                    "Wyłączona (surowy tekst trafia bezpośrednio do modelu)"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.polishNormalizationEnabled,
                            onCheckedChange = onPolishNormalizationEnabledChange,
                            modifier = Modifier.testTag("polish_normalization_switch"),
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                "Automatyczna wymowa słów angielskich w polskim tekście",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                if (state.autoEnglishPronunciationEnabled && state.polishNormalizationEnabled) {
                                    "Aktywna: słownik ponad 220 anglicyzmów z odmianą"
                                } else {
                                    "Wyłączona: zapożyczenia angielskie bez własnych reguł pozostają bez zmian"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.autoEnglishPronunciationEnabled,
                            onCheckedChange = onAutoEnglishPronunciationEnabledChange,
                            enabled = state.polishNormalizationEnabled,
                            modifier = Modifier.testTag("auto_english_pronunciation_switch"),
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                "Pomijaj przypisy i separatory ozdobne",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                if (state.skipFootnotesAndSeparators) {
                                    "Aktywne: usuwa [1], [przyp. ...], gwiazdki przy słowach oraz linie --- / ***"
                                } else {
                                    "Wyłączone: odsyłacze i linie ozdobne pozostają w tekście"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.skipFootnotesAndSeparators,
                            onCheckedChange = onSkipFootnotesAndSeparatorsChange,
                            modifier = Modifier.testTag("skip_footnotes_separators_switch"),
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Intensywność ekspresji",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "${state.expressionIntensityPercent}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Slider(
                            value = state.expressionIntensityPercent.toFloat(),
                            onValueChange = { raw ->
                                val snapped = ((raw / 5f).roundToInt() * 5).coerceIn(0, 150)
                                onExpressionIntensityChange(snapped)
                            },
                            enabled = state.autoProsodyEnabled,
                            valueRange = 0f..150f,
                            steps = 29,
                            modifier = Modifier.testTag("expression_intensity_slider"),
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Temperatura próbkowania (ekspresja modelu)",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = if (state.samplingTemperaturePercent == SamplingTemperature.DEFAULT_PERCENT) {
                                    "${SamplingTemperature.format(state.samplingTemperaturePercent)} (domyślna)"
                                } else {
                                    SamplingTemperature.format(state.samplingTemperaturePercent)
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Slider(
                            value = state.samplingTemperaturePercent.toFloat(),
                            onValueChange = { raw ->
                                onSamplingTemperatureChange(SamplingTemperature.snapPercent(raw.roundToInt()))
                            },
                            valueRange = SamplingTemperature.MIN_PERCENT.toFloat()..SamplingTemperature.MAX_PERCENT.toFloat(),
                            steps = (SamplingTemperature.MAX_PERCENT / SamplingTemperature.STEP_PERCENT) - 1,
                            modifier = Modifier.testTag("sampling_temperature_slider"),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "0.00 = równy lektor • 0.30 = domyślna silnika • 0.50–0.80 = żywsza intonacja (wyżej może pogarszać wymowę).",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            if (state.samplingTemperaturePercent != SamplingTemperature.DEFAULT_PERCENT) {
                                TextButton(
                                    onClick = { onSamplingTemperatureChange(SamplingTemperature.DEFAULT_PERCENT) },
                                    modifier = Modifier.testTag("reset_sampling_temperature_button"),
                                ) {
                                    Text("Domyślna")
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                "Dynamiczna temperatura dla emocji i dialogów",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                if (state.dynamicTemperatureEnabled && state.autoProsodyEnabled) {
                                    "Aktywna: +0.10 dialog, +0.15 pytanie, +0.20 radość/złość (skalowane ekspresją)"
                                } else {
                                    "Wyłączona (stała temperatura dla każdego zdania)"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.dynamicTemperatureEnabled,
                            onCheckedChange = onDynamicTemperatureEnabledChange,
                            enabled = state.autoProsodyEnabled,
                            modifier = Modifier.testTag("dynamic_temperature_switch"),
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "Głos dla dialogów (opcjonalnie)",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        val selectedDialogueLabel = state.dialogueVoiceId
                            ?.let { id -> localVoices.firstOrNull { it.id == id }?.displayLabel ?: id }
                            ?: "Ten sam co narrator"

                        ExposedDropdownMenuBox(
                            expanded = dialogueDropdownExpanded,
                            onExpandedChange = { dialogueDropdownExpanded = !dialogueDropdownExpanded },
                        ) {
                            OutlinedTextField(
                                value = selectedDialogueLabel,
                                onValueChange = {},
                                readOnly = true,
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = dialogueDropdownExpanded) },
                                modifier = Modifier
                                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                    .fillMaxWidth()
                                    .testTag("dialogue_voice_selector"),
                                shape = MaterialTheme.shapes.medium,
                            )
                            ExposedDropdownMenu(
                                expanded = dialogueDropdownExpanded,
                                onDismissRequest = { dialogueDropdownExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Ten sam co narrator") },
                                    onClick = {
                                        onSelectDialogueVoice(null)
                                        dialogueDropdownExpanded = false
                                    },
                                    modifier = Modifier.testTag("dialogue_voice_option_same"),
                                )
                                localVoices.forEach { voice ->
                                    DropdownMenuItem(
                                        text = { Text(voice.displayLabel) },
                                        onClick = {
                                            onSelectDialogueVoice(voice.id)
                                            dialogueDropdownExpanded = false
                                        },
                                        modifier = Modifier.testTag("dialogue_voice_option_${voice.id}"),
                                    )
                                }
                            }
                        }

                        if (localVoices.size <= 1) {
                            Text(
                                "Pobierz dodatkowy głos .safetensors z katalogu poniżej, aby przypisać osobny głos do dialogów.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        // 1c. Własny słownik wymowy
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.large,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Spellcheck,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text("Własny słownik wymowy", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        "Dopisz własne skróty, nazwy lub akronimy przed wbudowaną normalizacją (działa w odtwarzaczu testowym oraz w systemowym silniku TTS).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    OutlinedTextField(
                        value = state.customDictOriginalInput,
                        onValueChange = onCustomDictOriginalChange,
                        label = { Text("Tekst oryginalny") },
                        placeholder = { Text("np. KSeF") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("custom_dict_original_input"),
                        shape = MaterialTheme.shapes.medium,
                    )

                    OutlinedTextField(
                        value = state.customDictPhoneticInput,
                        onValueChange = onCustomDictPhoneticChange,
                        label = { Text("Wymowa fonetyczna") },
                        placeholder = { Text("np. ka-sef") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("custom_dict_phonetic_input"),
                        shape = MaterialTheme.shapes.medium,
                    )

                    Button(
                        onClick = onAddCustomDictRule,
                        enabled = state.customDictOriginalInput.isNotBlank() &&
                            state.customDictPhoneticInput.isNotBlank(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("add_custom_dict_rule_button"),
                    ) {
                        Icon(
                            Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Dodaj")
                    }

                    if (state.customDictionary.isEmpty()) {
                        Text(
                            "Brak zapisanych reguł. Dodaj pierwsze słowo powyżej.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            state.customDictionary.forEach { rule ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    shape = MaterialTheme.shapes.medium,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .padding(vertical = 6.dp),
                                        ) {
                                            Text(
                                                rule.original,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                "→ ${rule.phonetic}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.primary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        IconButton(
                                            onClick = { onRemoveCustomDictRule(rule.original) },
                                            modifier = Modifier.testTag("delete_custom_dict_rule_${rule.original}"),
                                        ) {
                                            Icon(
                                                Icons.Rounded.DeleteOutline,
                                                contentDescription = "Usuń regułę ${rule.original}",
                                                tint = MaterialTheme.colorScheme.error,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Kopia zapasowa ustawień i słownika (.json)",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = onExportBackup,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("export_backup_button"),
                                shape = MaterialTheme.shapes.medium,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.Upload,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "Eksportuj kopię (.json)",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            FilledTonalButton(
                                onClick = onImportBackup,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("import_backup_button"),
                                shape = MaterialTheme.shapes.medium,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "Importuj kopię (.json)",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 1d. Wydajność i bateria
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.large,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Rounded.BatterySaver,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text("Wydajność i bateria", style = MaterialTheme.typography.titleMedium)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                "Inteligentne oszczędzanie baterii",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                if (state.smartBatterySaverEnabled) {
                                    "Usypia model po 3 min bezczynności i łączy neutralne zdania (do 300 znaków)"
                                } else {
                                    "Model pozostaje stale w RAM; każde zdanie syntetyzowane osobno"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.smartBatterySaverEnabled,
                            onCheckedChange = onSmartBatterySaverEnabledChange,
                            modifier = Modifier.testTag("smart_battery_saver_switch"),
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                "Buforowanie z wyprzedzeniem (płynne przejścia)",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                if (state.lookaheadPrefetchEnabled) {
                                    "Aktywne: kolejkuje maksymalnie 2 kolejne zdania z wyprzedzeniem"
                                } else {
                                    "Wyłączone: synteza sekwencyjna zdanie po zdaniu"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.lookaheadPrefetchEnabled,
                            onCheckedChange = onLookaheadPrefetchEnabledChange,
                            modifier = Modifier.testTag("lookahead_prefetch_switch"),
                        )
                    }
                }
            }
        }

        // 2. Hugging Face Token & License Instructions
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.large,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Rounded.Key, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text(
                                "Token Hugging Face (hf_...)",
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (state.hasSavedToken) {
                            Spacer(Modifier.width(8.dp))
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
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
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
                        }
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilledTonalButton(
                            onClick = { openUrl("https://huggingface.co/${ModelCatalog.DEFAULT_MODEL_ID}") },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.testTag("open_hf_license_link"),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Licencja phonon-40m-pl", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        FilledTonalButton(
                            onClick = { openUrl("https://huggingface.co/settings/tokens") },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.testTag("open_hf_tokens_link"),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Utwórz token", maxLines = 1, overflow = TextOverflow.Ellipsis)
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

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onSaveToken,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("save_hf_token_button"),
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Text("Zapisz token", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (state.hasSavedToken || state.hfTokenInput.isNotEmpty()) {
                            OutlinedButton(
                                onClick = onClearToken,
                                modifier = Modifier.testTag("clear_hf_token_button"),
                                shape = MaterialTheme.shapes.medium,
                            ) {
                                Text("Wyczyść", maxLines = 1, overflow = TextOverflow.Ellipsis)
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

        // 3b. Import własnego pliku głosu
        item {
            OutlinedButton(
                onClick = onImportVoice,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("import_voice_button"),
            ) {
                Text("Importuj własny głos (.safetensors)")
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
