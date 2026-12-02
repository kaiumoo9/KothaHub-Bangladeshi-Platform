package com.example.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.notifications.KothaHubNotificationManager
import com.example.ui.components.FeedShimmerOverlay
import com.example.ui.components.KothaHubWebView
import com.example.ui.components.OfflineConnectionScreen
import com.example.ui.components.OfflineStatusBanner

@Composable
fun KothaHubAppScreen(
    viewModel: SocialShellViewModel
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    val permissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ -> }

    LaunchedEffect(Unit) {
        // Ensure notification channels exist immediately and request needed runtime permissions
        KothaHubNotificationManager(context)

        val permissionsToRequest = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
        }.filter { permission ->
            ContextCompat.checkSelfPermission(context, permission) !=
                PackageManager.PERMISSION_GRANTED
        }

        if (permissionsToRequest.isNotEmpty()) {
            permissionsLauncher.launch(permissionsToRequest.toTypedArray())
        }
    }

    var fullscreenCustomView by remember { mutableStateOf<View?>(null) }
    var fullscreenCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }

    LaunchedEffect(viewModel.userNotices) {
        viewModel.userNotices.collect { stringResId ->
            snackbarHostState.showSnackbar(context.getString(stringResId))
        }
    }

    fun exitFullscreen() {
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCustomView = null
        fullscreenCallback = null
        viewModel.setFullscreenVideoActive(false)
    }

    BackHandler(enabled = fullscreenCustomView != null || uiState.canGoBack) {
        if (fullscreenCustomView != null) {
            exitFullscreen()
        } else if (uiState.canGoBack) {
            viewModel.onBackTapped()
        }
    }

    val isDisconnected = uiState.connectionState is ConnectionUiState.Disconnected
    val isLoading = uiState.connectionState is ConnectionUiState.Loading
    val animatedProgress by animateFloatAsState(
        targetValue = (uiState.pageProgress / 100f).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 180, easing = LinearEasing),
        label = "page_progress"
    )

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.surface,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
            ) {
                KothaHubWebView(
                    isDisconnected = isDisconnected,
                    textZoomPercent = 100,
                    initialUrl = { viewModel.getInitialLoadUrl() },
                    isCurrentlyOnline = { viewModel.isCurrentlyOnline() },
                    commands = viewModel.commands,
                    onPageStarted = viewModel::onPageStarted,
                    onFirstMeaningfulPaint = viewModel::onFirstMeaningfulPaint,
                    onProgressChanged = viewModel::onProgressChanged,
                    onPageFinished = viewModel::onPageFinished,
                    onDomInspectionJson = {},
                    onNavigationHistoryChanged = viewModel::onNavigationHistoryChanged,
                    onOfflineWhileBrowsing = viewModel::onOfflineWhileBrowsing,
                    onConnectionError = viewModel::onConnectionError,
                    onUserNotice = viewModel::notifyMessage,
                    onShowFullscreenView = { customView, callback ->
                        fullscreenCustomView = customView
                        fullscreenCallback = callback
                        viewModel.setFullscreenVideoActive(true)
                    },
                    onHideFullscreenView = {
                        fullscreenCustomView = null
                        fullscreenCallback = null
                        viewModel.setFullscreenVideoActive(false)
                    },
                    modifier = Modifier.fillMaxSize()
                )

                // Subtle top progress indicator only while actively loading a page
                if (isLoading && !uiState.showInitialShimmer && uiState.pageProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { animatedProgress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp)
                            .align(Alignment.TopCenter),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = Color.Transparent
                    )
                }

                // Native Facebook-style shimmer overlay dismissed instantly on first visual frame
                androidx.compose.animation.AnimatedVisibility(
                    visible = uiState.showInitialShimmer && !isDisconnected,
                    enter = fadeIn(tween(30)),
                    exit = fadeOut(tween(40))
                ) {
                    FeedShimmerOverlay()
                }

                // Compact floating "No Internet" alert pill shown above the open homepage
                androidx.compose.animation.AnimatedVisibility(
                    visible = uiState.showOfflineBanner && !isDisconnected,
                    enter = fadeIn(tween(120)),
                    exit = fadeOut(tween(120)),
                    modifier = Modifier.align(Alignment.TopCenter)
                ) {
                    OfflineStatusBanner(onRetry = { viewModel.retryConnection() })
                }

                // URL-free native offline and connection recovery screen
                val disconnectedState = uiState.connectionState as? ConnectionUiState.Disconnected
                androidx.compose.animation.AnimatedVisibility(
                    visible = disconnectedState != null,
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(180))
                ) {
                    if (disconnectedState != null) {
                        OfflineConnectionScreen(
                            errorType = disconnectedState.reason,
                            onRetry = { viewModel.retryConnection() }
                        )
                    }
                }
            }
        }

        // Fullscreen video overlay
        fullscreenCustomView?.let { videoView ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .safeDrawingPadding()
            ) {
                AndroidView(
                    factory = {
                        (videoView.parent as? ViewGroup)?.removeView(videoView)
                        videoView
                    },
                    modifier = Modifier.fillMaxSize()
                )

                FilledTonalIconButton(
                    onClick = { exitFullscreen() },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(16.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("exit_fullscreen_button"),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = Color.Black.copy(alpha = 0.65f),
                        contentColor = Color.White
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.cd_exit_fullscreen)
                    )
                }
            }
        }
    }
}
