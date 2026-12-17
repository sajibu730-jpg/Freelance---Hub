package com.freelancehub.app.calling

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import com.freelancehub.app.data.InAppCallRepository
import com.freelancehub.app.data.RuntimeBackendConfig
import com.freelancehub.app.network.SecureApiClient
import com.freelancehub.app.security.TokenStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import livekit.org.webrtc.IceCandidate
import livekit.org.webrtc.PeerConnection
import livekit.org.webrtc.SurfaceViewRenderer
import livekit.org.webrtc.VideoTrack
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

class InAppCallActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                InAppCallScreen(
                    contractId = intent.getStringExtra(EXTRA_CONTRACT_ID),
                    callId = intent.getStringExtra(EXTRA_CALL_ID),
                    participantName = intent.getStringExtra(EXTRA_PARTICIPANT_NAME).orEmpty(),
                    mediaType = intent.getStringExtra(EXTRA_MEDIA_TYPE) ?: "audio",
                    incoming = intent.getBooleanExtra(EXTRA_INCOMING, false),
                    onClose = { finish() }
                )
            }
        }
    }

    companion object {
        const val EXTRA_CONTRACT_ID = "call_contract_id"
        const val EXTRA_CALL_ID = "call_id"
        const val EXTRA_PARTICIPANT_NAME = "call_participant_name"
        const val EXTRA_MEDIA_TYPE = "call_media_type"
        const val EXTRA_INCOMING = "call_incoming"

        fun outgoingIntent(
            context: Context,
            contractId: String,
            participantName: String,
            mediaType: String
        ) = Intent(context, InAppCallActivity::class.java).apply {
            putExtra(EXTRA_CONTRACT_ID, contractId)
            putExtra(EXTRA_PARTICIPANT_NAME, participantName)
            putExtra(EXTRA_MEDIA_TYPE, mediaType)
            putExtra(EXTRA_INCOMING, false)
        }

        fun incomingIntent(
            context: Context,
            callId: String,
            participantName: String,
            mediaType: String
        ) = Intent(context, InAppCallActivity::class.java).apply {
            putExtra(EXTRA_CALL_ID, callId)
            putExtra(EXTRA_PARTICIPANT_NAME, participantName)
            putExtra(EXTRA_MEDIA_TYPE, mediaType)
            putExtra(EXTRA_INCOMING, true)
        }
    }
}

@Composable
private fun InAppCallScreen(
    contractId: String?,
    callId: String?,
    participantName: String,
    mediaType: String,
    incoming: Boolean,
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
    val scope = rememberCoroutineScope()
    var session by remember { mutableStateOf<InAppCallRepository.CallSession?>(null) }
    var engine by remember { mutableStateOf<WebRtcCallEngine?>(null) }
    var localVideoTrack by remember { mutableStateOf<VideoTrack?>(null) }
    var remoteVideoTrack by remember { mutableStateOf<VideoTrack?>(null) }
    var message by remember { mutableStateOf(if (incoming) "Incoming call" else "Ready to call") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var microphoneEnabled by remember { mutableStateOf(true) }
    var cameraEnabled by remember { mutableStateOf(true) }
    var speakerEnabled by remember { mutableStateOf(mediaType == "video") }
    var pendingPermissionAction by remember { mutableStateOf("") }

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
                busy = true
                error = ""
                runCatching {
                    withContext(Dispatchers.IO) {
                        when (action) {
                            "accept" -> activeRepository.respondToCall(
                                requireNotNull(callId), "accept"
                            )
                            "start" -> activeRepository.startCall(
                                requireNotNull(contractId), mediaType
                            )
                            else -> throw IllegalStateException("Unknown call action.")
                        }
                    }
                }.onSuccess {
                    session = it
                    message = if (it.status == "ringing") "Calling…" else "Connecting securely…"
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
        pendingPermissionAction = action
        permissionLauncher.launch(CallPermissionPolicy.requiredPermissions(mediaType).toTypedArray())
    }

    fun endCurrentCall() {
        val activeRepository = repository
        val current = session
        scope.launch {
            if (activeRepository != null && current != null &&
                current.status in setOf("ringing", "accepted")
            ) {
                runCatching {
                    withContext(Dispatchers.IO) { activeRepository.endCall(current.id) }
                }.onFailure { error = it.message ?: "Unable to end the call." }
            }
            session = current?.copy(status = "ended")
            message = "Call ended"
            engine?.close()
            engine = null
            localVideoTrack = null
            remoteVideoTrack = null
        }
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
                        withContext(Dispatchers.IO) { repository.listIncomingCalls(found.recipientId) }
                    }
                    val refreshed = withContext(Dispatchers.IO) { repository.getCall(callId) }
                    session = refreshed
                    if (refreshed?.status == "ringing") {
                        message = "Incoming ${refreshed.mediaType} call"
                    } else {
                        message = "Call ${refreshed?.status ?: "unavailable"}"
                    }
                }
            }.onFailure { error = it.message ?: "Unable to load the incoming call." }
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
                    message = if (latest.status == "accepted") "Connecting securely…" else "Call ${latest.status}"
                    break
                }
            }
        }
    }

    LaunchedEffect(session?.id, session?.status, repository) {
        val accepted = session?.takeIf { it.status == "accepted" } ?: return@LaunchedEffect
        val activeRepository = repository ?: return@LaunchedEffect
        val rtc = runCatching {
            WebRtcCallEngine(
                context = context,
                onLocalIceCandidate = { candidate ->
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                            activeRepository.sendSignal(
                                accepted.id,
                                "ice",
                                JSONObject()
                                    .put("sdpMid", candidate.sdpMid ?: JSONObject.NULL)
                                    .put("sdpMLineIndex", candidate.sdpMLineIndex)
                                    .put("candidate", candidate.sdp)
                            )
                        }.onFailure { failure ->
                            withContext(Dispatchers.Main) {
                                error = failure.message ?: "Unable to send call network data."
                            }
                        }
                    }
                },
                onRemoteVideoTrack = { track ->
                    Handler(Looper.getMainLooper()).post { remoteVideoTrack = track }
                },
                onIceStateChanged = { state ->
                    Handler(Looper.getMainLooper()).post {
                        message = when (state) {
                            PeerConnection.IceConnectionState.CONNECTED,
                            PeerConnection.IceConnectionState.COMPLETED -> "Connected"
                            PeerConnection.IceConnectionState.CHECKING -> "Connecting…"
                            PeerConnection.IceConnectionState.DISCONNECTED -> "Network interrupted"
                            PeerConnection.IceConnectionState.FAILED -> "Connection failed. A TURN relay may be required on this network."
                            PeerConnection.IceConnectionState.CLOSED -> "Call ended"
                            else -> "Preparing secure connection…"
                        }
                    }
                }
            )
        }.getOrElse {
            error = it.message ?: "Unable to initialize secure calling."
            null
        } ?: return@LaunchedEffect

        engine = rtc
        val remoteDescriptionSet = AtomicBoolean(false)
        val pendingIce = ConcurrentLinkedQueue<IceCandidate>()
        fun flushPendingIce() {
            if (remoteDescriptionSet.get()) {
                while (true) {
                    val candidate = pendingIce.poll() ?: break
                    rtc.addRemoteIceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp)
                }
            }
        }

        try {
            check(rtc.createPeerConnection()) { "Unable to create the secure call connection." }
            withContext(Dispatchers.IO) {
                rtc.startLocalMedia(mediaType == "video")
            }
            localVideoTrack = rtc.localVideoTrack
            if (!incoming) {
                rtc.createOffer(
                    onCreated = { sdp ->
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                activeRepository.sendSignal(accepted.id, "offer", JSONObject().put("sdp", sdp))
                            }.onFailure { failure ->
                                withContext(Dispatchers.Main) {
                                    error = failure.message ?: "Unable to send the call invitation data."
                                }
                            }
                        }
                    },
                    onFailure = { failure ->
                        Handler(Looper.getMainLooper()).post { error = failure }
                    }
                )
            }

            while (isActive) {
                val latest = runCatching {
                    withContext(Dispatchers.IO) { activeRepository.getCall(accepted.id) }
                }.getOrNull()
                if (latest == null || latest.status != "accepted") {
                    session = latest ?: accepted.copy(status = "ended")
                    message = "Call ${session?.status ?: "ended"}"
                    break
                }

                val signals = runCatching {
                    withContext(Dispatchers.IO) { activeRepository.receiveSignals(accepted.id) }
                }.getOrElse {
                    error = it.message ?: "Unable to receive call network data."
                    emptyList()
                }
                for (signal in signals) {
                    when (signal.kind) {
                        "offer" -> if (incoming) {
                            val sdp = signal.payload.optString("sdp")
                            rtc.setRemoteOffer(
                                sdp,
                                onSet = {
                                    remoteDescriptionSet.set(true)
                                    flushPendingIce()
                                    rtc.createAnswer(
                                        onCreated = { answer ->
                                            scope.launch(Dispatchers.IO) {
                                                runCatching {
                                                    activeRepository.sendSignal(
                                                        accepted.id, "answer",
                                                        JSONObject().put("sdp", answer)
                                                    )
                                                }.onFailure { failure ->
                                                    withContext(Dispatchers.Main) {
                                                        error = failure.message ?: "Unable to send the call answer."
                                                    }
                                                }
                                            }
                                        },
                                        onFailure = { failure ->
                                            Handler(Looper.getMainLooper()).post { error = failure }
                                        }
                                    )
                                },
                                onFailure = { failure ->
                                    Handler(Looper.getMainLooper()).post { error = failure }
                                }
                            )
                        }
                        "answer" -> if (!incoming) {
                            rtc.setRemoteAnswer(
                                signal.payload.optString("sdp"),
                                onSet = {
                                    remoteDescriptionSet.set(true)
                                    flushPendingIce()
                                },
                                onFailure = { failure ->
                                    Handler(Looper.getMainLooper()).post { error = failure }
                                }
                            )
                        }
                        "ice" -> {
                            val payload = signal.payload
                            val candidate = IceCandidate(
                                payload.optString("sdpMid").takeUnless { it.isBlank() || it == "null" },
                                payload.optInt("sdpMLineIndex"),
                                payload.optString("candidate")
                            )
                            if (remoteDescriptionSet.get()) {
                                rtc.addRemoteIceCandidate(
                                    candidate.sdpMid,
                                    candidate.sdpMLineIndex,
                                    candidate.sdp
                                )
                            } else {
                                pendingIce.add(candidate)
                            }
                        }
                    }
                }
                delay(650L)
            }
        } catch (failure: Throwable) {
            error = failure.message ?: "The call could not be connected."
            message = "Connection failed"
        } finally {
            rtc.close()
            if (engine === rtc) engine = null
            localVideoTrack = null
            remoteVideoTrack = null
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

    Column(
        modifier = Modifier.fillMaxSize()
            .background(Color(0xFF0D1B35))
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("FREELANCE HUB", color = Color(0xFF8CB5FF), fontSize = 13.sp)
        Spacer(Modifier.height(18.dp))
        Text(participantName.ifBlank { "Freelance Hub member" }, color = Color.White, fontSize = 25.sp)
        Text(if (mediaType == "video") "Video call" else "Audio call", color = Color(0xFFB9C9E4))
        Spacer(Modifier.height(18.dp))

        if (mediaType == "video" && engine != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CallVideoSurface(localVideoTrack, engine, mirror = true, modifier = Modifier.weight(1f).height(190.dp))
                CallVideoSurface(remoteVideoTrack, engine, mirror = false, modifier = Modifier.weight(1f).height(190.dp))
            }
        } else {
            Surface(shape = CircleShape, color = Color(0xFF183A70), modifier = Modifier.size(112.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Text(participantName.firstOrNull()?.uppercase() ?: "F", color = Color.White, fontSize = 40.sp)
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        Text(message, color = Color.White, fontSize = 17.sp)
        Spacer(Modifier.height(8.dp))
        Text(
            "Calls are not recorded. Keep work and payments on Freelance Hub.",
            color = Color(0xFFB9C9E4),
            fontSize = 12.sp
        )
        if (error.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(error, color = Color(0xFFFFB4AB), fontSize = 13.sp)
        }
        Spacer(Modifier.height(26.dp))

        if (session == null && !incoming) {
            Button(
                onClick = { requestCallPermissions("start") },
                enabled = !busy && !contractId.isNullOrBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF246BFD))
            ) { Text(if (busy) "Starting…" else "Start call") }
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
        } else if ((session?.status == "ringing" || session?.status == "accepted")) {
            if (session?.status == "accepted") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        microphoneEnabled = !microphoneEnabled
                        engine?.setMicrophoneEnabled(microphoneEnabled)
                    }) { Text(if (microphoneEnabled) "Mute" else "Unmute") }
                    if (mediaType == "video") {
                        OutlinedButton(onClick = {
                            cameraEnabled = !cameraEnabled
                            engine?.setCameraEnabled(cameraEnabled)
                        }) { Text(if (cameraEnabled) "Camera off" else "Camera on") }
                        OutlinedButton(onClick = { engine?.switchCamera() }) { Text("Flip") }
                    }
                    OutlinedButton(onClick = {
                        speakerEnabled = !speakerEnabled
                        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                        audioManager.isSpeakerphoneOn = speakerEnabled
                    }) { Text(if (speakerEnabled) "Speaker off" else "Speaker on") }
                }
            }
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { endCurrentCall() },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB42318))
            ) { Text(if (session?.status == "ringing") "Cancel call" else "End call") }
        } else if ((session?.status == "ended" || session?.status == "rejected" || session?.status == "missed" || session?.status == "cancelled")) {
            Button(onClick = onClose) { Text("Close") }
        } else if (incoming && session == null) {
            Button(onClick = onClose) { Text("Close") }
        }
    }
}

@Composable
private fun CallVideoSurface(
    track: VideoTrack?,
    engine: WebRtcCallEngine?,
    mirror: Boolean,
    modifier: Modifier = Modifier
) {
    var renderer by remember { mutableStateOf<SurfaceViewRenderer?>(null) }
    AndroidView(
        modifier = modifier.background(Color.Black, RoundedCornerShape(14.dp)),
        factory = { viewContext ->
            SurfaceViewRenderer(viewContext).apply {
                init(requireNotNull(engine).eglBase.eglBaseContext, null)
                setEnableHardwareScaler(true)
                setMirror(mirror)
                renderer = this
            }
        },
        update = { view ->
            if (renderer !== view) renderer = view
        }
    )
    DisposableEffect(renderer) {
        onDispose { renderer?.release() }
    }
    DisposableEffect(track, renderer) {
        val surface = renderer
        if (track != null && surface != null) track.addSink(surface)
        onDispose {
            if (track != null && surface != null) track.removeSink(surface)
        }
    }
}
