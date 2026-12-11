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
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import kotlinx.coroutines.delay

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
    var activePushAlert by remember {
        mutableStateOf<KothaHubNotificationManager.Companion.InAppPushAlert?>(null)
    }

    LaunchedEffect(Unit) {
        KothaHubNotificationManager.inAppAlerts.collect { alert ->
            activePushAlert = alert
        }
    }

    LaunchedEffect(activePushAlert?.id) {
        if (activePushAlert != null) {
            delay(4200)
            activePushAlert = null
        }
    }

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

                // Native branded logo + loading dots overlay dismissed on first visual frame
                androidx.compose.animation.AnimatedVisibility(
                    visible = uiState.showInitialShimmer && !isDisconnected,
                    enter = fadeIn(tween(30)),
                    exit = fadeOut(tween(110))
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

                // Live top heads-up push card shown inside app immediately on reconnect/arrival
                androidx.compose.animation.AnimatedVisibility(
                    visible = activePushAlert != null,
                    enter = slideInVertically(tween(220)) { -it } + fadeIn(tween(180)),
                    exit = slideOutVertically(tween(180)) { -it } + fadeOut(tween(160)),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    activePushAlert?.let { alert ->
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            tonalElevation = 6.dp,
                            shadowElevation = 8.dp,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .widthIn(max = 460.dp)
                                .fillMaxWidth()
                                .clickable {
                                    val target = alert.targetUrl
                                    activePushAlert = null
                                    if (!target.isNullOrBlank()) {
                                        viewModel.openNotificationTarget(target)
                                    }
                                }
                                .testTag("in_app_push_banner")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Image(
                                    painter = painterResource(id = R.drawable.img_kothahub_logo),
                                    contentDescription = stringResource(R.string.cd_brand_logo),
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = alert.title,
                                        style = MaterialTheme.typography.titleSmall.copy(
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = alert.body,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = { activePushAlert = null },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.cd_exit_fullscreen),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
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
