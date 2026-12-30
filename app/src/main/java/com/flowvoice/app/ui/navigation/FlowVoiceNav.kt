package com.flowvoice.app.ui.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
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
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.flowvoice.app.ui.screens.HistoryScreen
import com.flowvoice.app.ui.screens.HomeScreen
import com.flowvoice.app.ui.screens.SettingsScreen
import com.flowvoice.app.ui.state.DictationViewModel
import kotlinx.coroutines.launch

private enum class Destination(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    Home("home", "Home", Icons.Filled.Mic, Icons.Outlined.Mic),
    History("history", "History", Icons.Filled.History, Icons.Outlined.History),
    Settings("settings", "Settings", Icons.Filled.Settings, Icons.Outlined.Settings)
}

@Composable
fun FlowVoiceRoot(
    viewModel: DictationViewModel = hiltViewModel()
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val showMessage: (String) -> Unit = { message ->
        scope.launch { snackbarHostState.showSnackbar(message) }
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
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                Destination.entries.forEach { destination ->
                    val selected = currentRoute == destination.route
                    NavigationBarItem(
                        selected = selected,
                        onClick = { navigateTo(destination) },
                        icon = {
                            Icon(
                                imageVector = if (selected) destination.selectedIcon else destination.unselectedIcon,
                                contentDescription = destination.label
                            )
                        },
                        label = { Text(destination.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Destination.Home.route,
            modifier = Modifier.padding(innerPadding)
        ) {
            composable(Destination.Home.route) {
                HomeScreen(
                    uiState = uiState,
                    onToggleRecording = viewModel::toggleRecording,
                    onDismissError = viewModel::dismissError,
                    onOpenSettings = { navigateTo(Destination.Settings) },
                    onShowMessage = showMessage
                )
            }
            composable(Destination.History.route) {
                HistoryScreen(
                    transcripts = uiState.history,
                    onDelete = viewModel::deleteTranscript,
                    onClearAll = viewModel::clearHistory,
                    onShowMessage = showMessage
                )
            }
            composable(Destination.Settings.route) {
                SettingsScreen(
                    hasApiKey = uiState.hasApiKey,
                    settings = uiState.settings,
                    onSaveApiKey = { key ->
                        viewModel.saveApiKey(key)
                        showMessage("API key saved securely.")
                    },
                    onClearApiKey = {
                        viewModel.clearApiKey()
                        showMessage("API key removed.")
                    },
                    onLanguageChange = viewModel::updateLanguage,
                    onRemoveFillersChange = viewModel::updateRemoveFillers,
                    onToneModeChange = viewModel::updateToneMode,
                    onDictionarySave = { terms ->
                        viewModel.updatePersonalDictionary(terms)
                        showMessage("Personal dictionary saved.")
                    }
                )
            }
        }
    }
}
