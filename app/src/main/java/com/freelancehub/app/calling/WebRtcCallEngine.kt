package com.freelancehub.app.calling

import android.content.Context
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack

/**
 * WebRTC media engine for an already-authorized in-app call.
 *
 * Signaling and call authorization stay in InAppCallRepository. This class
 * handles live encrypted WebRTC media only; it has no recording or file-write path.
 * STUN-only is a best-effort connectivity configuration, not a production TURN substitute.
 */
class WebRtcCallEngine(
    context: Context,
    private val onLocalIceCandidate: (IceCandidate) -> Unit,
    private val onRemoteVideoTrack: (VideoTrack) -> Unit,
    private val onIceStateChanged: (PeerConnection.IceConnectionState) -> Unit
) : AutoCloseable {
    private val appContext = context.applicationContext
    val eglBase: EglBase = EglBase.create()

    private val factory: PeerConnectionFactory
    private var peerConnection: PeerConnection? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var videoSource: VideoSource? = null
    private var videoCapturer: VideoCapturer? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    var localVideoTrack: VideoTrack? = null
        private set
    private var closed = false

    init {
        initializeWebRtc(appContext)
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(
                DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true)
            )
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
    }

    fun createPeerConnection(): Boolean {
        if (peerConnection != null) return true
        val iceServers = listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
        )
        val configuration = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        peerConnection = factory.createPeerConnection(configuration, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                onIceStateChanged(state)
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
            override fun onIceCandidate(candidate: IceCandidate) {
                onLocalIceCandidate(candidate)
            }
            override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) = Unit
            override fun onAddStream(stream: org.webrtc.MediaStream) {
                stream.videoTracks.firstOrNull()?.let(onRemoteVideoTrack)
            }
            override fun onRemoveStream(stream: org.webrtc.MediaStream) = Unit
            override fun onDataChannel(channel: org.webrtc.DataChannel) = Unit
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver, mediaStreams: Array<org.webrtc.MediaStream>) {
                (receiver.track() as? VideoTrack)?.let(onRemoteVideoTrack)
            }
            override fun onTrack(transceiver: org.webrtc.RtpTransceiver) {
                (transceiver.receiver.track() as? VideoTrack)?.let(onRemoteVideoTrack)
            }
        })
        return peerConnection != null
    }

    fun startLocalMedia(videoEnabled: Boolean) {
        val connection = peerConnection ?: error("Create the call connection first.")
        if (audioTrack == null) {
            audioSource = factory.createAudioSource(MediaConstraints())
            audioTrack = factory.createAudioTrack("freelance-hub-audio", requireNotNull(audioSource))
                .apply { setEnabled(true) }
            connection.addTrack(requireNotNull(audioTrack), listOf(STREAM_ID))
        }
        if (videoEnabled && localVideoTrack == null) {
            val enumerator = Camera2Enumerator(appContext)
            val cameraName = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
                ?: enumerator.deviceNames.firstOrNull()
                ?: error("No camera is available on this device.")
            videoCapturer = enumerator.createCapturer(cameraName, null)
                ?: error("Unable to open the device camera.")
            videoSource = factory.createVideoSource(false)
            surfaceTextureHelper = SurfaceTextureHelper.create(
                "FreelanceHubCallCapture",
                eglBase.eglBaseContext
            )
            requireNotNull(videoCapturer).initialize(
                requireNotNull(surfaceTextureHelper),
                appContext,
                requireNotNull(videoSource).capturerObserver
            )
            requireNotNull(videoCapturer).startCapture(640, 480, 24)
            localVideoTrack = factory.createVideoTrack(
                "freelance-hub-video",
                requireNotNull(videoSource)
            ).apply { setEnabled(true) }
            connection.addTrack(requireNotNull(localVideoTrack), listOf(STREAM_ID))
        }
    }

    fun createOffer(onCreated: (String) -> Unit, onFailure: (String) -> Unit) {
        val connection = peerConnection ?: error("Call connection is not ready.")
        connection.createOffer(sdpObserver(
            onCreated = { description ->
                connection.setLocalDescription(sdpObserver(
                    onSet = { onCreated(description.description) },
                    onFailure = onFailure
                ), description)
            },
            onFailure = onFailure
        ), MediaConstraints())
    }

    fun createAnswer(onCreated: (String) -> Unit, onFailure: (String) -> Unit) {
        val connection = peerConnection ?: error("Call connection is not ready.")
        connection.createAnswer(sdpObserver(
            onCreated = { description ->
                connection.setLocalDescription(sdpObserver(
                    onSet = { onCreated(description.description) },
                    onFailure = onFailure
                ), description)
            },
            onFailure = onFailure
        ), MediaConstraints())
    }

    fun setRemoteOffer(sdp: String, onSet: () -> Unit, onFailure: (String) -> Unit) {
        setRemoteDescription(SessionDescription.Type.OFFER, sdp, onSet, onFailure)
    }

    fun setRemoteAnswer(sdp: String, onSet: () -> Unit, onFailure: (String) -> Unit) {
        setRemoteDescription(SessionDescription.Type.ANSWER, sdp, onSet, onFailure)
    }

    private fun setRemoteDescription(
        type: SessionDescription.Type,
        sdp: String,
        onSet: () -> Unit,
        onFailure: (String) -> Unit
    ) {
        val connection = peerConnection ?: error("Call connection is not ready.")
        connection.setRemoteDescription(
            sdpObserver(onSet = onSet, onFailure = onFailure),
            SessionDescription(type, sdp)
        )
    }

    fun addRemoteIceCandidate(sdpMid: String?, sdpMLineIndex: Int, candidate: String): Boolean {
        val connection = peerConnection ?: return false
        return connection.addIceCandidate(IceCandidate(sdpMid, sdpMLineIndex, candidate))
    }

    fun setMicrophoneEnabled(enabled: Boolean) {
        audioTrack?.setEnabled(enabled)
    }

    fun setCameraEnabled(enabled: Boolean) {
        localVideoTrack?.setEnabled(enabled)
    }

    fun switchCamera() {
        (videoCapturer as? CameraVideoCapturer)?.switchCamera(null)
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { videoCapturer?.stopCapture() }
        runCatching { videoCapturer?.dispose() }
        videoCapturer = null
        localVideoTrack?.dispose()
        localVideoTrack = null
        videoSource?.dispose()
        videoSource = null
        surfaceTextureHelper?.dispose()
        surfaceTextureHelper = null
        audioTrack?.dispose()
        audioTrack = null
        audioSource?.dispose()
        audioSource = null
        peerConnection?.close()
        peerConnection?.dispose()
        peerConnection = null
        factory.dispose()
        eglBase.release()
    }

    private fun sdpObserver(
        onCreated: (SessionDescription) -> Unit = {},
        onSet: () -> Unit = {},
        onFailure: (String) -> Unit
    ) = object : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = onCreated(description)
        override fun onSetSuccess() = onSet()
        override fun onCreateFailure(error: String) = onFailure(error)
        override fun onSetFailure(error: String) = onFailure(error)
    }

    companion object {
        private const val STREAM_ID = "freelance-hub-call"

        @Volatile
        private var initialized = false

        @Synchronized
        private fun initializeWebRtc(context: Context) {
            if (initialized) return
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context)
                    .createInitializationOptions()
            )
            initialized = true
        }
    }
}
