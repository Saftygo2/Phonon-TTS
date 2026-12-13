package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.example.phonon.SharedTextHelper
import com.example.ui.PhononApp
import com.example.ui.PhononViewModel
import com.example.ui.theme.PhononTtsTheme

class MainActivity : ComponentActivity() {
    private val viewModel: PhononViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleShareIntent(intent)
        setContent {
            PhononTtsTheme {
                PhononApp(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshSystemStatus()
        viewModel.refreshInstalledModels()
    }

    private fun handleShareIntent(incomingIntent: Intent?) {
        if (incomingIntent?.action != Intent.ACTION_SEND) return
        val mime = incomingIntent.type
        if (mime != null && !mime.startsWith("text/")) return

        val shared = SharedTextHelper.extractSharedText(
            subject = incomingIntent.getStringExtra(Intent.EXTRA_SUBJECT),
            text = incomingIntent.getStringExtra(Intent.EXTRA_TEXT),
        )
        incomingIntent.action = null
        if (!shared.isNullOrBlank()) {
            viewModel.handleSharedText(shared)
        }
    }
}
