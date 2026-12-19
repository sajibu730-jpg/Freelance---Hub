package com.freelancehub.app.calling

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.ToneGenerator
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.annotation.Keep
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import com.freelancehub.app.data.InAppCallRepository
import com.freelancehub.app.data.RemoteCommunicationRepository
import com.freelancehub.app.data.RemotePresenceRepository
import com.freelancehub.app.data.RuntimeBackendConfig
import com.freelancehub.app.notifications.FreelanceHubMessagingService
import com.freelancehub.app.network.SecureApiClient
import com.freelancehub.app.security.TokenStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val CALL_ASSET_URL = "https://appassets.androidplatform.net/assets/call.html"

private fun hasInternetConnection(context: Context): Boolean {
    val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val network = manager.activeNetwork ?: return false
    val capabilities = manager.getNetworkCapabilities(network) ?: return false
    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

@Keep
class CallWebViewBridge(
    private val onSignal: (String, String) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onError: (String) -> Unit
) {
    @Keep
    @JavascriptInterface
    fun sendSignal(kind: String, payload: String) = onSignal(kind, payload)

    @Keep
    @JavascriptInterface
    fun onCallState(value: String) = onStatus(value)

    @Keep
    @JavascriptInterface
    fun onMediaError(value: String) = onError(value)
}

class InAppCallActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getStringExtra(EXTRA_CALL_ID)?.let {
            FreelanceHubMessagingService.dismissIncomingCallNotification(this, it)
        }
        setContent {
            MaterialTheme {
                InAppCallScreen(
                    contractId = intent.getStringExtra(EXTRA_CONTRACT_ID),
                    conversationId = intent.getStringExtra(EXTRA_CONVERSATION_ID),
                    callId = intent.getStringExtra(EXTRA_CALL_ID),
                    participantName = intent.getStringExtra(EXTRA_PARTICIPANT_NAME).orEmpty(),
                    mediaType = intent.getStringExtra(EXTRA_MEDIA_TYPE) ?: "audio",
                    incoming = intent.getBooleanExtra(EXTRA_INCOMING, false),
                    notificationId = intent.getStringExtra(EXTRA_NOTIFICATION_ID),
                    onClose = { finish() }
                )
            }
        }
    }

    companion object {
        const val EXTRA_CONTRACT_ID = "call_contract_id"
        const val EXTRA_CALL_ID = "call_id"
        const val EXTRA_CONVERSATION_ID = "call_conversation_id"
        const val EXTRA_PARTICIPANT_NAME = "call_participant_name"
        const val EXTRA_MEDIA_TYPE = "call_media_type"
        const val EXTRA_INCOMING = "call_incoming"
        const val EXTRA_NOTIFICATION_ID = "call_notification_id"

        fun outgoingIntent(
            context: Context,
            contractId: String,
            participantName: String,
            mediaType: String,
            conversationId: String? = null
        ) = Intent(context, InAppCallActivity::class.java).apply {
            putExtra(EXTRA_CONTRACT_ID, contractId)
            conversationId?.let { putExtra(EXTRA_CONVERSATION_ID, it) }
            putExtra(EXTRA_PARTICIPANT_NAME, participantName)
            putExtra(EXTRA_MEDIA_TYPE, mediaType)
            putExtra(EXTRA_INCOMING, false)
        }

        fun incomingIntent(
            context: Context,
            callId: String,
            participantName: String,
            mediaType: String,
            notificationId: String? = null
        ) = Intent(context, InAppCallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_CALL_ID, callId)
            notificationId?.let { putExtra(EXTRA_NOTIFICATION_ID, it) }
            putExtra(EXTRA_PARTICIPANT_NAME, participantName)
            putExtra(EXTRA_MEDIA_TYPE, mediaType)
            putExtra(EXTRA_INCOMING, true)
        }
    }
}

@Composable
private fun InAppCallScreen(
    contractId: String?,
    conversationId: String?,
    callId: String?,
    participantName: String,
    mediaType: String,
    incoming: Boolean,
    notificationId: String?,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val config = remember { RuntimeBackendConfig.current() }
    val tokenStore = remember { TokenStore(context.applicationContext) }
    val repository = remember(config) {
        if (config.isConfigured()) InAppCallRepository(
            SecureApiClient(config)
        ) { tokenStore.readAccessToken() } else null
    }
    val presenceRepository = remember(config) {
        if (config.isConfigured()) RemotePresenceRepository(
            SecureApiClient(config)
        ) { tokenStore.readAccessToken() } else null
    }
    val notificationRepository = remember(config) {
        if (config.isConfigured()) RemoteCommunicationRepository(
            SecureApiClient(config)
        ) { tokenStore.readAccessToken() } else null
    }
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val assetLoader = remember(context) {
        WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
            .build()
    }

    var session by remember { mutableStateOf<InAppCallRepository.CallSession?>(null) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var webViewReady by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf(if (incoming) "Incoming call" else "Ready to call") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var microphoneEnabled by remember { mutableStateOf(true) }
    var cameraEnabled by remember { mutableStateOf(true) }
    var speakerEnabled by remember { mutableStateOf(mediaType == "video") }
    var pendingPermissionAction by remember { mutableStateOf("") }
    var iceServersJson by remember { mutableStateOf("") }
    var iceCredentialsLoading by remember { mutableStateOf(false) }
    var callDurationSeconds by remember { mutableStateOf(0L) }
    var compactMode by remember { mutableStateOf(false) }

    val bridge = remember(session?.id, repository) {
        val activeId = session?.id
        val activeRepository = repository
        if (activeId == null || activeRepository == null) null else CallWebViewBridge(
            onSignal = { kind, payloadText ->
                scope.launch(Dispatchers.IO) {
                    runCatching {
                        activeRepository.sendSignal(activeId, kind, JSONObject(payloadText))
                    }.onFailure { failure ->
                        mainHandler.post {
                            error = failure.message ?: "Unable to send call signaling data."
                        }
                    }
                }
            },
            onStatus = { value -> mainHandler.post { message = value.take(160) } },
            onError = { value ->
                mainHandler.post {
                    error = value.take(240)
                    message = "Call setup failed."
                }
                scope.launch(Dispatchers.IO) {
                    runCatching { activeRepository.endCall(activeId) }
                        .onSuccess { ended ->
                            mainHandler.post {
                                session = ended
                                webView?.evaluateJavascript("window.endCall()", null)
                                webViewReady = false
                                webView = null
                            }
                        }
                }
            }
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = CallPermissionPolicy.requiredPermissions(mediaType)
            .all { result[it] == true }
        if (!granted) {
            error = if (mediaType == "video") {
                "Camera and microphone permission are required for a video call."
            } else {
                "Microphone permission is required for an audio call."
            }
            pendingPermissionAction = ""
        } else {
            val action = pendingPermissionAction
            pendingPermissionAction = ""
            scope.launch {
                val activeRepository = repository
                if (activeRepository == null) {
                    error = "Calling is unavailable because the backend is not configured."
                    return@launch
                }
                if (action == "start" && !hasInternetConnection(context)) {
                    error = "Your internet connection is off."
                    return@launch
                }
                busy = true
                error = ""
                runCatching {
                    withContext(Dispatchers.IO) {
                        when (action) {
                            "accept" -> activeRepository.respondToCall(requireNotNull(callId), "accept")
                            "start" -> activeRepository.startCall(requireNotNull(contractId), mediaType)
                            else -> throw IllegalStateException("Unknown call action.")
                        }
                    }
                }.onSuccess {
                    session = it
                    message = if (it.status == "ringing") "Calling…" else "Connecting…"
                }.onFailure {
                    error = it.message ?: "Unable to start the call."
                }
                busy = false
            }
        }
    }

    fun requestCallPermissions(action: String) {
        if (busy) return
        if (mediaType != "audio" && mediaType != "video") {
            error = "Unsupported call type."
            return
        }
        val required = CallPermissionPolicy.requiredPermissions(mediaType)
        val missing = required.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            // Reuse previously granted Android permissions without showing another prompt.
            pendingPermissionAction = action
            val activeRepository = repository
            if (activeRepository == null) {
                error = "Calling is unavailable because the backend is not configured."
                pendingPermissionAction = ""
                return
            }
            if (!hasInternetConnection(context)) {
                error = "Your internet connection is off."
                pendingPermissionAction = ""
                return
            }
            scope.launch {
                busy = true
                error = ""
                runCatching {
                    withContext(Dispatchers.IO) {
                        when (action) {
                            "accept" -> activeRepository.respondToCall(requireNotNull(callId), "accept")
                            "start" -> activeRepository.startCall(requireNotNull(contractId), mediaType)
                            else -> throw IllegalStateException("Unknown call action.")
                        }
                    }
                }.onSuccess {
                    session = it
                    message = if (it.status == "ringing") "Calling…" else "Connecting…"
                }.onFailure {
                    error = it.message ?: "Unable to start the call."
                }
                pendingPermissionAction = ""
                busy = false
            }
        } else {
            // Android's OS-level permission is required only the first time (or after revocation).
            pendingPermissionAction = action
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    LaunchedEffect(contractId, incoming) {
        if (!incoming && !contractId.isNullOrBlank()) {
            requestCallPermissions("start")
        }
    }

    fun endCurrentCall() {
        val activeRepository = repository
        val current = session
        scope.launch {
            if (activeRepository != null && current != null &&
                (current.status == "ringing" || current.status == "accepted")
            ) {
                runCatching {
                    val ended = withContext(Dispatchers.IO) { activeRepository.endCall(current.id) }
                    session = ended
                    message = if (ended.status == "missed") "Call missed" else "Call ended"
                }.onFailure {
                    error = it.message ?: "Unable to end the call."
                    session = current.copy(status = "ended")
                    message = "Call ended on this device; server cleanup is pending."
                }
            } else {
                message = "Call ended"
            }
            webView?.evaluateJavascript("window.endCall()", null)
            webViewReady = false
            webView = null
        }
    }

    LaunchedEffect(notificationId, notificationRepository) {
        val id = notificationId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val notifications = notificationRepository ?: return@LaunchedEffect
        runCatching {
            withContext(Dispatchers.IO) { notifications.markNotificationRead(id) }
        }
    }

    BackHandler(
        enabled = session?.status == "ringing" || session?.status == "accepted"
    ) {
        // Back minimizes the call UI without ending the session or destroying WebRTC.
        compactMode = true
    }

    LaunchedEffect(repository, incoming, callId) {
        if (repository == null) {
            error = "Calling is unavailable because the backend is not configured."
            return@LaunchedEffect
        }
        if (incoming && !callId.isNullOrBlank()) {
            runCatching {
                withContext(Dispatchers.IO) { repository.getCall(callId) }
            }.onSuccess { found ->
                if (found == null || found.recipientId.isBlank()) {
                    error = "This call invitation is no longer available."
                } else {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            repository.listIncomingCalls(found.recipientId)
                            repository.markCallNotificationRead(callId)
                        }
                    }
                    val refreshed = withContext(Dispatchers.IO) { repository.getCall(callId) }
                    session = refreshed
                    message = if (refreshed?.status == "ringing") {
                        "Incoming ${refreshed.mediaType} call"
                    } else {
                        "Call ${refreshed?.status ?: "unavailable"}"
                    }
                }
            }.onFailure { error = it.message ?: "Unable to load the incoming call." }
        }
    }

    DisposableEffect(session?.id, session?.status, incoming) {
        var ringback: ToneGenerator? = null
        var incomingRingtone: android.media.Ringtone? = null
        val ringAudioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val previousRingVolume = ringAudioManager.getStreamVolume(AudioManager.STREAM_RING)
        val previousAudioMode = ringAudioManager.mode
        val previousSpeakerState = ringAudioManager.isSpeakerphoneOn
        val raisedRingVolume = incoming && session?.status == "ringing"
        if (raisedRingVolume) {
            // Temporarily raise the ringtone stream for this incoming call;
            // restore the user's previous setting as soon as the call alert ends.
            runCatching {
                ringAudioManager.setStreamVolume(
                    AudioManager.STREAM_RING,
                    ringAudioManager.getStreamMaxVolume(AudioManager.STREAM_RING),
                    0
                )
            }
        }
        if (incoming && session?.status == "ringing") {
            incomingRingtone = runCatching {
                val ringtoneUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ringtoneUri?.let { RingtoneManager.getRingtone(context, it) }
            }.getOrNull()
            incomingRingtone?.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            // Request full ringtone playback gain; the device's ring-volume and
            // Do Not Disturb settings remain respected by Android.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                incomingRingtone?.volume = 1.0f
                incomingRingtone?.isLooping = true
            }
            runCatching { incomingRingtone?.play() }
        }
        if (!incoming && session?.status == "ringing") {
            // Ringback is an audible alert for the caller, so route it through
            // the device ring stream rather than the quiet in-call earpiece stream.
            // Route ringback to the handset earpiece rather than the bottom loudspeaker.
            runCatching {
                ringAudioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                ringAudioManager.isSpeakerphoneOn = false
            }
            ringback = runCatching { ToneGenerator(AudioManager.STREAM_VOICE_CALL, 100) }.getOrNull()
            runCatching { ringback?.startTone(ToneGenerator.TONE_SUP_RINGTONE, 60_000) }
        }
        onDispose {
            ringback?.stopTone()
            ringback?.release()
            incomingRingtone?.stop()
            if (!incoming && session?.status == "ringing") {
                runCatching {
                    ringAudioManager.isSpeakerphoneOn = previousSpeakerState
                    ringAudioManager.mode = previousAudioMode
                }
            }
            if (raisedRingVolume) {
                runCatching {
                    ringAudioManager.setStreamVolume(AudioManager.STREAM_RING, previousRingVolume, 0)
                }
            }
        }
    }

    LaunchedEffect(session?.id, session?.status) {
        callDurationSeconds = 0L
        if (session?.status == "accepted") {
            while (isActive && session?.status == "accepted") {
                delay(1_000L)
                callDurationSeconds += 1L
            }
        }
    }

    LaunchedEffect(session?.id, session?.status, conversationId, presenceRepository, incoming) {
        if (incoming || session?.status != "ringing" || conversationId.isNullOrBlank()) {
            return@LaunchedEffect
        }
        val presence = presenceRepository ?: return@LaunchedEffect
        while (isActive && session?.status == "ringing") {
            runCatching {
                withContext(Dispatchers.IO) { presence.getConversationPresence(conversationId) }
            }.onSuccess { remote ->
                message = if (remote.isOnline) "Ringing…" else "Calling…"
            }
            delay(5_000L)
        }
    }

    LaunchedEffect(session?.id, session?.status, repository) {
        val current = session ?: return@LaunchedEffect
        val activeRepository = repository ?: return@LaunchedEffect
        if (current.status == "ringing") {
            message = if (incoming) "Incoming call…" else "Calling…"
            val ringDeadline = android.os.SystemClock.elapsedRealtime() + 50_000L
            while (isActive) {
                delay(1_200L)
                var latest = runCatching {
                    withContext(Dispatchers.IO) { activeRepository.getCall(current.id) }
                }.getOrNull() ?: continue
                if (!incoming && latest.status == "ringing" &&
                    android.os.SystemClock.elapsedRealtime() >= ringDeadline
                ) {
                    latest = runCatching {
                        withContext(Dispatchers.IO) { activeRepository.endCall(current.id) }
                    }.getOrNull() ?: latest
                }
                if (latest.status != "ringing") {
                    session = latest
                    message = if (latest.status == "accepted") "Connecting…" else "Call ${latest.status}"
                    break
                }
            }
        }
    }

    LaunchedEffect(session?.id, session?.status, repository) {
        val accepted = session?.takeIf { it.status == "accepted" } ?: run {
            iceServersJson = ""
            return@LaunchedEffect
        }
        val activeRepository = repository ?: return@LaunchedEffect
        iceCredentialsLoading = true
        error = ""
        runCatching {
            withContext(Dispatchers.IO) { activeRepository.getIceServers(accepted.id) }
        }.onSuccess { servers ->
            iceServersJson = servers.toString()
        }.onFailure { failure ->
            // TURN is an enhancement, not a prerequisite: keep trying direct P2P
            // through the STUN fallback when the relay provider is unavailable.
            iceServersJson = "[]"
            error = failure.message ?: "TURN relay is unavailable; trying a direct connection."
            message = "TURN unavailable. Trying direct connection…"
        }
        iceCredentialsLoading = false
    }
    LaunchedEffect(session?.id, session?.status, repository) {
        val accepted = session?.takeIf { it.status == "accepted" } ?: return@LaunchedEffect
        val activeRepository = repository ?: return@LaunchedEffect
        var lastHeartbeatAt = 0L
        while (isActive) {
            val activeWebView = webView?.takeIf { webViewReady }
            val elapsed = android.os.SystemClock.elapsedRealtime()
            if (lastHeartbeatAt == 0L || elapsed - lastHeartbeatAt >= 20_000L) {
                runCatching {
                    withContext(Dispatchers.IO) { activeRepository.touchCall(accepted.id) }
                }.onFailure {
                    error = it.message ?: "Call connection heartbeat failed."
                }
                lastHeartbeatAt = elapsed
            }
            val latest = runCatching {
                withContext(Dispatchers.IO) { activeRepository.getCall(accepted.id) }
            }.getOrNull()
            if (latest == null || latest.status != "accepted") {
                session = latest ?: accepted.copy(status = "ended")
                message = "Call ${session?.status ?: "ended"}"
                activeWebView?.evaluateJavascript("window.endCall()", null)
                webViewReady = false
                webView = null
                break
            }
            if (activeWebView != null) {
                val signals = runCatching {
                    withContext(Dispatchers.IO) { activeRepository.receiveSignals(accepted.id) }
                }.getOrElse {
                    error = it.message ?: "Unable to receive call signaling data."
                    emptyList()
                }
                signals.forEach { signal ->
                    val kindJson = JSONObject.quote(signal.kind)
                    val payloadJson = JSONObject.quote(signal.payload.toString())
                    activeWebView.post {
                        activeWebView.evaluateJavascript(
                            "window.receiveSignal($kindJson,$payloadJson)",
                            null
                        )
                    }
                }
            }
            delay(1_000L)
        }
    }

    DisposableEffect(context, session?.id, session?.status) {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val previousMode = audioManager.mode
        val previousSpeaker = audioManager.isSpeakerphoneOn
        if (session?.status == "accepted") {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            audioManager.isSpeakerphoneOn = speakerEnabled
        }
        onDispose {
            audioManager.isSpeakerphoneOn = previousSpeaker
            audioManager.mode = previousMode
        }
    }

    DisposableEffect(webView) {
        onDispose {
            webView?.stopLoading()
            webView?.loadUrl("about:blank")
            webView?.removeJavascriptInterface("AndroidBridge")
            webView?.destroy()
        }
    }

    Column(
        modifier = Modifier.fillMaxSize()
            .background(Color(0xFF0D1B35))
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("FREELANCE HUB", color = Color(0xFF8CB5FF), fontSize = 13.sp)
        Spacer(Modifier.height(14.dp))
        Text(participantName.ifBlank { "Freelance Hub member" }, color = Color.White, fontSize = 24.sp)
        Text(if (mediaType == "video") "Video call" else "Audio call", color = Color(0xFFB9C9E4))
        Spacer(Modifier.height(14.dp))

        if (session?.status == "accepted" && bridge != null && iceServersJson.isNotBlank()) {
            AndroidView(
                modifier = Modifier.fillMaxWidth().height(if (compactMode) 1.dp else if (mediaType == "video") 360.dp else 170.dp),
                factory = { viewContext ->
                    WebView(viewContext).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.setSupportMultipleWindows(false)
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        addJavascriptInterface(bridge, "AndroidBridge")
                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(
                                view: WebView,
                                request: WebResourceRequest
                            ) = if (request.url.toString() == CALL_ASSET_URL) {
                                assetLoader.shouldInterceptRequest(request.url)
                            } else null

                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: WebResourceRequest
                            ): Boolean = request.url.toString() != CALL_ASSET_URL

                            override fun onPageFinished(view: WebView, url: String) {
                                if (url == CALL_ASSET_URL) {
                                    val mediaJson = JSONObject.quote(mediaType)
                                    val iceJson = JSONObject.quote(iceServersJson)
                                    view.evaluateJavascript(
                                        "window.startCall($mediaJson, ${!incoming}, JSON.parse($iceJson))",
                                        null
                                    )
                                    webView = view
                                    webViewReady = true
                                }
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onPermissionRequest(request: PermissionRequest) {
                                val trustedOrigin = request.origin.scheme == "https" &&
                                    request.origin.host == "appassets.androidplatform.net"
                                val requested = request.resources.toSet()
                                val allowedResources = setOf(
                                    PermissionRequest.RESOURCE_AUDIO_CAPTURE,
                                    PermissionRequest.RESOURCE_VIDEO_CAPTURE
                                )
                                val hasMicrophone = ContextCompat.checkSelfPermission(
                                    viewContext, Manifest.permission.RECORD_AUDIO
                                ) == PackageManager.PERMISSION_GRANTED
                                val hasCamera = ContextCompat.checkSelfPermission(
                                    viewContext, Manifest.permission.CAMERA
                                ) == PackageManager.PERMISSION_GRANTED
                                val allowed = requested.filter { resource ->
                                    resource == PermissionRequest.RESOURCE_AUDIO_CAPTURE && hasMicrophone ||
                                        resource == PermissionRequest.RESOURCE_VIDEO_CAPTURE &&
                                        mediaType == "video" && hasCamera
                                }
                                if (!trustedOrigin || requested.isEmpty() ||
                                    requested.any { it !in allowedResources } ||
                                    allowed.size != requested.size
                                ) {
                                    request.deny()
                                } else {
                                    request.grant(allowed.toTypedArray())
                                }
                            }
                        }
                        webView = this
                        loadUrl(CALL_ASSET_URL)
                    }
                },
                update = {}
            )
        } else if (session?.status == "accepted" && iceCredentialsLoading) {
            Text("Preparing secure network connection…", color = Color(0xFFB9C9E4))
        } else {
            Surface(shape = CircleShape, color = Color(0xFF183A70), modifier = Modifier.size(100.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Text(participantName.firstOrNull()?.uppercase() ?: "F", color = Color.White, fontSize = 38.sp)
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        if (compactMode && (session?.status == "ringing" || session?.status == "accepted")) {
            Surface(modifier = Modifier.fillMaxWidth(), color = Color(0xFF183A70), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (session?.status == "accepted") "Call connected" else message, color = Color.White, fontSize = 16.sp)
                    if (session?.status == "accepted") {
                        val mins = callDurationSeconds / 60L
                        val secs = callDurationSeconds % 60L
                        Text("%02d:%02d".format(mins, secs), color = Color(0xFF8CB5FF), fontSize = 20.sp)
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = { compactMode = false }) { Text("Open call") }
                        IconButton(onClick = { endCurrentCall() }, modifier = Modifier.size(54.dp).background(Color(0xFFB42318), CircleShape)) {
                            Icon(Icons.Filled.CallEnd, contentDescription = "End call", tint = Color.White)
                        }
                    }
                }
            }
        } else {
        Text(message, color = Color.White, fontSize = 16.sp)
        if (session?.status == "accepted") {
            val hours = callDurationSeconds / 3600L
            val minutes = (callDurationSeconds % 3600L) / 60L
            val seconds = callDurationSeconds % 60L
            val duration = if (hours > 0) {
                "%d:%02d:%02d".format(hours, minutes, seconds)
            } else {
                "%02d:%02d".format(minutes, seconds)
            }
            Text(duration, color = Color(0xFF8CB5FF), fontSize = 18.sp)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "Calls are not recorded. Keep work and payments on Freelance Hub.",
            color = Color(0xFFB9C9E4),
            fontSize = 12.sp
        )
        if (error.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(error, color = Color(0xFFFFB4AB), fontSize = 13.sp)
        }
        Spacer(Modifier.height(20.dp))

        if (session == null && !incoming) {
            Text(if (busy) "Starting call…" else "Preparing call…", color = Color(0xFFB9C9E4))
        } else if (incoming && session?.status == "ringing") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = { requestCallPermissions("accept") },
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16834A))
                ) { Text("Accept") }
                OutlinedButton(onClick = {
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                repository?.respondToCall(requireNotNull(callId), "reject")
                            }
                        }
                        onClose()
                    }
                }) { Text("Decline") }
            }
        } else if (session?.status == "ringing" || session?.status == "accepted") {
            if (session?.status == "accepted") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        microphoneEnabled = !microphoneEnabled
                        webView?.evaluateJavascript("window.toggleMic()", null)
                    }) { Text(if (microphoneEnabled) "Mute" else "Unmute") }
                    if (mediaType == "video") {
                        OutlinedButton(onClick = {
                            cameraEnabled = !cameraEnabled
                            webView?.evaluateJavascript("window.toggleCamera()", null)
                        }) { Text(if (cameraEnabled) "Camera off" else "Camera on") }
                        OutlinedButton(onClick = {
                            webView?.evaluateJavascript("window.switchCamera()", null)
                        }) { Text("Flip") }
                    }
                    OutlinedButton(onClick = {
                        speakerEnabled = !speakerEnabled
                        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                        audioManager.isSpeakerphoneOn = speakerEnabled
                    }) { Text(if (speakerEnabled) "Speaker off" else "Speaker on") }
                }
            }
            Spacer(Modifier.height(10.dp))
            IconButton(
                onClick = { endCurrentCall() },
                modifier = Modifier.size(68.dp)
                    .background(Color(0xFFB42318), CircleShape)
            ) {
                Icon(
                    imageVector = Icons.Filled.CallEnd,
                    contentDescription = "End call",
                    tint = Color.White,
                    modifier = Modifier.size(32.dp)
                )
            }
        } else if (session?.status == "ended" || session?.status == "rejected" ||
            session?.status == "missed" || session?.status == "cancelled"
        ) {
            Button(onClick = onClose) { Text("Close") }
        } else if (incoming && session == null) {
            Button(onClick = onClose) { Text("Close") }
        }
        }
    }
}