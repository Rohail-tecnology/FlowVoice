package com.flowvoice.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flowvoice.app.ui.navigation.FlowVoiceRoot
import com.flowvoice.app.ui.state.DictationViewModel
import com.flowvoice.app.ui.theme.FlowVoiceTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val viewModel: DictationViewModel = hiltViewModel()
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            FlowVoiceTheme(themeMode = uiState.settings.themeMode) {
                FlowVoiceRoot(viewModel = viewModel)
            }
        }
    }
}
