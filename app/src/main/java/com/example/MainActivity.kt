package com.example

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.ActionMode
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.example.notifications.KothaHubNotificationManager
import com.example.ui.KothaHubAppScreen
import com.example.ui.SocialShellViewModel
import com.example.ui.theme.KothaHubTheme

class MainActivity : ComponentActivity() {

    private val viewModel: SocialShellViewModel by viewModels()
    private var activeActionMode: ActionMode? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            window.decorView.importantForAutofill =
                View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        handleNotificationIntent(intent)
        setContent {
            KothaHubTheme {
                KothaHubAppScreen(viewModel = viewModel)
            }
        }
    }

    override fun onActionModeStarted(mode: ActionMode?) {
        super.onActionModeStarted(mode)
        activeActionMode = mode
    }

    override fun onActionModeFinished(mode: ActionMode?) {
        if (activeActionMode === mode) {
            activeActionMode = null
        }
        super.onActionModeFinished(mode)
    }

    override fun onPause() {
        val mode = activeActionMode
        activeActionMode = null
        runCatching { mode?.finish() }
        super.onPause()
    }

    override fun onDestroy() {
        val mode = activeActionMode
        activeActionMode = null
        runCatching { mode?.finish() }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationIntent(intent)
    }

    private fun handleNotificationIntent(intent: Intent?) {
        val targetUrl = intent?.getStringExtra(KothaHubNotificationManager.EXTRA_TARGET_URL)
        if (!targetUrl.isNullOrBlank()) {
            viewModel.openNotificationTarget(targetUrl)
        }
    }
}
