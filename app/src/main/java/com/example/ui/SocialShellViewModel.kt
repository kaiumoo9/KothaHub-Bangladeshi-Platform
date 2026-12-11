package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.network.NetworkMonitor
import com.example.notifications.KothaHubNotificationSyncJobService
import com.example.webview.KothaHubWebConfig
import com.example.webview.KothaHubWebConfig.ConnectionErrorType
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface ConnectionUiState {
    data object Loading : ConnectionUiState
    data object Ready : ConnectionUiState
    data class Disconnected(val reason: ConnectionErrorType) : ConnectionUiState
}

sealed interface WebViewCommand {
    data class LoadUrl(val url: String) : WebViewCommand
    data object Reload : WebViewCommand
    data object GoBack : WebViewCommand
}

data class SocialShellUiState(
    val isOnline: Boolean = true,
    val connectionState: ConnectionUiState = ConnectionUiState.Loading,
    val pageProgress: Int = 0,
    val showInitialShimmer: Boolean = true,
    val showOfflineBanner: Boolean = false,
    val canGoBack: Boolean = false,
    val hasFullscreenVideo: Boolean = false
)

class SocialShellViewModel(application: Application) : AndroidViewModel(application) {

    private val networkMonitor = NetworkMonitor(application)

    private var lastAttemptedInternalUrl: String = KothaHubWebConfig.ENTRY_ENDPOINT
    private var hasCompletedInitialLoad: Boolean = false
    private var offlineDebounceJob: Job? = null

    private val _uiState = MutableStateFlow(
        SocialShellUiState(
            isOnline = networkMonitor.isCurrentlyOnline(),
            connectionState = ConnectionUiState.Loading,
            showInitialShimmer = true,
            showOfflineBanner = !networkMonitor.isCurrentlyOnline()
        )
    )
    val uiState: StateFlow<SocialShellUiState> = _uiState.asStateFlow()

    private val _commands = MutableSharedFlow<WebViewCommand>(extraBufferCapacity = 16)
    val commands: SharedFlow<WebViewCommand> = _commands.asSharedFlow()

    private val _userNotices = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    val userNotices: SharedFlow<Int> = _userNotices.asSharedFlow()

    init {
        viewModelScope.launch {
            networkMonitor.isOnline.collect { online ->
                offlineDebounceJob?.cancel()

                if (online) {
                    val wasDisconnected =
                        _uiState.value.connectionState is ConnectionUiState.Disconnected
                    val wasShowingBanner = _uiState.value.showOfflineBanner
                    val wasOffline = !_uiState.value.isOnline
                    _uiState.update { it.copy(isOnline = true, showOfflineBanner = false) }
                    if (wasDisconnected || wasShowingBanner || wasOffline) {
                        KothaHubNotificationSyncJobService.scheduleImmediateCheck(
                            context = getApplication(),
                            minimumLatencyMs = 0L
                        )
                    }
                    if (wasDisconnected || (wasShowingBanner && !hasCompletedInitialLoad)) {
                        retryConnection()
                    }
                } else {
                    // Debounce 1200ms so brief Wi-Fi <-> 4G handoffs never flash an offline alert
                    offlineDebounceJob = viewModelScope.launch {
                        delay(1200)
                        if (!networkMonitor.isCurrentlyOnline()) {
                            if (hasCompletedInitialLoad) {
                                // Keep homepage visible underneath and show compact top offline banner
                                _uiState.update {
                                    it.copy(isOnline = false, showOfflineBanner = true)
                                }
                            } else {
                                _uiState.update {
                                    it.copy(
                                        isOnline = false,
                                        showOfflineBanner = true
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun isCurrentlyOnline(): Boolean = networkMonitor.isCurrentlyOnline()

    /**
     * Always returns the target endpoint so WebView can display cached homepage content
     * even when offline, overlaid with the compact "No Internet" banner.
     */
    fun getInitialLoadUrl(): String = lastAttemptedInternalUrl

    fun onPageStarted(url: String?) {
        if (url == KothaHubWebConfig.BLANK_PAGE) return
        val online = networkMonitor.isCurrentlyOnline()
        if (KothaHubWebConfig.isInternalUrl(url)) {
            lastAttemptedInternalUrl = KothaHubWebConfig.sanitizeToSafeLoadUrl(url)
        }
        _uiState.update {
            it.copy(
                isOnline = online,
                connectionState = ConnectionUiState.Loading,
                pageProgress = 12,
                showInitialShimmer = !hasCompletedInitialLoad,
                showOfflineBanner = !online
            )
        }
    }

    fun onFirstMeaningfulPaint() {
        if (_uiState.value.connectionState is ConnectionUiState.Disconnected) return
        hasCompletedInitialLoad = true
        _uiState.update {
            it.copy(
                showInitialShimmer = false,
                showOfflineBanner = !networkMonitor.isCurrentlyOnline()
            )
        }
    }

    fun onProgressChanged(
        newProgress: Int,
        canGoBack: Boolean,
        @Suppress("UNUSED_PARAMETER") canGoForward: Boolean
    ) {
        val current = _uiState.value
        if (current.connectionState is ConnectionUiState.Disconnected) return

        val finished = newProgress >= 40
        if (finished) {
            hasCompletedInitialLoad = true
        }
        _uiState.update {
            it.copy(
                pageProgress = newProgress.coerceIn(0, 100),
                canGoBack = canGoBack,
                showInitialShimmer = if (finished) false else it.showInitialShimmer,
                connectionState = if (newProgress >= 100) ConnectionUiState.Ready else it.connectionState,
                showOfflineBanner = !networkMonitor.isCurrentlyOnline()
            )
        }
    }

    fun onPageFinished(
        url: String?,
        canGoBack: Boolean,
        @Suppress("UNUSED_PARAMETER") canGoForward: Boolean
    ) {
        if (url == KothaHubWebConfig.BLANK_PAGE) return
        if (_uiState.value.connectionState is ConnectionUiState.Disconnected) return

        hasCompletedInitialLoad = true
        _uiState.update {
            it.copy(
                connectionState = ConnectionUiState.Ready,
                pageProgress = 100,
                showInitialShimmer = false,
                canGoBack = canGoBack,
                showOfflineBanner = !networkMonitor.isCurrentlyOnline()
            )
        }
    }

    fun onNavigationHistoryChanged(
        canGoBack: Boolean,
        @Suppress("UNUSED_PARAMETER") canGoForward: Boolean
    ) {
        _uiState.update { it.copy(canGoBack = canGoBack) }
    }

    fun onOfflineWhileBrowsing() {
        _uiState.update {
            it.copy(
                isOnline = false,
                showInitialShimmer = false,
                showOfflineBanner = true
            )
        }
    }

    fun onConnectionError(reason: ConnectionErrorType) {
        hasCompletedInitialLoad = false
        _uiState.update {
            it.copy(
                isOnline = networkMonitor.isCurrentlyOnline(),
                connectionState = ConnectionUiState.Disconnected(reason),
                showInitialShimmer = false,
                showOfflineBanner = false,
                pageProgress = 0
            )
        }
    }

    fun notifyMessage(stringResId: Int) {
        _userNotices.tryEmit(stringResId)
    }

    fun onBackTapped() {
        if (_uiState.value.canGoBack) {
            _commands.tryEmit(WebViewCommand.GoBack)
        }
    }

    fun retryConnection() {
        val online = networkMonitor.isCurrentlyOnline()
        if (!online) {
            if (hasCompletedInitialLoad &&
                _uiState.value.connectionState !is ConnectionUiState.Disconnected
            ) {
                _uiState.update { it.copy(isOnline = false, showOfflineBanner = true) }
            } else {
                // Attempt cache-backed homepage load first; falls back to compact dialog only if cache empty
                _uiState.update {
                    it.copy(
                        isOnline = false,
                        connectionState = ConnectionUiState.Loading,
                        showOfflineBanner = true
                    )
                }
                _commands.tryEmit(WebViewCommand.LoadUrl(KothaHubWebConfig.ENTRY_ENDPOINT))
            }
            return
        }
        val safeTarget = KothaHubWebConfig.sanitizeToSafeLoadUrl(lastAttemptedInternalUrl)
        _uiState.update {
            it.copy(
                isOnline = true,
                connectionState = ConnectionUiState.Loading,
                pageProgress = 10,
                showInitialShimmer = !hasCompletedInitialLoad,
                showOfflineBanner = false
            )
        }
        _commands.tryEmit(WebViewCommand.LoadUrl(safeTarget))
    }

    fun openNotificationTarget(url: String?) {
        if (!KothaHubWebConfig.isInternalUrl(url)) return
        val safeTarget = KothaHubWebConfig.sanitizeToSafeLoadUrl(url)
        lastAttemptedInternalUrl = safeTarget
        if (!networkMonitor.isCurrentlyOnline()) {
            onOfflineWhileBrowsing()
            return
        }
        _uiState.update {
            it.copy(
                connectionState = ConnectionUiState.Loading,
                pageProgress = 12,
                showOfflineBanner = false
            )
        }
        _commands.tryEmit(WebViewCommand.LoadUrl(safeTarget))
    }

    fun setFullscreenVideoActive(active: Boolean) {
        _uiState.update { it.copy(hasFullscreenVideo = active) }
    }

    override fun onCleared() {
        offlineDebounceJob?.cancel()
        networkMonitor.dispose()
        super.onCleared()
    }
}
