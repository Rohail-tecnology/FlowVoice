package com.flowvoice.app.ui.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.flowvoice.app.service.OverlayDictationService
import com.flowvoice.app.ui.screens.HistoryScreen
import com.flowvoice.app.ui.screens.HomeScreen
import com.flowvoice.app.ui.screens.OnboardingScreen
import com.flowvoice.app.ui.screens.SettingsScreen
import com.flowvoice.app.ui.state.DictationViewModel
import kotlinx.coroutines.launch

private enum class Destination(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    Home("home", "Home", Icons.Filled.GraphicEq, Icons.Outlined.GraphicEq),
    History("history", "Journal", Icons.AutoMirrored.Filled.MenuBook, Icons.AutoMirrored.Outlined.MenuBook),
    Settings("settings", "Studio", Icons.Filled.Tune, Icons.Outlined.Tune)
}

@Composable
fun FlowVoiceRoot(
    viewModel: DictationViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val amplitude by viewModel.amplitude.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val showMessage: (String) -> Unit = { message ->
        scope.launch { snackbarHostState.showSnackbar(message) }
    }

    if (!uiState.hasCompletedOnboarding) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbarHostState) }
        ) { innerPadding ->
            OnboardingScreen(
                uiState = uiState,
                amplitude = amplitude,
                onApplyPreset = viewModel::applyOnboardingPreset,
                onVerifyAndSaveApiKey = { key, onVerified ->
                    viewModel.verifyAndSaveApiKey(key) { ok, msg ->
                        onVerified(ok)
                        showMessage(msg)
                    }
                },
                onToggleRecording = viewModel::toggleRecording,
                onFinish = viewModel::completeOnboarding,
                onShowMessage = showMessage,
                modifier = Modifier.padding(innerPadding)
            )
        }
        return
    }

    val navigateTo: (Destination) -> Unit = { destination ->
        navController.navigate(destination.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            Column {
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.background,
                    tonalElevation = 0.dp
                ) {
                    Destination.entries.forEach { destination ->
                        val selected = currentRoute == destination.route
                        NavigationBarItem(
                            selected = selected,
                            onClick = { navigateTo(destination) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                            ),
                            icon = {
                                Icon(
                                    imageVector = if (selected) destination.selectedIcon else destination.unselectedIcon,
                                    contentDescription = destination.label
                                )
                            },
                            label = {
                                Text(
                                    text = destination.label,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Destination.Home.route,
            enterTransition = { fadeIn(tween(150)) },
            exitTransition = { fadeOut(tween(120)) },
            modifier = Modifier.padding(innerPadding)
        ) {
            composable(Destination.Home.route) {
                HomeScreen(
                    uiState = uiState,
                    amplitude = amplitude,
                    onToggleRecording = viewModel::toggleRecording,
                    onCancelRecording = viewModel::cancelRecording,
                    onRetryPending = viewModel::retryPendingTranscription,
                    onSaveOffline = { viewModel.savePendingRetryOffline(showMessage) },
                    onDiscardPending = viewModel::discardPendingRetry,
                    onDismissError = viewModel::dismissError,
                    onOpenSettings = { navigateTo(Destination.Settings) },
                    onBubbleModeChange = { mode ->
                        viewModel.updateBubbleMode(mode)
                        OverlayDictationService.refreshMode(context)
                    },
                    onCycleLanguage = {
                        viewModel.cycleQuickLanguage()
                        OverlayDictationService.refreshMode(context)
                    },
                    onReloadSettings = viewModel::reloadSettings,
                    onTranscribePending = { pending ->
                        viewModel.transcribePending(pending, showMessage)
                    },
                    onShowMessage = showMessage
                )
            }
            composable(Destination.History.route) {
                HistoryScreen(
                    transcripts = uiState.history,
                    dictionaryTerms = uiState.settings.personalDictionaryList(),
                    onAddDictionaryTerm = viewModel::addDictionaryTerm,
                    onDelete = viewModel::deleteTranscript,
                    onClearOlderThanDays = { days ->
                        viewModel.deleteHistoryOlderThanDays(days) { count ->
                            showMessage(
                                if (count == 0) "No notes older than $days days."
                                else "Deleted $count note${if (count == 1) "" else "s"} older than $days days."
                            )
                        }
                    },
                    onClearAll = viewModel::clearHistory,
                    onEditSave = { id, text, label, originalText ->
                        var learnedPair: String? = null
                        viewModel.updateTranscriptText(
                            id = id,
                            newText = text,
                            toneLabel = label,
                            originalText = originalText,
                            onLearned = { learnedPair = it }
                        )
                        val msg = if (learnedPair != null) {
                            "Note updated · Learned: $learnedPair"
                        } else {
                            "Note updated."
                        }
                        showMessage(msg)
                    },
                    onRepolish = { transcript, mode ->
                        viewModel.repolishTranscript(transcript, mode, showMessage)
                    },
                    onTranscribePending = { pending ->
                        viewModel.transcribePending(pending, showMessage)
                    },
                    onShowMessage = showMessage
                )
            }
            composable(Destination.Settings.route) {
                SettingsScreen(
                    uiState = uiState,
                    onSaveApiKey = { key, onSuccess ->
                        viewModel.saveApiKey(key) { ok, msg ->
                            if (ok) onSuccess()
                            showMessage(msg)
                        }
                    },
                    onClearApiKey = {
                        viewModel.clearApiKey()
                        showMessage("API key removed.")
                    },
                    onTestApiKey = viewModel::testApiKey,
                    onLanguageChange = { code ->
                        viewModel.updateLanguage(code)
                        OverlayDictationService.refreshMode(context)
                    },
                    onRemoveFillersChange = viewModel::updateRemoveFillers,
                    onToneModeChange = viewModel::updateToneMode,
                    onCustomPromptSave = { prompt ->
                        viewModel.updateCustomPrompt(prompt)
                        showMessage("Custom prompt saved.")
                    },
                    onDictionarySave = { terms ->
                        viewModel.updatePersonalDictionary(terms)
                        showMessage("Dictionary updated.")
                    },
                    onSnippetsSave = { rules ->
                        viewModel.updateSnippets(rules)
                        showMessage("Snippets saved.")
                    },
                    onThemeModeChange = viewModel::updateThemeMode,
                    onBubbleModeChange = { mode ->
                        viewModel.updateBubbleMode(mode)
                        OverlayDictationService.refreshMode(context)
                    },
                    onSttModelChange = viewModel::updateSttModel,
                    onPolishModelChange = viewModel::updatePolishModel,
                    onAdaptiveFallbackChange = viewModel::updateAdaptiveAccuracyFallback,
                    onSmartPerAppChange = viewModel::updateSmartPerAppTone,
                    onCommandModeChange = viewModel::updateCommandMode,
                    onSoundCuesChange = viewModel::updateSoundCues,
                    onLocalAudioReplayChange = viewModel::updateLocalAudioReplay,
                    onAdvancedLearningChange = viewModel::updateAdvancedLearning,
                    onClearLearnedCorrections = {
                        viewModel.clearLearnedCorrections()
                        showMessage("Learned fixes cleared.")
                    },
                    onImportBackup = { raw ->
                        viewModel.importVocabularyBackup(raw, showMessage)
                    },
                    onShowMessage = showMessage,
                    onReplayOnboarding = viewModel::replayOnboarding
                )
            }
        }
    }
}
