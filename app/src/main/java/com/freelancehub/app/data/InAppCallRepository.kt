package com.freelancehub.app.data

import com.freelancehub.app.network.SecureApiClient
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/**
 * Authenticated call-session and transient WebRTC signaling transport.
 * Authorization is enforced by server RPCs; client checks are only input validation.
 * This class does not capture, store, or record microphone/camera media.
 */
class InAppCallRepository(
    private val client: SecureApiClient,
    private val accessTokenProvider: () -> String?
) {
    data class CallSession(
        val id: String,
        val contractId: String,
        val callerId: String,
        val recipientId: String,
        val mediaType: String,
        val status: String,
        val expiresAt: String,
        val createdAt: String,
        val acceptedAt: String?,
        val endedAt: String?
    )

    data class Signal(
        val id: String,
        val callId: String,
        val senderId: String,
        val kind: String,
        val payload: JSONObject,
        val createdAt: String
    )

    /** Expires stale invitations on the server and lists only calls addressed to this user. */
    fun listIncomingCalls(userId: String): List<CallSession> {
        requireUuid(userId)
        val rows = rpcRaw("list_my_incoming_calls", JSONObject()) as? JSONArray ?: JSONArray()
        return (0 until rows.length()).map { parseSession(rows.getJSONObject(it)) }
    }

    /** Lists recent calls visible to the signed-in participant (RLS remains authoritative). */
    fun listCallHistory(userId: String, limit: Int = 50): List<CallSession> {
        requireUuid(userId)
        require(limit in 1..100) { "Invalid call history limit." }
        val token = accessToken()
        val encodedFilter = java.net.URLEncoder.encode(
            "(caller_id.eq.$userId,recipient_id.eq.$userId)",
            StandardCharsets.UTF_8.name()
        )
        val path = "/rest/v1/call_sessions?select=$SESSION_COLUMNS&or=$encodedFilter&order=created_at.desc&limit=$limit"
        val rows = JSONArray(String(
            client.readJsonResponse(client.openGet(path, token)),
            StandardCharsets.UTF_8
        ))
        return (0 until rows.length()).map { parseSession(rows.getJSONObject(it)) }
    }

    /** Reads a session only when the authenticated user is one of its participants. */
    fun getCall(callId: String): CallSession? {
        requireUuid(callId)
        val token = accessToken()
        val path = "/rest/v1/call_sessions?select=$SESSION_COLUMNS&id=eq.$callId&limit=1"
        val rows = JSONArray(String(
            client.readJsonResponse(client.openGet(path, token)),
            StandardCharsets.UTF_8
        ))
        return if (rows.length() == 0) null else parseSession(rows.getJSONObject(0))
    }

    fun startCall(contractId: String, mediaType: String): CallSession {
        requireUuid(contractId)
        require(mediaType == "audio" || mediaType == "video") { "Choose audio or video." }
        val result = rpc("start_in_app_call", JSONObject()
            .put("p_contract_id", contractId)
            .put("p_media_type", mediaType))
        return parseSession(result)
    }

    fun respondToCall(callId: String, response: String): CallSession {
        requireUuid(callId)
        require(response == "accept" || response == "reject") { "Invalid call response." }
        return parseSession(rpc("respond_to_in_app_call", JSONObject()
            .put("p_call_id", callId)
            .put("p_response", response)))
    }

    fun endCall(callId: String): CallSession {
        requireUuid(callId)
        return parseSession(rpc("end_in_app_call", JSONObject().put("p_call_id", callId)))
    }

    /** Refreshes the server-side liveness timestamp for an accepted participant call. */
    fun touchCall(callId: String) {
        requireUuid(callId)
        rpcRaw("touch_in_app_call", JSONObject().put("p_call_id", callId))
    }

    /** Marks the matching incoming-call notification read for the authenticated recipient. */
    fun markCallNotificationRead(callId: String) {
        requireUuid(callId)
        rpcRaw("mark_call_notification_read", JSONObject().put("p_call_id", callId))
    }

    /** Fetches short-lived provider ICE credentials through the authenticated Edge Function. */
    fun getIceServers(callId: String): JSONArray {
        requireUuid(callId)
        val token = accessToken()
        val body = JSONObject().put("call_id", callId).toString()
            .toByteArray(StandardCharsets.UTF_8)
        val response = client.readJsonResponse(client.openJsonPost(
            "/functions/v1/get-call-ice-servers",
            body,
            token,
            SecureApiClient.newIdempotencyKey()
        ))
        val result = JSONObject(String(response, StandardCharsets.UTF_8))
        val servers = result.optJSONArray("iceServers")
            ?: throw IllegalStateException("TURN relay credentials are unavailable.")
        require(servers.length() in 1..20) { "TURN relay credentials are invalid." }
        return servers
    }

    /** Sends only SDP/ICE signaling JSON, never audio or video bytes. */
    fun sendSignal(callId: String, kind: String, payload: JSONObject): String {
        requireUuid(callId)
        require(kind in setOf("offer", "answer", "ice")) { "Invalid signaling type." }
        require(payload.toString().toByteArray(StandardCharsets.UTF_8).size <= MAX_SIGNAL_BYTES) {
            "Call signaling payload exceeds 16 KB."
        }
        val raw = rpcRaw("send_in_app_call_signal", JSONObject()
            .put("p_call_id", callId)
            .put("p_signal_kind", kind)
            .put("p_payload", payload))
        val id = when {
            raw is JSONArray -> raw.optString(0)
            raw is JSONObject -> raw.optString("send_in_app_call_signal")
            else -> raw.toString().trim().trim('"')
        }
        requireUuid(id)
        return id
    }

    /** Atomically consumes signaling addressed to the authenticated caller. */
    fun receiveSignals(callId: String): List<Signal> {
        requireUuid(callId)
        val rows = rpcRaw("receive_in_app_call_signals", JSONObject().put("p_call_id", callId))
        val array = when (rows) {
            is JSONArray -> rows
            is JSONObject -> JSONArray().put(rows)
            else -> JSONArray()
        }
        return (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            Signal(
                id = item.getString("id"),
                callId = item.getString("call_id"),
                senderId = item.getString("sender_id"),
                kind = item.getString("signal_kind"),
                payload = item.optJSONObject("payload") ?: JSONObject(),
                createdAt = item.optString("created_at")
            )
        }
    }

    private fun accessToken(): String = accessTokenProvider()?.takeIf { it.isNotBlank() }
        ?: throw IllegalStateException("Sign in again to use in-app calling.")

    private fun rpc(name: String, payload: JSONObject): JSONObject {
        val raw = rpcRaw(name, payload)
        return when (raw) {
            is JSONObject -> raw
            is JSONArray -> raw.optJSONObject(0)
                ?: throw IllegalStateException("The server returned no call session.")
            else -> runCatching { JSONObject(raw.toString()) }
                .getOrElse { throw IllegalStateException("The server returned an invalid call response.") }
        }
    }

    private fun rpcRaw(name: String, payload: JSONObject): Any {
        val token = accessToken()
        val body = payload.toString().toByteArray(StandardCharsets.UTF_8)
        val response = client.readJsonResponse(client.openJsonPost(
            "/rest/v1/rpc/$name",
            body,
            token,
            SecureApiClient.newIdempotencyKey()
        ))
        val text = String(response, StandardCharsets.UTF_8).trim()
        if (text.isEmpty()) return JSONObject()
        return when (text.first()) {
            '{' -> JSONObject(text)
            '[' -> JSONArray(text)
            '"' -> text.trim('"')
            else -> text
        }
    }

    private fun parseSession(row: JSONObject): CallSession = CallSession(
        id = row.getString("id"),
        contractId = row.getString("contract_id"),
        callerId = row.getString("caller_id"),
        recipientId = row.getString("recipient_id"),
        mediaType = row.getString("media_type"),
        status = row.getString("status"),
        expiresAt = row.optString("expires_at"),
        createdAt = row.optString("created_at"),
        acceptedAt = row.optString("accepted_at").takeUnless { it.isBlank() || it == "null" },
        endedAt = row.optString("ended_at").takeUnless { it.isBlank() || it == "null" }
    )

    private fun requireUuid(value: String) {
        require(value.matches(UUID_PATTERN)) { "Invalid call identifier." }
    }

    companion object {
        private const val SESSION_COLUMNS = "id,contract_id,caller_id,recipient_id,media_type,status,expires_at,created_at,accepted_at,ended_at"
        private const val MAX_SIGNAL_BYTES = 16 * 1024
        private val UUID_PATTERN = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$")
    }
}
