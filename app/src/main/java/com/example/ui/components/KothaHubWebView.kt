package com.example.ui.components

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Message
import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.notifications.KothaHubNotificationManager
import com.example.notifications.KothaHubNotificationStateStore
import com.example.notifications.KothaHubNotificationSyncJobService
import com.example.permissions.ContactsHelper
import com.example.ui.WebViewCommand
import com.example.webview.KothaHubNotificationBridge
import com.example.webview.KothaHubTimeZoneHelper
import com.example.webview.KothaHubVideoThumbHelper
import com.example.webview.KothaHubWebConfig
import com.example.webview.KothaHubWebConfig.ConnectionErrorType
import kotlinx.coroutines.flow.SharedFlow
import java.io.File

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun KothaHubWebView(
    isDisconnected: Boolean,
    textZoomPercent: Int,
    initialUrl: () -> String,
    isCurrentlyOnline: () -> Boolean,
    commands: SharedFlow<WebViewCommand>,
    onPageStarted: (String?) -> Unit,
    onFirstMeaningfulPaint: () -> Unit,
    onProgressChanged: (Int, Boolean, Boolean) -> Unit,
    onPageFinished: (String?, Boolean, Boolean) -> Unit,
    onDomInspectionJson: (String?) -> Unit,
    onNavigationHistoryChanged: (Boolean, Boolean) -> Unit,
    onOfflineWhileBrowsing: () -> Unit,
    onConnectionError: (ConnectionErrorType) -> Unit,
    onUserNotice: (Int) -> Unit,
    onShowFullscreenView: (View, WebChromeClient.CustomViewCallback) -> Unit,
    onHideFullscreenView: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val currentIsOnline by rememberUpdatedState(isCurrentlyOnline)
    val currentOnPageStarted by rememberUpdatedState(onPageStarted)
    val currentOnFirstMeaningfulPaint by rememberUpdatedState(onFirstMeaningfulPaint)
    val currentOnProgressChanged by rememberUpdatedState(onProgressChanged)
    val currentOnPageFinished by rememberUpdatedState(onPageFinished)
    val currentOnNavChanged by rememberUpdatedState(onNavigationHistoryChanged)
    val currentOnOfflineWhileBrowsing by rememberUpdatedState(onOfflineWhileBrowsing)
    val currentOnConnectionError by rememberUpdatedState(onConnectionError)
    val currentOnUserNotice by rememberUpdatedState(onUserNotice)
    val currentOnShowFullscreen by rememberUpdatedState(onShowFullscreenView)
    val currentOnHideFullscreen by rememberUpdatedState(onHideFullscreenView)

    var webViewGeneration by remember { mutableStateOf(0) }
    var hideWebViewUntilHealthyPaint by remember(webViewGeneration) { mutableStateOf(false) }
    var hasRenderedContent by remember(webViewGeneration) { mutableStateOf(false) }
    var pendingFileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    var pendingCaptureUri by remember { mutableStateOf<Uri?>(null) }
    var pendingMediaPermissionRequest by remember { mutableStateOf<PermissionRequest?>(null) }
    var pendingCameraActionAfterPermission by remember { mutableStateOf(false) }
    var pendingGeolocationOrigin by remember { mutableStateOf<String?>(null) }
    var pendingGeolocationCallback by remember { mutableStateOf<GeolocationPermissions.Callback?>(null) }
    var activeTimeZoneInfo by remember {
        mutableStateOf(KothaHubTimeZoneHelper.resolveDeviceTimeZone(context))
    }

    val geolocationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val origin = pendingGeolocationOrigin
        val callback = pendingGeolocationCallback
        pendingGeolocationOrigin = null
        pendingGeolocationCallback = null
        if (callback != null && origin != null) {
            callback.invoke(origin, granted, granted)
        }
    }

    fun deliverFileUris(uris: Array<Uri>?) {
        pendingFileCallback?.onReceiveValue(uris)
        pendingFileCallback = null
        pendingCaptureUri = null
    }

    fun createTempCaptureUri(): Uri? {
        return runCatching {
            val dir = File(context.cacheDir, "captures").apply { mkdirs() }
            val file = File(dir, "kothahub_${System.currentTimeMillis()}.jpg")
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
        }.getOrNull()
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { saved ->
        val uri = pendingCaptureUri
        if (saved && uri != null) {
            deliverFileUris(arrayOf(uri))
        } else {
            deliverFileUris(null)
        }
    }

    val webPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val req = pendingMediaPermissionRequest
        pendingMediaPermissionRequest = null
        if (req != null) {
            val allowedResources = mutableListOf<String>()
            if (req.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) {
                val micOk = grants[Manifest.permission.RECORD_AUDIO] == true ||
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                if (micOk) allowedResources.add(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
            }
            if (req.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) {
                val camOk = grants[Manifest.permission.CAMERA] == true ||
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.CAMERA
                    ) == PackageManager.PERMISSION_GRANTED
                if (camOk) allowedResources.add(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
            }
            if (allowedResources.isNotEmpty()) {
                req.grant(allowedResources.toTypedArray())
            } else {
                req.deny()
                currentOnUserNotice(R.string.mic_permission_denied)
            }
        }

        if (pendingCameraActionAfterPermission) {
            pendingCameraActionAfterPermission = false
            val camOk = grants[Manifest.permission.CAMERA] == true ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
            if (camOk) {
                val uri = createTempCaptureUri()
                if (uri != null) {
                    pendingCaptureUri = uri
                    takePictureLauncher.launch(uri)
                } else {
                    deliverFileUris(null)
                }
            } else {
                deliverFileUris(null)
                currentOnUserNotice(R.string.camera_permission_denied)
            }
        }
    }

    val singleVisualMediaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        deliverFileUris(uri?.let { arrayOf(it) })
    }

    val multipleVisualMediaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        deliverFileUris(if (uris.isNotEmpty()) uris.toTypedArray() else null)
    }

    val singleDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        deliverFileUris(uri?.let { arrayOf(it) })
    }

    val multipleDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        deliverFileUris(if (uris.isNotEmpty()) uris.toTypedArray() else null)
    }

    val mobileUserAgent = remember {
        buildMobileChromeUserAgent(WebSettings.getDefaultUserAgent(context))
    }
    val videoThumbHelper = remember {
        KothaHubVideoThumbHelper(context, mobileUserAgent)
    }

    var activeWebActionMode by remember { mutableStateOf<ActionMode?>(null) }

    fun finishActiveWebActionMode() {
        val mode = activeWebActionMode
        activeWebActionMode = null
        runCatching { mode?.finish() }
    }

    val webView = remember(webViewGeneration) {
        object : WebView(context) {
            override fun startActionMode(
                callback: ActionMode.Callback?,
                type: Int
            ): ActionMode? {
                if (callback == null) return null
                val wrapped = wrapActionModeCallback(
                    delegate = callback,
                    onModeStarted = { mode -> activeWebActionMode = mode },
                    onModeDestroyed = { mode ->
                        if (activeWebActionMode === mode) {
                            activeWebActionMode = null
                        }
                    }
                )
                return super.startActionMode(wrapped, type)?.also { started ->
                    activeWebActionMode = started
                }
            }

            @Suppress("DEPRECATION")
            override fun startActionMode(callback: ActionMode.Callback?): ActionMode? {
                return startActionMode(callback, ActionMode.TYPE_PRIMARY)
            }
        }.apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = true
            isHorizontalScrollBarEnabled = false
            isFocusable = true
            isFocusableInTouchMode = true
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
            }

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                loadsImagesAutomatically = true
                mediaPlaybackRequiresUserGesture = false
                useWideViewPort = true
                loadWithOverviewMode = true
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(true)
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
                allowFileAccess = false
                allowContentAccess = true
                @Suppress("DEPRECATION")
                saveFormData = false
                userAgentString = mobileUserAgent
                cacheMode = WebSettings.LOAD_DEFAULT
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            }

            val targetWebView = this
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(targetWebView, true)
            }
            KothaHubTimeZoneHelper.syncTimeZoneCookies(activeTimeZoneInfo)

            val notificationBridge = KothaHubNotificationBridge(
                context = context,
                notificationManager = KothaHubNotificationManager(context),
                contactsHelper = ContactsHelper(context),
                stateStore = KothaHubNotificationStateStore(context)
            )
            addJavascriptInterface(notificationBridge, "KothaHubAndroid")

            var hasInjectedEarlyScripts = false

            webViewClient = object : WebViewClient() {
                private var lastCacheMissRecoveryUrl: String? = null
                private var lastCacheMissRecoveryAtMs: Long = 0L

                private fun isChromiumErrorUrl(url: String?): Boolean {
                    return url?.startsWith("chrome-error", ignoreCase = true) == true
                }

                private fun fallbackConnectionErrorType(): ConnectionErrorType {
                    return if (currentIsOnline()) {
                        ConnectionErrorType.SERVER_BUSY
                    } else {
                        ConnectionErrorType.NO_INTERNET
                    }
                }

                private fun forceHideAndMaskWebView(view: WebView?, reason: ConnectionErrorType) {
                    hideWebViewUntilHealthyPaint = true
                    hasRenderedContent = false
                    view?.stopLoading()
                    view?.visibility = View.INVISIBLE
                    view?.loadUrl(KothaHubWebConfig.BLANK_PAGE)
                    currentOnConnectionError(reason)
                }

                private fun maskAndHideError(view: WebView?, reason: ConnectionErrorType) {
                    forceHideAndMaskWebView(view, reason)
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val uri = request?.url ?: return null
                    val method = request.method?.uppercase()
                    if (method != null && method != "GET") return null
                    if (KothaHubWebConfig.isInternalUrl(uri.toString()) &&
                        uri.path == KothaHubVideoThumbHelper.VIRTUAL_THUMB_PATH
                    ) {
                        return videoThumbHelper.interceptThumbnailRequest(
                            uri.getQueryParameter("src")
                        )
                    }
                    return null
                }

                override fun onFormResubmission(
                    view: WebView?,
                    dontResend: Message?,
                    resend: Message?
                ) {
                    if (currentIsOnline()) {
                        view?.settings?.cacheMode = WebSettings.LOAD_DEFAULT
                        resend?.sendToTarget()
                    } else {
                        dontResend?.sendToTarget()
                        maskAndHideError(view, ConnectionErrorType.NO_INTERNET)
                    }
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val targetUrl = request?.url?.toString() ?: return false
                    if (targetUrl == KothaHubWebConfig.BLANK_PAGE) return false

                    if (KothaHubWebConfig.isInternalUrl(targetUrl)) {
                        if (!currentIsOnline()) {
                            if (hasRenderedContent) {
                                currentOnOfflineWhileBrowsing()
                                return true
                            }
                            view?.settings?.cacheMode = resolveWebCacheMode(targetUrl, isOnline = false)
                            return false
                        }
                        view?.settings?.cacheMode = WebSettings.LOAD_DEFAULT
                        return false
                    }

                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    }
                    return true
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    if (url == KothaHubWebConfig.BLANK_PAGE) return
                    if (isChromiumErrorUrl(url)) {
                        forceHideAndMaskWebView(view, fallbackConnectionErrorType())
                        return
                    }
                    hasInjectedEarlyScripts = false
                    val freshTz = KothaHubTimeZoneHelper.resolveDeviceTimeZone(context)
                    if (freshTz != activeTimeZoneInfo) {
                        activeTimeZoneInfo = freshTz
                    }
                    KothaHubTimeZoneHelper.syncTimeZoneCookies(freshTz)
                    view?.settings?.cacheMode = resolveWebCacheMode(url, currentIsOnline())
                    currentOnPageStarted(url)
                }

                override fun onPageCommitVisible(view: WebView?, url: String?) {
                    if (url == KothaHubWebConfig.BLANK_PAGE) return
                    if (isChromiumErrorUrl(url)) {
                        forceHideAndMaskWebView(view, fallbackConnectionErrorType())
                        return
                    }
                    CookieManager.getInstance().flush()
                    view?.evaluateJavascript(
                        DOM_HEALTH_AND_IFRAME_GUARD_SCRIPT
                    ) { status ->
                        when (status) {
                            "\"ERROR\"" -> {
                                forceHideAndMaskWebView(view, fallbackConnectionErrorType())
                                return@evaluateJavascript
                            }
                            "\"OK\"" -> {
                                hideWebViewUntilHealthyPaint = false
                                view.visibility = if (isDisconnected) View.INVISIBLE else View.VISIBLE
                                hasRenderedContent = true
                                currentOnFirstMeaningfulPaint()
                            }
                        }
                    }
                    view?.evaluateJavascript(
                        KothaHubTimeZoneHelper.buildTimeZoneSyncScript(activeTimeZoneInfo),
                        null
                    )
                    view?.evaluateJavascript(VIDEO_POSTER_POLISH_SCRIPT, null)
                    view?.evaluateJavascript(AUTH_OTP_POLISH_SCRIPT, null)
                    view?.evaluateJavascript(KothaHubNotificationBridge.NOTIFICATION_HOOK_SCRIPT, null)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url == KothaHubWebConfig.BLANK_PAGE) return
                    if (isChromiumErrorUrl(url)) {
                        forceHideAndMaskWebView(view, fallbackConnectionErrorType())
                        return
                    }
                    CookieManager.getInstance().flush()
                    view?.evaluateJavascript(
                        KothaHubTimeZoneHelper.buildTimeZoneSyncScript(activeTimeZoneInfo),
                        null
                    )
                    view?.evaluateJavascript(VIDEO_POSTER_POLISH_SCRIPT, null)
                    view?.evaluateJavascript(AUTH_OTP_POLISH_SCRIPT, null)
                    view?.evaluateJavascript(KothaHubNotificationBridge.NOTIFICATION_HOOK_SCRIPT, null)
                    view?.evaluateJavascript(
                        DOM_HEALTH_AND_IFRAME_GUARD_SCRIPT
                    ) { status ->
                        when (status) {
                            "\"ERROR\"" -> {
                                forceHideAndMaskWebView(view, fallbackConnectionErrorType())
                                return@evaluateJavascript
                            }
                            "\"OK\"" -> {
                                hideWebViewUntilHealthyPaint = false
                                view.visibility = if (isDisconnected) View.INVISIBLE else View.VISIBLE
                                hasRenderedContent = true
                                currentOnPageFinished(
                                    url,
                                    view.canGoBack(),
                                    view.canGoForward()
                                )
                            }
                            else -> {
                                if (!currentIsOnline() || hideWebViewUntilHealthyPaint) {
                                    forceHideAndMaskWebView(view, fallbackConnectionErrorType())
                                } else {
                                    currentOnPageFinished(
                                        url,
                                        view.canGoBack(),
                                        view.canGoForward()
                                    )
                                }
                            }
                        }
                    }
                }

                override fun doUpdateVisitedHistory(
                    view: WebView?,
                    url: String?,
                    isReload: Boolean
                ) {
                    if (url == KothaHubWebConfig.BLANK_PAGE) return
                    currentOnNavChanged(
                        view?.canGoBack() == true,
                        view?.canGoForward() == true
                    )
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request == null) return
                    if (!request.isForMainFrame) {
                        val accept = request.requestHeaders?.get("Accept").orEmpty()
                        val failedSubUrl = request.url?.toString()
                        if (accept.contains("text/html", ignoreCase = true) && !failedSubUrl.isNullOrBlank()) {
                            val escaped = failedSubUrl
                                .replace("\\", "\\\\")
                                .replace("'", "\\'")
                            view?.evaluateJavascript(
                                "(function(){try{document.querySelectorAll('iframe').forEach(function(f){var s=f.getAttribute('src')||'';if(s && '$escaped'.indexOf(s)>=0){f.style.display='none';}});}catch(e){}})();",
                                null
                            )
                        }
                        return
                    }

                    val desc = error?.description
                    val code = error?.errorCode ?: ERROR_UNKNOWN
                    val online = currentIsOnline()

                    if (KothaHubWebConfig.isCacheMissError(desc)) {
                        val failingUrl = KothaHubWebConfig.sanitizeToSafeLoadUrl(
                            request.url?.toString() ?: view?.url
                        )
                        val now = System.currentTimeMillis()
                        val canRecover = online && (
                            failingUrl != lastCacheMissRecoveryUrl ||
                                now - lastCacheMissRecoveryAtMs > 2500L
                            )
                        view?.stopLoading()
                        view?.settings?.cacheMode = WebSettings.LOAD_DEFAULT
                        if (canRecover) {
                            hideWebViewUntilHealthyPaint = true
                            view?.visibility = View.INVISIBLE
                            lastCacheMissRecoveryUrl = failingUrl
                            lastCacheMissRecoveryAtMs = now
                            view?.post { view.loadUrl(failingUrl) }
                        } else {
                            maskAndHideError(
                                view,
                                if (online) {
                                    ConnectionErrorType.SERVER_BUSY
                                } else {
                                    ConnectionErrorType.NO_INTERNET
                                }
                            )
                        }
                        return
                    }

                    if (KothaHubWebConfig.shouldTreatAsConnectionFailure(
                            errorCode = code,
                            description = desc,
                            isDeviceOnline = online
                        )
                    ) {
                        val reason = KothaHubWebConfig.mapErrorCode(
                            errorCode = code,
                            isDeviceOnline = online,
                            description = desc
                        )
                        maskAndHideError(view, reason)
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?
                ) {
                    if (request?.isForMainFrame == true &&
                        errorResponse != null &&
                        errorResponse.statusCode >= 500
                    ) {
                        maskAndHideError(view, ConnectionErrorType.SERVER_BUSY)
                    }
                }

                override fun onReceivedSslError(
                    view: WebView?,
                    handler: SslErrorHandler?,
                    error: SslError?
                ) {
                    handler?.cancel()
                    maskAndHideError(view, ConnectionErrorType.SECURITY_ERROR)
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?
                ): Boolean {
                    forceHideAndMaskWebView(
                        view = view,
                        reason = if (currentIsOnline()) {
                            ConnectionErrorType.SERVER_BUSY
                        } else {
                            ConnectionErrorType.NO_INTERNET
                        }
                    )
                    webViewGeneration++
                    return true
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun getDefaultVideoPoster(): Bitmap {
                    return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).also { bmp ->
                        Canvas(bmp).drawColor(android.graphics.Color.TRANSPARENT)
                    }
                }

                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    val activeUrl = view?.url
                    if (activeUrl == KothaHubWebConfig.BLANK_PAGE) return
                    if (activeUrl?.startsWith("chrome-error", ignoreCase = true) == true) {
                        view.stopLoading()
                        view.visibility = View.INVISIBLE
                        return
                    }
                    if (!hasInjectedEarlyScripts && newProgress >= 25) {
                        hasInjectedEarlyScripts = true
                        view?.evaluateJavascript(
                            KothaHubTimeZoneHelper.buildTimeZoneSyncScript(activeTimeZoneInfo),
                            null
                        )
                        view?.evaluateJavascript(VIDEO_POSTER_POLISH_SCRIPT, null)
                        view?.evaluateJavascript(AUTH_OTP_POLISH_SCRIPT, null)
                    }
                    currentOnProgressChanged(
                        newProgress,
                        view?.canGoBack() == true,
                        view?.canGoForward() == true
                    )
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    if (request == null) return
                    val originUrl = request.origin?.toString()
                    if (!KothaHubWebConfig.isInternalUrl(originUrl)) {
                        request.deny()
                        return
                    }

                    val neededAndroidPermissions = mutableListOf<String>()
                    val immediatelyGranted = mutableListOf<String>()

                    if (request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) {
                        val micGranted = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        if (micGranted) {
                            immediatelyGranted.add(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                        } else {
                            neededAndroidPermissions.add(Manifest.permission.RECORD_AUDIO)
                        }
                    }

                    if (request.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) {
                        val camGranted = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.CAMERA
                        ) == PackageManager.PERMISSION_GRANTED
                        if (camGranted) {
                            immediatelyGranted.add(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
                        } else {
                            neededAndroidPermissions.add(Manifest.permission.CAMERA)
                        }
                    }

                    if (neededAndroidPermissions.isEmpty()) {
                        if (immediatelyGranted.isNotEmpty()) {
                            request.grant(immediatelyGranted.toTypedArray())
                        } else {
                            request.deny()
                        }
                    } else {
                        pendingMediaPermissionRequest?.deny()
                        pendingMediaPermissionRequest = request
                        webPermissionLauncher.launch(neededAndroidPermissions.toTypedArray())
                    }
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    pendingFileCallback?.onReceiveValue(null)
                    pendingFileCallback = filePathCallback

                    val acceptTypes = fileChooserParams?.acceptTypes
                        ?.map { it.trim().lowercase() }
                        ?.filter { it.isNotEmpty() }
                        .orEmpty()

                    val wantsImages = acceptTypes.any { it.startsWith("image/") }
                    val wantsVideos = acceptTypes.any { it.startsWith("video/") }
                    val captureEnabled = fileChooserParams?.isCaptureEnabled == true

                    if (captureEnabled && (wantsImages || acceptTypes.isEmpty()) && !wantsVideos) {
                        val camGranted = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.CAMERA
                        ) == PackageManager.PERMISSION_GRANTED
                        if (camGranted) {
                            val uri = createTempCaptureUri()
                            if (uri != null) {
                                pendingCaptureUri = uri
                                takePictureLauncher.launch(uri)
                                return true
                            }
                        } else {
                            pendingCameraActionAfterPermission = true
                            webPermissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
                            return true
                        }
                    }

                    val allowMultiple =
                        fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                    val onlyMedia = acceptTypes.isEmpty() ||
                        acceptTypes.all { it.startsWith("image/") || it.startsWith("video/") }

                    return try {
                        if (onlyMedia) {
                            val visualType = when {
                                wantsImages && !wantsVideos ->
                                    ActivityResultContracts.PickVisualMedia.ImageOnly
                                wantsVideos && !wantsImages ->
                                    ActivityResultContracts.PickVisualMedia.VideoOnly
                                else ->
                                    ActivityResultContracts.PickVisualMedia.ImageAndVideo
                            }
                            val request = PickVisualMediaRequest(visualType)
                            if (allowMultiple) {
                                multipleVisualMediaLauncher.launch(request)
                            } else {
                                singleVisualMediaLauncher.launch(request)
                            }
                        } else {
                            val mimeArray = acceptTypes.toTypedArray()
                            if (allowMultiple) {
                                multipleDocLauncher.launch(mimeArray)
                            } else {
                                singleDocLauncher.launch(mimeArray)
                            }
                        }
                        true
                    } catch (_: Exception) {
                        deliverFileUris(null)
                        false
                    }
                }

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?
                ): Boolean {
                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                    val popupWebView = WebView(context).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.userAgentString = mobileUserAgent
                    }
                    popupWebView.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            popup: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val targetUrl = request?.url?.toString() ?: return true
                            if (KothaHubWebConfig.isInternalUrl(targetUrl)) {
                                if (currentIsOnline()) {
                                    view?.loadUrl(targetUrl)
                                } else if (hasRenderedContent) {
                                    currentOnOfflineWhileBrowsing()
                                } else {
                                    currentOnConnectionError(ConnectionErrorType.NO_INTERNET)
                                }
                            } else {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                    )
                                }
                            }
                            popup?.destroy()
                            return true
                        }
                    }
                    transport.webView = popupWebView
                    resultMsg.sendToTarget()
                    return true
                }

                override fun onJsAlert(
                    view: WebView?,
                    url: String?,
                    message: String?,
                    result: JsResult?
                ): Boolean {
                    val safeMessage = KothaHubNotificationManager.sanitizeText(message)
                        .ifBlank { context.getString(R.string.app_name) }
                    val shown = runCatching {
                        AlertDialog.Builder(context)
                            .setTitle(R.string.app_name)
                            .setMessage(safeMessage)
                            .setPositiveButton(android.R.string.ok) { _, _ -> result?.confirm() }
                            .setOnCancelListener { result?.cancel() }
                            .show()
                    }.isSuccess
                    if (!shown) result?.cancel()
                    return true
                }

                override fun onJsConfirm(
                    view: WebView?,
                    url: String?,
                    message: String?,
                    result: JsResult?
                ): Boolean {
                    val safeMessage = KothaHubNotificationManager.sanitizeText(message)
                        .ifBlank { context.getString(R.string.app_name) }
                    val shown = runCatching {
                        AlertDialog.Builder(context)
                            .setTitle(R.string.app_name)
                            .setMessage(safeMessage)
                            .setPositiveButton(android.R.string.ok) { _, _ -> result?.confirm() }
                            .setNegativeButton(android.R.string.cancel) { _, _ -> result?.cancel() }
                            .setOnCancelListener { result?.cancel() }
                            .show()
                    }.isSuccess
                    if (!shown) result?.cancel()
                    return true
                }

                override fun onJsBeforeUnload(
                    view: WebView?,
                    url: String?,
                    message: String?,
                    result: JsResult?
                ): Boolean {
                    val safeMessage = KothaHubNotificationManager.sanitizeText(message)
                        .ifBlank { context.getString(R.string.app_name) }
                    val shown = runCatching {
                        AlertDialog.Builder(context)
                            .setTitle(R.string.app_name)
                            .setMessage(safeMessage)
                            .setPositiveButton(android.R.string.ok) { _, _ -> result?.confirm() }
                            .setNegativeButton(android.R.string.cancel) { _, _ -> result?.cancel() }
                            .setOnCancelListener { result?.cancel() }
                            .show()
                    }.isSuccess
                    if (!shown) result?.cancel()
                    return true
                }

                override fun onJsPrompt(
                    view: WebView?,
                    url: String?,
                    message: String?,
                    defaultValue: String?,
                    result: JsPromptResult?
                ): Boolean {
                    val safeMessage = KothaHubNotificationManager.sanitizeText(message)
                        .ifBlank { context.getString(R.string.app_name) }
                    val input = EditText(context).apply {
                        setText(KothaHubNotificationManager.sanitizeText(defaultValue))
                    }
                    val shown = runCatching {
                        AlertDialog.Builder(context)
                            .setTitle(R.string.app_name)
                            .setMessage(safeMessage)
                            .setView(input)
                            .setPositiveButton(android.R.string.ok) { _, _ ->
                                result?.confirm(input.text?.toString().orEmpty())
                            }
                            .setNegativeButton(android.R.string.cancel) { _, _ -> result?.cancel() }
                            .setOnCancelListener { result?.cancel() }
                            .show()
                    }.isSuccess
                    if (!shown) result?.cancel()
                    return true
                }

                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?,
                    callback: GeolocationPermissions.Callback?
                ) {
                    if (origin == null || !KothaHubWebConfig.isInternalUrl(origin)) {
                        callback?.invoke(origin, false, false)
                        return
                    }
                    val hasCoarse = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED
                    val hasFine = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.ACCESS_FINE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED
                    if (hasCoarse || hasFine) {
                        callback?.invoke(origin, true, true)
                    } else {
                        pendingGeolocationCallback?.invoke(pendingGeolocationOrigin, false, false)
                        pendingGeolocationOrigin = origin
                        pendingGeolocationCallback = callback
                        geolocationPermissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                    }
                }

                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    if (view != null && callback != null) {
                        currentOnShowFullscreen(view, callback)
                    }
                }

                override fun onHideCustomView() {
                    currentOnHideFullscreen()
                }
            }
        }
    }

    LaunchedEffect(webView) {
        val freshTz = KothaHubTimeZoneHelper.resolveDeviceTimeZone(context)
        activeTimeZoneInfo = freshTz
        KothaHubTimeZoneHelper.syncTimeZoneCookies(freshTz)
        val url = initialUrl()
        webView.settings.cacheMode = resolveWebCacheMode(url, currentIsOnline())
        webView.loadUrl(url)
    }

    LaunchedEffect(webView, commands) {
        commands.collect { command ->
            when (command) {
                is WebViewCommand.LoadUrl -> {
                    val online = currentIsOnline()
                    val safeUrl = KothaHubWebConfig.sanitizeToSafeLoadUrl(command.url)
                    webView.settings.cacheMode = resolveWebCacheMode(safeUrl, online)
                    if (online || !hasRenderedContent) {
                        webView.visibility = View.VISIBLE
                        webView.loadUrl(safeUrl)
                    } else {
                        currentOnOfflineWhileBrowsing()
                    }
                }
                WebViewCommand.Reload -> {
                    val online = currentIsOnline()
                    val currentUrl = webView.url
                    webView.settings.cacheMode = resolveWebCacheMode(currentUrl, online)
                    if (online || !hasRenderedContent) {
                        webView.visibility = View.VISIBLE
                        if (currentUrl.isNullOrBlank() || currentUrl == KothaHubWebConfig.BLANK_PAGE) {
                            webView.loadUrl(KothaHubWebConfig.ENTRY_ENDPOINT)
                        } else {
                            webView.reload()
                        }
                    } else {
                        currentOnOfflineWhileBrowsing()
                    }
                }
                WebViewCommand.GoBack -> {
                    if (webView.canGoBack()) {
                        webView.settings.cacheMode = resolveWebCacheMode(webView.url, currentIsOnline())
                        webView.goBack()
                    }
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner, webView) {
        fun refreshTimezoneIfNeeded(reloadIfChanged: Boolean) {
            val latest = KothaHubTimeZoneHelper.resolveDeviceTimeZone(context)
            val changed = latest != activeTimeZoneInfo
            activeTimeZoneInfo = latest
            KothaHubTimeZoneHelper.syncTimeZoneCookies(latest)
            webView.evaluateJavascript(
                KothaHubTimeZoneHelper.buildTimeZoneSyncScript(latest),
                null
            )
            if (changed && reloadIfChanged && currentIsOnline() &&
                !webView.url.isNullOrBlank() && webView.url != KothaHubWebConfig.BLANK_PAGE
            ) {
                webView.reload()
            }
        }

        val tzReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                refreshTimezoneIfNeeded(reloadIfChanged = true)
            }
        }
        val tzFilter = IntentFilter().apply {
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
        }
        ContextCompat.registerReceiver(
            context,
            tzReceiver,
            tzFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    webView.onResume()
                    refreshTimezoneIfNeeded(reloadIfChanged = false)
                }
                Lifecycle.Event.ON_PAUSE -> {
                    finishActiveWebActionMode()
                    webView.onPause()
                    CookieManager.getInstance().flush()
                    KothaHubNotificationSyncJobService.registerNetworkReconnectTrigger(context)
                    KothaHubNotificationSyncJobService.scheduleImmediateCheck(
                        context = context,
                        minimumLatencyMs = 5_000L
                    )
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            runCatching { context.unregisterReceiver(tzReceiver) }
            lifecycleOwner.lifecycle.removeObserver(observer)
            finishActiveWebActionMode()
            pendingFileCallback?.onReceiveValue(null)
            pendingFileCallback = null
            pendingMediaPermissionRequest?.deny()
            pendingMediaPermissionRequest = null
            pendingGeolocationCallback?.invoke(pendingGeolocationOrigin, false, false)
            pendingGeolocationOrigin = null
            pendingGeolocationCallback = null
            webView.stopLoading()
            webView.destroy()
        }
    }

    key(webViewGeneration) {
        AndroidView(
            factory = { webView },
            update = { view ->
                if (view.settings.textZoom != textZoomPercent) {
                    view.settings.textZoom = textZoomPercent
                }
                val nextVisibility = if (isDisconnected || hideWebViewUntilHealthyPaint) {
                    View.INVISIBLE
                } else {
                    View.VISIBLE
                }
                if (nextVisibility == View.INVISIBLE && view.visibility != View.INVISIBLE) {
                    finishActiveWebActionMode()
                }
                view.visibility = nextVisibility
            },
            modifier = modifier.testTag("kothahub_webview")
        )
    }
}

private fun wrapActionModeCallback(
    delegate: ActionMode.Callback,
    onModeStarted: (ActionMode) -> Unit,
    onModeDestroyed: (ActionMode) -> Unit
): ActionMode.Callback {
    return object : ActionMode.Callback2() {
        private var destroyed = false

        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            val created = delegate.onCreateActionMode(mode, menu)
            if (created) {
                onModeStarted(mode)
            }
            return created
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            return delegate.onPrepareActionMode(mode, menu)
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            return delegate.onActionItemClicked(mode, item)
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            if (destroyed) return
            destroyed = true
            onModeDestroyed(mode)
            delegate.onDestroyActionMode(mode)
        }

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
            if (delegate is ActionMode.Callback2) {
                delegate.onGetContentRect(mode, view, outRect)
            } else {
                super.onGetContentRect(mode, view, outRect)
            }
        }
    }
}

internal fun buildMobileChromeUserAgent(defaultUa: String): String {
    return defaultUa
        .replace(Regex(";\\s*wv\\b", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\bVersion/\\S+\\s*", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\(\\s*;"), "(")
        .replace(Regex("\\s{2,}"), " ")
        .trim()
}

private val DOM_HEALTH_AND_IFRAME_GUARD_SCRIPT = """
    (function(){
        try {
            var h = (location && location.href) || '';
            var t = (document.body && document.body.innerText) || '';
            if (h.indexOf('chrome-error') === 0 ||
                document.getElementById('main-frame-error') ||
                document.querySelector('.neterror, .error-code, #error-information-popup-container, #diagnose-button, #reload-button') ||
                /net::err_|err_cache_miss|err_internet_disconnected|err_name_not_resolved|err_connection_|err_timed_out|err_network_changed|err_failed|webpage not available|ওয়েবপৃষ্ঠাটি/i.test(t)) {
                return 'ERROR';
            }
            var iframes = document.querySelectorAll('iframe');
            for (var i = 0; i < iframes.length; i++) {
                try {
                    var isrc = iframes[i].getAttribute('src') || '';
                    if (isrc.indexOf('chrome-error') === 0) {
                        iframes[i].style.display = 'none';
                        continue;
                    }
                    var idoc = iframes[i].contentDocument;
                    if (idoc && idoc.body) {
                        var itxt = idoc.body.innerText || '';
                        if (idoc.getElementById('main-frame-error') || /net::err_|err_|webpage not available|ওয়েবপৃষ্ঠাটি/i.test(itxt)) {
                            iframes[i].style.display = 'none';
                        }
                    }
                } catch (ie) {}
            }
            var hasUi = !!(document.body && (t.trim().length > 0 || document.body.querySelector('img,video,canvas,svg,input,form,iframe') !== null));
            return hasUi ? 'OK' : 'EMPTY';
        } catch (e) {
            return 'EMPTY';
        }
    })();
""".trimIndent()

private val VIDEO_POSTER_POLISH_SCRIPT = """
    (function() {
        try {
            if (typeof window.__khPrimeAllMedia === 'function') {
                window.__khPrimeAllMedia();
                return;
            }

            if (!document.getElementById('__kh_video_style')) {
                var style = document.createElement('style');
                style.id = '__kh_video_style';
                style.textContent =
                    'a, button, [role="button"], input, select, textarea, [onclick] { touch-action: manipulation; -webkit-tap-highlight-color: transparent; }' +
                    'html { overscroll-behavior-y: contain; }' +
                    'video.kh-frame-ready, video[poster] { background-color: transparent !important; }' +
                    'video.kh-frame-ready { opacity: 1 !important; visibility: visible !important; }';
                (document.head || document.documentElement).appendChild(style);
            }

            var THUMB_PREFIX = '__kh_thumb_';
            var MAX_CACHED_THUMBS = 24;

            function resolveAbsUrl(raw) {
                if (!raw) return '';
                try {
                    return new URL(raw, window.location.href).toString();
                } catch (e) {
                    return '';
                }
            }

            function getVideoSrc(v) {
                if (!v) return '';
                var raw = v.currentSrc || v.getAttribute('src') ||
                    (v.dataset && (v.dataset.src || v.dataset.videoSrc || v.dataset.url)) || '';
                if (!raw && v.querySelector) {
                    var s = v.querySelector('source[src], source[data-src]');
                    if (s) {
                        raw = s.getAttribute('src') || (s.dataset && s.dataset.src) || '';
                    }
                }
                return resolveAbsUrl(raw);
            }

            function getVideoKey(v) {
                var src = getVideoSrc(v);
                return src ? (THUMB_PREFIX + src) : '';
            }

            function readCachedThumb(key) {
                if (!key) return '';
                try {
                    return window.sessionStorage ? (window.sessionStorage.getItem(key) || '') : '';
                } catch (e) {
                    return '';
                }
            }

            function writeCachedThumb(key, dataUrl) {
                if (!key || !dataUrl || !window.sessionStorage) return;
                try {
                    var thumbKeys = [];
                    for (var i = 0; i < window.sessionStorage.length; i++) {
                        var k = window.sessionStorage.key(i);
                        if (k && k.indexOf(THUMB_PREFIX) === 0) thumbKeys.push(k);
                    }
                    if (thumbKeys.length >= MAX_CACHED_THUMBS && thumbKeys.indexOf(key) === -1) {
                        window.sessionStorage.removeItem(thumbKeys[0]);
                    }
                    window.sessionStorage.setItem(key, dataUrl);
                } catch (e) {}
            }

            function captureVideoPoster(v) {
                try {
                    if (!v || v.dataset.__khUserInteracted || !v.videoWidth || !v.videoHeight) return false;
                    var w = Math.min(280, v.videoWidth);
                    var h = Math.max(1, Math.round(v.videoHeight * (w / v.videoWidth)));
                    var canvas = document.createElement('canvas');
                    canvas.width = w;
                    canvas.height = h;
                    var ctx = canvas.getContext('2d');
                    if (!ctx) return false;
                    ctx.drawImage(v, 0, 0, w, h);
                    var dataUrl = canvas.toDataURL('image/jpeg', 0.78);
                    if (dataUrl && dataUrl.indexOf('data:image/') === 0) {
                        if (!v.getAttribute('poster') && v.paused && !v.dataset.__khUserInteracted) {
                            v.setAttribute('poster', dataUrl);
                        }
                        writeCachedThumb(getVideoKey(v), dataUrl);
                        return true;
                    }
                } catch (e) {}
                return false;
            }

            function attachVirtualPoster(v) {
                if (!v || v.dataset.__khUserInteracted) return;
                var currentPoster = v.getAttribute('poster');
                if (currentPoster) return;

                var cached = readCachedThumb(getVideoKey(v));
                if (cached) {
                    v.setAttribute('poster', cached);
                    v.classList.add('kh-frame-ready');
                    return;
                }

                var absSrc = getVideoSrc(v);
                if (!absSrc || (absSrc.indexOf('https://') !== 0 && absSrc.indexOf('http://') !== 0)) {
                    return;
                }
                if (v.dataset.__khVirtualFailed === absSrc) return;

                var thumbUrl = window.location.origin + '/__kh_vthumb?src=' + encodeURIComponent(absSrc);
                v.setAttribute('poster', thumbUrl);
                v.dataset.__khVirtualPosterSrc = absSrc;

                if (v.dataset.__khPosterProbed !== thumbUrl) {
                    v.dataset.__khPosterProbed = thumbUrl;
                    var probe = new Image();
                    probe.onload = function() {
                        v.classList.add('kh-frame-ready');
                    };
                    probe.onerror = function() {
                        v.dataset.__khVirtualFailed = absSrc;
                        try {
                            if (v.getAttribute('poster') === thumbUrl) {
                                v.removeAttribute('poster');
                            }
                        } catch (e) {}
                        enqueueFrameDecode(v);
                    };
                    probe.src = thumbUrl;
                }
            }

            function promoteLazySources(v) {
                try {
                    if (v.hasAttribute('poster') && !v.getAttribute('poster')) {
                        v.removeAttribute('poster');
                    }
                    if (!v.getAttribute('poster') && v.dataset) {
                        var dsPoster = v.dataset.poster || v.dataset.thumb || v.dataset.thumbnail;
                        if (dsPoster) v.setAttribute('poster', dsPoster);
                    }
                    if (!v.getAttribute('src') && v.dataset) {
                        var dsSrc = v.dataset.src || v.dataset.videoSrc || v.dataset.url;
                        if (dsSrc) v.setAttribute('src', dsSrc);
                    }
                    var sources = v.querySelectorAll ? v.querySelectorAll('source') : [];
                    for (var s = 0; s < sources.length; s++) {
                        if (!sources[s].getAttribute('src') && sources[s].dataset && sources[s].dataset.src) {
                            sources[s].setAttribute('src', sources[s].dataset.src);
                        }
                    }
                    attachVirtualPoster(v);
                } catch (e) {}
            }

            function promoteLazyThumbImages() {
                try {
                    var imgs = document.querySelectorAll(
                        'img[loading="lazy"], img[data-src], img[data-original], img[data-lazy], [class*="reel" i] img, [class*="video" i] img, [class*="watch" i] img, [class*="story" i] img'
                    );
                    for (var i = 0; i < imgs.length; i++) {
                        var img = imgs[i];
                        if (img.loading === 'lazy') img.loading = 'eager';
                        try { img.decoding = 'async'; } catch (e) {}
                        if (i < 24) {
                            try {
                                img.fetchPriority = 'high';
                                img.setAttribute('fetchpriority', 'high');
                            } catch (e) {}
                        }
                        var lazySrc = img.dataset && (img.dataset.src || img.dataset.original || img.dataset.lazy || img.dataset.thumb || img.dataset.url);
                        if (lazySrc && !img.getAttribute('src')) {
                            img.setAttribute('src', lazySrc);
                        }
                    }
                } catch (e) {}
            }

            var activePrimes = 0;
            var MAX_CONCURRENT_PRIMES = 3;
            var primeQueue = [];

            function pumpPrimeQueue() {
                while (activePrimes < MAX_CONCURRENT_PRIMES && primeQueue.length > 0) {
                    var vid = primeQueue.shift();
                    if (!vid || !document.contains(vid)) continue;
                    decodeFirstFrame(vid);
                }
            }

            function enqueueFrameDecode(v) {
                if (!v || v.dataset.__khFrameQueued || v.dataset.__khUserInteracted) return;
                if (v.getAttribute('poster') || v.autoplay || v.hasAttribute('autoplay') || !v.paused) return;
                v.dataset.__khFrameQueued = '1';
                primeQueue.push(v);
                pumpPrimeQueue();
            }

            function decodeFirstFrame(v) {
                if (!v || !v.paused || v.dataset.__khUserInteracted || v.getAttribute('poster')) {
                    pumpPrimeQueue();
                    return;
                }
                activePrimes++;
                var prevMuted = v.muted;
                var prevDefaultMuted = v.defaultMuted;
                var settled = false;
                var frameScheduled = false;

                function finish() {
                    if (settled) return;
                    settled = true;
                    v.removeEventListener('playing', onPlaying);
                    v.removeEventListener('timeupdate', onPlaying);
                    v.removeEventListener('loadeddata', onPlaying);
                    if (!v.dataset.__khUserInteracted) {
                        captureVideoPoster(v);
                        try { v.pause(); } catch (e) {}
                        try {
                            if (v.currentTime > 0.25) v.currentTime = 0.001;
                        } catch (e) {}
                    }
                    v.muted = prevMuted;
                    v.defaultMuted = prevDefaultMuted;
                    v.classList.add('kh-frame-ready');
                    activePrimes = Math.max(0, activePrimes - 1);
                    pumpPrimeQueue();
                }

                function onPlaying() {
                    if (frameScheduled || settled) return;
                    frameScheduled = true;
                    if (typeof v.requestVideoFrameCallback === 'function') {
                        v.requestVideoFrameCallback(function() { finish(); });
                    } else {
                        setTimeout(finish, 40);
                    }
                }

                try {
                    v.muted = true;
                    v.defaultMuted = true;
                    v.playsInline = true;
                    v.preload = 'auto';
                    v.addEventListener('playing', onPlaying);
                    v.addEventListener('timeupdate', onPlaying);
                    v.addEventListener('loadeddata', onPlaying);
                    setTimeout(finish, 3500);
                    var playPromise = v.play();
                    if (playPromise && typeof playPromise.then === 'function') {
                        playPromise.then(function() {
                            try {
                                if (v.duration && isFinite(v.duration) && v.duration > 0.5 && v.currentTime < 0.05) {
                                    v.currentTime = 0.15;
                                }
                            } catch (e) {}
                        }).catch(function() {
                            finish();
                        });
                    }
                } catch (e) {
                    finish();
                }
            }

            var videoIntersectionObserver = typeof IntersectionObserver === 'function'
                ? new IntersectionObserver(function(entries) {
                    for (var i = 0; i < entries.length; i++) {
                        if (entries[i].isIntersecting) {
                            var vid = entries[i].target;
                            promoteLazySources(vid);
                            if (!vid.getAttribute('poster')) {
                                if (vid.preload !== 'auto') {
                                    vid.preload = 'auto';
                                    vid.setAttribute('preload', 'auto');
                                }
                                enqueueFrameDecode(vid);
                            }
                        }
                    }
                }, { rootMargin: '800px' })
                : null;

            function primeVideos() {
                promoteLazyThumbImages();
                var vids = document.querySelectorAll('video');
                for (var i = 0; i < vids.length; i++) {
                    var v = vids[i];
                    promoteLazySources(v);
                    if (!v.dataset.__khPrimed) {
                        v.dataset.__khPrimed = '1';
                        v.playsInline = true;
                        v.setAttribute('playsinline', '');
                        v.setAttribute('webkit-playsinline', '');
                        if (!v.getAttribute('preload')) {
                            v.setAttribute('preload', i < 6 ? 'metadata' : 'none');
                        }
                        v.addEventListener('loadeddata', function() { this.classList.add('kh-frame-ready'); });
                        v.addEventListener('canplay', function() { this.classList.add('kh-frame-ready'); });
                        if (i < 8 && !v.getAttribute('poster')) {
                            enqueueFrameDecode(v);
                        }
                        if (videoIntersectionObserver) {
                            videoIntersectionObserver.observe(v);
                        }
                    }
                }
            }

            window.__khPrimeAllMedia = primeVideos;
            primeVideos();

            if (!window.__khTouchPreloadHooked) {
                window.__khTouchPreloadHooked = true;
                var prefetchedHrefs = Object.create(null);
                document.addEventListener('touchstart', function(ev) {
                    try {
                        var target = ev.target;
                        if (!target || !target.closest) return;
                        var card = target.closest('a, [onclick], [class*="reel" i], [class*="video" i], [data-href]');
                        if (!card) return;
                        var childVids = card.querySelectorAll ? card.querySelectorAll('video') : [];
                        for (var i = 0; i < childVids.length; i++) {
                            var cv = childVids[i];
                            cv.dataset.__khUserInteracted = '1';
                            promoteLazySources(cv);
                            cv.preload = 'auto';
                            cv.setAttribute('preload', 'auto');
                            if (cv.readyState === 0) {
                                try { cv.load(); } catch (e) {}
                            }
                        }
                        var link = card.tagName === 'A' ? card : card.closest('a');
                        var href = link && link.href;
                        if (href && href.indexOf(window.location.origin) === 0 && !prefetchedHrefs[href] && document.head) {
                            prefetchedHrefs[href] = true;
                            var pf = document.createElement('link');
                            pf.rel = 'prefetch';
                            pf.href = href;
                            document.head.appendChild(pf);
                        }
                    } catch (e) {}
                }, { passive: true, capture: true });
            }

            if (!window.__khVideoObserver && document.body) {
                window.__khVideoObserver = new MutationObserver(function() {
                    primeVideos();
                });
                window.__khVideoObserver.observe(document.body, {
                    childList: true,
                    subtree: true,
                    attributes: true,
                    attributeFilter: ['src', 'data-src', 'data-poster']
                });
            }
        } catch (e) {}
    })();
""".trimIndent()

internal fun resolveWebCacheMode(url: String?, isOnline: Boolean): Int {
    if (isOnline || KothaHubWebConfig.isAuthOrFormUrl(url)) {
        return WebSettings.LOAD_DEFAULT
    }
    return WebSettings.LOAD_CACHE_ELSE_NETWORK
}

private val AUTH_OTP_POLISH_SCRIPT = """
    (function() {
        try {
            if (typeof window.__khSetupOtpAssist === 'function') {
                window.__khSetupOtpAssist();
                return;
            }

            function setNativeValue(el, val) {
                try {
                    var proto = window.HTMLInputElement && window.HTMLInputElement.prototype;
                    var desc = proto && Object.getOwnPropertyDescriptor(proto, 'value');
                    if (desc && typeof desc.set === 'function') {
                        desc.set.call(el, val);
                    } else {
                        el.value = val;
                    }
                } catch (e) {
                    el.value = val;
                }
            }

            function emitInputEvents(el) {
                try {
                    el.dispatchEvent(new Event('input', { bubbles: true }));
                    el.dispatchEvent(new Event('change', { bubbles: true }));
                    el.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, key: 'Enter' }));
                } catch (e) {}
            }

            function isElementVisible(el) {
                if (!el) return false;
                try {
                    var st = window.getComputedStyle(el);
                    if (!st || st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') {
                        return false;
                    }
                    return el.offsetWidth > 0 || el.offsetHeight > 0;
                } catch (e) {
                    return true;
                }
            }

            function isDedicatedOtpForm(form, otpInputs) {
                if (!form) return true;
                var allInputs = form.querySelectorAll('input');
                for (var i = 0; i < allInputs.length; i++) {
                    var inp = allInputs[i];
                    if (otpInputs.indexOf(inp) !== -1) continue;
                    var type = (inp.type || 'text').toLowerCase();
                    if (type === 'hidden' || type === 'submit' || type === 'button' || type === 'checkbox' || type === 'radio') {
                        continue;
                    }
                    if (!isElementVisible(inp)) continue;
                    if (type === 'password' || type === 'email' || type === 'tel' || type === 'text') {
                        var descriptor = ((inp.name || '') + ' ' + (inp.id || '') + ' ' + (inp.placeholder || '')).toLowerCase();
                        if (/pass|email|mail|phone|mobile|user|name|first|last/.test(descriptor) || type === 'password' || type === 'email') {
                            return false;
                        }
                    }
                }
                return true;
            }

            function findSubmitButton(scope) {
                if (!scope) return null;
                var candidates = scope.querySelectorAll('button[type="submit"], input[type="submit"], button:not([type="button"])');
                for (var i = 0; i < candidates.length; i++) {
                    if (isElementVisible(candidates[i])) return candidates[i];
                }
                var allBtns = scope.querySelectorAll('button, a[role="button"], [role="button"]');
                for (var j = 0; j < allBtns.length; j++) {
                    var txt = (allBtns[j].innerText || allBtns[j].value || '').toLowerCase();
                    if (/verify|confirm|submit|continue|next|activate|ভেরিফাই|নিশ্চিত|যাচাই/.test(txt) && isElementVisible(allBtns[j])) {
                        return allBtns[j];
                    }
                }
                return null;
            }

            function triggerAutoVerify(scope, otpInputs, combinedCode) {
                if (!combinedCode || combinedCode.length < 4) return;
                if (!isDedicatedOtpForm(scope, otpInputs)) return;
                var host = scope || (otpInputs[0] && otpInputs[0].parentElement);
                if (!host) return;
                if (host.dataset.__khLastSubmittedOtp === combinedCode) return;

                if (host.__khOtpTimer) {
                    clearTimeout(host.__khOtpTimer);
                }
                host.__khOtpTimer = setTimeout(function() {
                    try {
                        var currentCombined = otpInputs.map(function(i) { return (i.value || '').trim(); }).join('');
                        if (currentCombined !== combinedCode) return;
                        if (host.dataset.__khLastSubmittedOtp === combinedCode) return;
                        host.dataset.__khLastSubmittedOtp = combinedCode;

                        var btn = findSubmitButton(scope || document);
                        if (btn) {
                            btn.disabled = false;
                            btn.click();
                        } else if (scope && typeof scope.requestSubmit === 'function') {
                            scope.requestSubmit();
                        } else if (scope && typeof scope.submit === 'function') {
                            scope.submit();
                        }
                    } catch (e) {}
                }, 280);
            }

            function looksLikeOtpInput(inp) {
                if (!inp || inp.disabled || inp.readOnly) return false;
                var type = (inp.type || 'text').toLowerCase();
                if (type !== 'text' && type !== 'number' && type !== 'tel' && type !== 'password') return false;
                if (type === 'password') {
                    var ac = (inp.getAttribute('autocomplete') || '').toLowerCase();
                    if (ac !== 'one-time-code') return false;
                }
                var attrText = (
                    (inp.getAttribute('autocomplete') || '') + ' ' +
                    (inp.name || '') + ' ' +
                    (inp.id || '') + ' ' +
                    (inp.className || '') + ' ' +
                    (inp.placeholder || '')
                ).toLowerCase();
                return /one-time-code|\botp\b|code|pin|verif|token|confirm_code|কোড/.test(attrText);
            }

            function bindSingleOtpBoxGroup(boxes) {
                var scope = boxes[0].closest('form') || boxes[0].parentElement;
                for (var i = 0; i < boxes.length; i++) {
                    (function(idx, box) {
                        if (box.dataset.__khOtpBound) return;
                        box.dataset.__khOtpBound = '1';
                        try {
                            if (!box.getAttribute('inputmode')) box.setAttribute('inputmode', 'numeric');
                            if (idx === 0 && !box.getAttribute('autocomplete')) {
                                box.setAttribute('autocomplete', 'one-time-code');
                            }
                        } catch (e) {}

                        function distributeAndSync(rawStr) {
                            var cleaned = String(rawStr || '').replace(/[^a-zA-Z0-9]/g, '');
                            if (!cleaned) return;
                            var targetIdx = idx;
                            for (var c = 0; c < cleaned.length && targetIdx < boxes.length; c++, targetIdx++) {
                                setNativeValue(boxes[targetIdx], cleaned[c]);
                                emitInputEvents(boxes[targetIdx]);
                            }
                            var nextFocus = Math.min(boxes.length - 1, idx + cleaned.length);
                            setTimeout(function() {
                                try { boxes[nextFocus].focus(); } catch (e) {}
                            }, 16);

                            var full = boxes.map(function(b) { return (b.value || '').trim(); }).join('');
                            if (full.length === boxes.length) {
                                triggerAutoVerify(scope, boxes, full);
                            }
                        }

                        box.addEventListener('paste', function(ev) {
                            var txt = ev.clipboardData && ev.clipboardData.getData('text');
                            if (txt && txt.trim().length > 1) {
                                ev.preventDefault();
                                distributeAndSync(txt.trim());
                            }
                        });

                        box.addEventListener('input', function() {
                            var val = (box.value || '').replace(/\s+/g, '');
                            if (val.length > 1) {
                                distributeAndSync(val);
                                return;
                            }
                            if (val.length === 1 && idx + 1 < boxes.length) {
                                setTimeout(function() {
                                    try { boxes[idx + 1].focus(); } catch (e) {}
                                }, 16);
                            }
                            var full = boxes.map(function(b) { return (b.value || '').trim(); }).join('');
                            if (full.length === boxes.length) {
                                triggerAutoVerify(scope, boxes, full);
                            }
                        });

                        box.addEventListener('keydown', function(ev) {
                            if (ev.key === 'Backspace' && !box.value && idx > 0) {
                                try {
                                    boxes[idx - 1].focus();
                                    setNativeValue(boxes[idx - 1], '');
                                    emitInputEvents(boxes[idx - 1]);
                                } catch (e) {}
                            }
                        });
                    })(i, boxes[i]);
                }
            }

            function bindSingleInput(inp) {
                if (inp.dataset.__khOtpBound) return;
                inp.dataset.__khOtpBound = '1';
                var scope = inp.closest('form') || inp.parentElement;
                try {
                    if (!inp.getAttribute('autocomplete')) inp.setAttribute('autocomplete', 'one-time-code');
                    if (!inp.getAttribute('inputmode') && (inp.maxLength >= 4 && inp.maxLength <= 8)) {
                        inp.setAttribute('inputmode', 'numeric');
                    }
                } catch (e) {}

                var expectedLen = (inp.maxLength >= 4 && inp.maxLength <= 8) ? inp.maxLength : 0;

                inp.addEventListener('paste', function() {
                    setTimeout(function() {
                        var v = (inp.value || '').trim();
                        if (/^[a-zA-Z0-9]{4,8}$/.test(v)) {
                            emitInputEvents(inp);
                            triggerAutoVerify(scope, [inp], v);
                        }
                    }, 30);
                });

                inp.addEventListener('input', function() {
                    var v = (inp.value || '').trim();
                    if (expectedLen > 0 && v.length === expectedLen) {
                        emitInputEvents(inp);
                        triggerAutoVerify(scope, [inp], v);
                    }
                });
            }

            function setupOtpAssist() {
                var forms = document.querySelectorAll('form');
                var handled = [];
                for (var f = 0; f < forms.length; f++) {
                    var singleBoxes = [];
                    var inputs = forms[f].querySelectorAll('input');
                    for (var i = 0; i < inputs.length; i++) {
                        if (inputs[i].maxLength === 1 && isElementVisible(inputs[i])) {
                            singleBoxes.push(inputs[i]);
                        }
                    }
                    if (singleBoxes.length >= 4 && singleBoxes.length <= 8) {
                        bindSingleOtpBoxGroup(singleBoxes);
                        singleBoxes.forEach(function(b) { handled.push(b); });
                    }
                }

                var allVisibleBoxes = Array.prototype.slice.call(
                    document.querySelectorAll('input[maxlength="1"]')
                ).filter(function(b) {
                    return isElementVisible(b) && handled.indexOf(b) === -1;
                });
                if (allVisibleBoxes.length >= 4 && allVisibleBoxes.length <= 8) {
                    bindSingleOtpBoxGroup(allVisibleBoxes);
                    allVisibleBoxes.forEach(function(b) { handled.push(b); });
                }

                var otpSingles = document.querySelectorAll('input');
                for (var k = 0; k < otpSingles.length; k++) {
                    var el = otpSingles[k];
                    if (handled.indexOf(el) !== -1) continue;
                    if (isElementVisible(el) && looksLikeOtpInput(el)) {
                        bindSingleInput(el);
                    }
                }
            }

            window.__khSetupOtpAssist = setupOtpAssist;
            setupOtpAssist();

            if (!window.__khOtpObserver && document.body) {
                window.__khOtpObserver = new MutationObserver(function() {
                    setupOtpAssist();
                });
                window.__khOtpObserver.observe(document.body, { childList: true, subtree: true });
            }
        } catch (e) {}
    })();
""".trimIndent()
