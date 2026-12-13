package com.example.ui

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.phonon.EngineLoadState
import com.example.phonon.LanguageCatalog
import com.example.service.PhononReaderService
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StatusTestTab(
    state: PhononUiState,
    onOpenSystemTtsSettings: () -> Unit,
    onRefreshStatus: () -> Unit,
    onSelectModel: (String) -> Unit,
    onSelectVoice: (String) -> Unit,
    onPreviewVoice: (String) -> Unit,
    onSelectLanguage: (String) -> Unit,
    onTestTextChange: (String) -> Unit,
    onSpeechRateChange: (Int) -> Unit,
    onPitchChange: (Int) -> Unit,
    onPlayTest: () -> Unit,
    onTogglePausePlayback: () -> Unit,
    onSkipPreviousSegment: () -> Unit,
    onSkipNextSegment: () -> Unit,
    onSetSleepTimer: (Int?) -> Unit,
    onStopPlayback: () -> Unit,
    onExportAudio: () -> Unit,
    onGoToModels: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 1. System TTS Engine Status Card
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface,
            ),
            border = BorderStroke(
                1.dp,
                if (state.isSystemDefaultTts) {
                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.65f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
            ),
            shape = MaterialTheme.shapes.large,
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = if (state.isSystemDefaultTts) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = if (state.isSystemDefaultTts) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(26.dp),
                        )
                        Column {
                            Text(
                                text = if (state.isSystemDefaultTts) {
                                    "Phonon TTS jest domyślnym silnikiem"
                                } else {
                                    "Phonon TTS nie jest ustawiony jako domyślny"
                                },
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = if (state.isSystemDefaultTts) {
                                    "TalkBack i aplikacje systemowe korzystają z Phonon."
                                } else {
                                    "Aktualny silnik systemu: ${state.currentSystemEngine ?: "nieznany"}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    IconButton(
                        onClick = onRefreshStatus,
                        modifier = Modifier.testTag("refresh_system_tts_status"),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Odśwież status systemowy")
                    }
                }

                Button(
                    onClick = onOpenSystemTtsSettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("open_system_tts_settings_button"),
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Otwórz ustawienia TTS systemu")
                }
            }
        }

        // 2. Active Model & Voice Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shape = MaterialTheme.shapes.large,
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Aktywny model i głos", style = MaterialTheme.typography.titleMedium)
                    EngineBadge(state.engineLoadState)
                }

                if (state.installedModels.isEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f),
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "Brak zainstalowanego modelu lokalnego.",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                "Pobierz „gradium/phonon-40m-pl” z Hugging Face albo zaimportuj folder modelu offline.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedButton(
                                onClick = onGoToModels,
                                modifier = Modifier.testTag("empty_state_go_to_models"),
                            ) {
                                Text("Przejdź do zakładki Modele")
                            }
                        }
                    }
                } else {
                    Text(
                        "Model językowy",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        state.installedModels.forEach { model ->
                            FilterChip(
                                selected = model.id == state.activeModel?.id,
                                onClick = { onSelectModel(model.id) },
                                label = { Text(model.displayName) },
                                modifier = Modifier.testTag("select_model_${model.id}"),
                            )
                        }
                    }

                    val activeModel = state.activeModel
                    if (activeModel != null) {
                        if (activeModel.languages.size > 1) {
                            Text(
                                "Język normalizacji tekstu",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                activeModel.languages.forEach { lang ->
                                    FilterChip(
                                        selected = lang == state.activeLanguageIso1,
                                        onClick = { onSelectLanguage(lang) },
                                        label = { Text(LanguageCatalog.displayName(lang)) },
                                        modifier = Modifier.testTag("select_lang_$lang"),
                                    )
                                }
                            }
                        } else {
                            val lang = activeModel.languages.firstOrNull() ?: "pl"
                            Text(
                                "Język: ${LanguageCatalog.displayName(lang)} • ${activeModel.sampleRate} Hz",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        Text(
                            "Aktywny głos",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val voices = state.availableVoicesForActiveModel
                        if (voices.isEmpty()) {
                            Text(
                                "Brak plików głosów — dodaj głosy w zakładce „Głosy i Ustawienia”.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                voices.forEach { voice ->
                                    val selected = voice.id == state.activeVoiceId
                                    Surface(
                                        onClick = { onSelectVoice(voice.id) },
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                        },
                                        shape = MaterialTheme.shapes.small,
                                        border = if (selected) {
                                            BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                                        } else {
                                            null
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("voice_chip_${voice.id}"),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                modifier = Modifier.weight(1f),
                                            ) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp),
                                                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                                Text(
                                                    text = voice.displayLabel,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                )
                                            }
                                            IconButton(
                                                onClick = { onPreviewVoice(voice.id) },
                                                enabled = !state.isSynthesizing,
                                                modifier = Modifier.testTag("preview_voice_${voice.id}"),
                                            ) {
                                                if (state.previewingVoiceName == voice.id) {
                                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                                } else {
                                                    Icon(
                                                        Icons.Rounded.PlayArrow,
                                                        contentDescription = "Podgląd głosu ${voice.displayLabel}",
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. TTS Synthesis Test Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shape = MaterialTheme.shapes.large,
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text("Test syntezy mowy", style = MaterialTheme.typography.titleMedium)
                }

                OutlinedTextField(
                    value = state.testText,
                    onValueChange = onTestTextChange,
                    label = { Text("Tekst do odczytania") },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tts_test_input"),
                    shape = MaterialTheme.shapes.medium,
                )

                // Speech rate & pitch controls
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Szybkość mowy", style = MaterialTheme.typography.bodySmall)
                        Text(
                            String.format(Locale.US, "%.2fx (%d%%)", state.testSpeechRate / 100f, state.testSpeechRate),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    Slider(
                        value = state.testSpeechRate.toFloat(),
                        onValueChange = { onSpeechRateChange(it.roundToInt()) },
                        valueRange = 50f..250f,
                        modifier = Modifier.testTag("speech_rate_slider"),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Wysokość głosu (Pitch)", style = MaterialTheme.typography.bodySmall)
                        Text(
                            String.format(Locale.US, "%.2fx (%d%%)", state.testPitch / 100f, state.testPitch),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    Slider(
                        value = state.testPitch.toFloat(),
                        onValueChange = { onPitchChange(it.roundToInt()) },
                        valueRange = 50f..200f,
                        modifier = Modifier.testTag("pitch_slider"),
                    )
                }

                // Compact Sleep Timer selector
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bedtime,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text("Wyłącznik czasowy", style = MaterialTheme.typography.labelLarge)
                        }
                        val remSeconds = state.sleepTimerRemainingSeconds
                        if (state.sleepTimerMinutes != null && remSeconds != null) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = MaterialTheme.shapes.small,
                            ) {
                                Text(
                                    text = if (state.isSynthesizing && !state.isPaused) {
                                        "Pozostało ${PhononReaderService.formatRemainingTime(remSeconds)}"
                                    } else {
                                        "Ustawiono ${PhononReaderService.formatRemainingTime(remSeconds)}"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                        .testTag("sleep_timer_countdown"),
                                )
                            }
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        PhononReaderService.SLEEP_TIMER_OPTIONS_MINUTES.forEach { mins ->
                            val selected = state.sleepTimerMinutes == mins
                            FilterChip(
                                selected = selected,
                                onClick = { onSetSleepTimer(mins) },
                                label = {
                                    Text(
                                        text = if (mins == null) "Wył." else "$mins min",
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                },
                                modifier = Modifier.testTag("sleep_timer_chip_${mins ?: 0}"),
                            )
                        }
                    }
                }

                if (state.isSynthesizing && state.previewingVoiceName == null) {
                    if (state.segmentTotalCount > 0 && state.segmentCurrentIndex > 0) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Postęp czytania",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = "Segment ${state.segmentCurrentIndex} / ${state.segmentTotalCount}",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.testTag("segment_progress_text"),
                                )
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        FilledTonalButton(
                            onClick = onSkipPreviousSegment,
                            enabled = state.segmentTotalCount > 0,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("prev_segment_button"),
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SkipPrevious,
                                contentDescription = "Poprzedni segment",
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(2.dp))
                            Text(
                                text = "Poprzedni",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        FilledTonalButton(
                            onClick = onTogglePausePlayback,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("pause_resume_test_button"),
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Icon(
                                imageVector = if (state.isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (state.isPaused) "Wznów" else "Pauza",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        FilledTonalButton(
                            onClick = onSkipNextSegment,
                            enabled = state.segmentTotalCount > 1 && state.segmentCurrentIndex < state.segmentTotalCount,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("next_segment_button"),
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Text(
                                text = "Następny",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.width(2.dp))
                            Icon(
                                imageVector = Icons.Rounded.SkipNext,
                                contentDescription = "Następny segment",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    Button(
                        onClick = onStopPlayback,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("play_test_button"),
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Zatrzymaj")
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = if (state.isSynthesizing) onStopPlayback else onPlayTest,
                            enabled = (state.activeModel != null || state.isSynthesizing) && !state.isExportingAudio,
                            colors = if (state.isSynthesizing) {
                                ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                            } else {
                                ButtonDefaults.buttonColors()
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 50.dp)
                                .testTag("play_test_button"),
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Icon(
                                imageVector = if (state.isSynthesizing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (state.isSynthesizing) "Zatrzymaj" else "Odtwórz test",
                                maxLines = 2,
                                textAlign = TextAlign.Center,
                            )
                        }

                        if (!state.isSynthesizing) {
                            OutlinedButton(
                                onClick = onExportAudio,
                                enabled = state.activeModel != null && state.testText.isNotBlank() && !state.isExportingAudio,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 50.dp)
                                    .testTag("export_m4a_button"),
                                shape = MaterialTheme.shapes.medium,
                            ) {
                                if (state.isExportingAudio) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.AudioFile,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (state.isExportingAudio) "Zapisywanie…" else "Zapisz audio (.m4a)",
                                    maxLines = 2,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = state.lastMetrics != null) {
                    state.lastMetrics?.let { m ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp)
                                    .testTag("synthesis_metrics_bar"),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MetricCell("TTFA", String.format(Locale.US, "%.0f ms", m.ttfaMs))
                                MetricCell("Generacja", String.format(Locale.US, "%.0f ms", m.totalMs))
                                MetricCell("Audio", String.format(Locale.US, "%.2f s", m.audioDurationMs / 1000.0))
                                MetricCell("RTF", String.format(Locale.US, "%.2fx", m.rtf))
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun MetricCell(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun EngineBadge(loadState: EngineLoadState) {
    val (label, color) = when (loadState) {
        is EngineLoadState.Idle -> "Bezczynny" to MaterialTheme.colorScheme.onSurfaceVariant
        is EngineLoadState.Loading -> "Ładowanie..." to MaterialTheme.colorScheme.tertiary
        is EngineLoadState.Ready -> "Gotowy" to MaterialTheme.colorScheme.secondary
        is EngineLoadState.Error -> "Błąd" to MaterialTheme.colorScheme.error
    }
    Surface(
        color = color.copy(alpha = 0.12f),
        shape = MaterialTheme.shapes.small,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(14.dp), tint = color)
            Text(label, style = MaterialTheme.typography.labelSmall, color = color)
        }
    }
}
