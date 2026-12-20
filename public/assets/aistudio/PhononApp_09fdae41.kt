package com.example.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.phonon.AudioFileExporter

private data class PhononTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String,
)

private val PHONON_TABS = listOf(
    PhononTab("Status", Icons.Rounded.GraphicEq, Icons.Outlined.GraphicEq, "tab_status_test"),
    PhononTab("Modele", Icons.Rounded.Inventory2, Icons.Outlined.Inventory2, "tab_models"),
    PhononTab("Ustawienia", Icons.Rounded.Tune, Icons.Outlined.Tune, "tab_voices_settings"),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhononApp(
    viewModel: PhononViewModel,
    initialTab: Int = 0,
    isEmbeddedSettings: Boolean = false,
    onNavigateBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable { mutableIntStateOf(initialTab.coerceIn(0, PHONON_TABS.lastIndex)) }

    BackHandler(enabled = selectedTab != 0 && !isEmbeddedSettings) {
        selectedTab = 0
    }

    LaunchedEffect(state.requestedTab) {
        val target = state.requestedTab
        if (target != null) {
            selectedTab = target.coerceIn(0, PHONON_TABS.lastIndex)
            viewModel.consumeRequestedTab()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ -> }

    val ensureNotificationPermissionIfNeeded: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(state.isSynthesizing) {
        if (state.isSynthesizing) {
            ensureNotificationPermissionIfNeeded()
        }
    }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            viewModel.importLocalFolder(uri)
        }
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            viewModel.exportBackupToUri(uri)
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.importBackupFromUri(uri)
        }
    }

    val importVoiceLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.importVoiceFromUri(uri)
        }
    }

    val exportAudioLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(AudioFileExporter.EXPORT_MIME_TYPE),
    ) { uri ->
        if (uri != null) {
            viewModel.exportTestAudioToM4a(uri)
        }
    }

    val openSystemTtsSettings: () -> Unit = {
        runCatching {
            context.startActivity(Intent("com.android.settings.TTS_SETTINGS"))
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        val useRail = maxWidth >= 680.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = if (isEmbeddedSettings) "Ustawienia Phonon TTS" else "Phonon TTS",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "Gradium • 15 języków • On-Device CPU",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    navigationIcon = {
                        if (isEmbeddedSettings && onNavigateBack != null) {
                            IconButton(
                                onClick = onNavigateBack,
                                modifier = Modifier.testTag("settings_back_button"),
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Powrót")
                            }
                        }
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        PHONON_TABS.forEachIndexed { idx, tab ->
                            val selected = selectedTab == idx
                            NavigationBarItem(
                                selected = selected,
                                onClick = { selectedTab = idx },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label,
                                    )
                                },
                                label = { Text(tab.label, maxLines = 1, softWrap = false) },
                                modifier = Modifier.testTag(tab.testTag),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (useRail) {
                    NavigationRail(modifier = Modifier.fillMaxHeight()) {
                        PHONON_TABS.forEachIndexed { idx, tab ->
                            val selected = selectedTab == idx
                            NavigationRailItem(
                                selected = selected,
                                onClick = { selectedTab = idx },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label,
                                    )
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.testTag),
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxHeight()
                            .widthIn(max = 720.dp)
                            .fillMaxWidth(),
                    ) {
                        AnimatedVisibility(visible = state.errorMessage != null || state.statusMessage != null) {
                            val isError = state.errorMessage != null
                            val msg = state.errorMessage ?: state.statusMessage.orEmpty()
                            Surface(
                                color = if (isError) {
                                    MaterialTheme.colorScheme.errorContainer
                                } else {
                                    MaterialTheme.colorScheme.secondaryContainer
                                },
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp)
                                    .testTag(if (isError) "error_banner" else "status_banner"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = msg,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isError) {
                                            MaterialTheme.colorScheme.onErrorContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    IconButton(
                                        onClick = viewModel::dismissMessages,
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            Icons.Rounded.Close,
                                            contentDescription = "Zamknij komunikat",
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }

                        when (selectedTab) {
                            0 -> StatusTestTab(
                                state = state,
                                onOpenSystemTtsSettings = openSystemTtsSettings,
                                onRefreshStatus = viewModel::refreshSystemStatus,
                                onSelectModel = viewModel::selectModel,
                                onSelectVoice = viewModel::selectVoice,
                                onPreviewVoice = viewModel::previewVoice,
                                onSelectLanguage = viewModel::selectLanguage,
                                onTestTextChange = viewModel::updateTestText,
                                onSpeechRateChange = viewModel::updateSpeechRate,
                                onPitchChange = viewModel::updatePitch,
                                onPlayTest = {
                                    ensureNotificationPermissionIfNeeded()
                                    viewModel.playTest()
                                },
                                onTogglePausePlayback = viewModel::togglePausePlayback,
                                onSkipPreviousSegment = viewModel::skipToPreviousSegment,
                                onSkipNextSegment = viewModel::skipToNextSegment,
                                onSetSleepTimer = viewModel::setSleepTimer,
                                onStopPlayback = viewModel::stopPlayback,
                                onExportAudio = {
                                    exportAudioLauncher.launch(AudioFileExporter.DEFAULT_EXPORT_FILE_NAME)
                                },
                                onGoToModels = { selectedTab = 1 },
                                modifier = Modifier.weight(1f),
                            )

                            1 -> ModelsTab(
                                state = state,
                                onDownloadModel = viewModel::downloadModel,
                                onSelectModel = viewModel::selectModel,
                                onDeleteModel = viewModel::deleteModel,
                                onImportLocalFolder = { folderPicker.launch(null) },
                                modifier = Modifier.weight(1f),
                            )

                            2 -> VoicesSettingsTab(
                                state = state,
                                onTokenChange = viewModel::updateTokenInput,
                                onSaveToken = viewModel::saveHfToken,
                                onClearToken = viewModel::clearHfToken,
                                onHeadingPauseChange = viewModel::updateHeadingPauseMs,
                                onParagraphPauseChange = viewModel::updateParagraphPauseMs,
                                onAutoProsodyEnabledChange = viewModel::updateAutoProsodyEnabled,
                                onExpressionIntensityChange = viewModel::updateExpressionIntensityPercent,
                                onImportVoice = { importVoiceLauncher.launch(arrayOf("*/*")) },
                                onSamplingTemperatureChange = viewModel::updateSamplingTemperaturePercent,
                                onDynamicTemperatureEnabledChange = viewModel::updateDynamicTemperatureEnabled,
                                onPolishNormalizationEnabledChange = viewModel::updatePolishNormalizationEnabled,
                                onAutoEnglishPronunciationEnabledChange = viewModel::updateAutoEnglishPronunciationEnabled,
                                onSkipFootnotesAndSeparatorsChange = viewModel::updateSkipFootnotesAndSeparators,
                                onSmartBatterySaverEnabledChange = viewModel::updateSmartBatterySaverEnabled,
                                onLookaheadPrefetchEnabledChange = viewModel::updateLookaheadPrefetchEnabled,
                                onCustomDictOriginalChange = viewModel::updateCustomDictOriginalInput,
                                onCustomDictPhoneticChange = viewModel::updateCustomDictPhoneticInput,
                                onAddCustomDictRule = viewModel::addCustomPronunciationRule,
                                onRemoveCustomDictRule = viewModel::removeCustomPronunciationRule,
                                onExportBackup = { exportBackupLauncher.launch("phonon-tts-backup.json") },
                                onImportBackup = {
                                    importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                                },
                                onSelectDialogueVoice = viewModel::selectDialogueVoice,
                                onSelectVoice = viewModel::selectVoice,
                                onPreviewVoice = viewModel::previewVoice,
                                onDeleteLocalVoice = viewModel::deleteLocalVoice,
                                onRefreshCatalog = viewModel::refreshVoiceCatalog,
                                onDownloadCatalogVoice = viewModel::downloadCatalogVoice,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}
