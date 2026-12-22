package com.freelancehub.app.data

import com.freelancehub.app.network.SecureApiClient
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets

data class RemoteUserPresence(
    val isOnline: Boolean,
    val lastSeenAt: String?,
    val serverNowAt: String?,
    val receivedElapsedRealtimeMs: Long
)

/** Authenticated presence API. Raw presence rows are never exposed to the client. */
class RemotePresenceRepository(
    private val client: SecureApiClient,
    private val accessTokenProvider: () -> String?
) {
    fun heartbeat(): Boolean = callBooleanRpc("heartbeat_presence")

    fun markOffline(): Boolean = callBooleanRpc("mark_presence_offline")

    fun getConversationPresence(conversationId: String): RemoteUserPresence {
        requireUuid(conversationId)
        val token = requireAccessToken()
        val payload = JSONObject().put("p_conversation_id", conversationId)
            .toString().toByteArray(StandardCharsets.UTF_8)
        val bytes = client.readJsonResponse(
            client.openJsonPost(
                "/rest/v1/rpc/get_conversation_presence_v2",
                payload,
                token,
                SecureApiClient.newIdempotencyKey()
            )
        )
        val responseText = String(bytes, StandardCharsets.UTF_8).trim()
        val row = runCatching {
            when {
                responseText.startsWith("[") -> JSONArray(responseText).optJSONObject(0)
                responseText.startsWith("{") -> JSONObject(responseText)
                else -> null
            }
        }.onFailure {
            android.util.Log.w("FreelanceHubPresence", "Presence RPC returned invalid JSON", it)
        }.getOrNull()
        if (row == null) {
            android.util.Log.w(
                "FreelanceHubPresence",
                "Presence RPC returned no row; responseType=${responseText.take(1)}"
            )
            return RemoteUserPresence(
                isOnline = false,
                lastSeenAt = null,
                serverNowAt = null,
                receivedElapsedRealtimeMs = android.os.SystemClock.elapsedRealtime()
            )
        }
        val lastSeen = row.optString("last_seen_at").takeUnless { it.isBlank() || it == "null" }
        val serverNow = row.optString("server_now").takeUnless { it.isBlank() || it == "null" }
        if (lastSeen != null && serverNow == null) {
            android.util.Log.w(
                "FreelanceHubPresence",
                "Presence RPC row is missing server_now; keys=${row.keys().asSequence().toList()}"
            )
        }
        return RemoteUserPresence(
            isOnline = row.optBoolean("is_online", false),
            lastSeenAt = lastSeen,
            serverNowAt = serverNow,
            receivedElapsedRealtimeMs = android.os.SystemClock.elapsedRealtime()
        )
    }

    private fun callBooleanRpc(functionName: String): Boolean {
        val token = requireAccessToken()
        val bytes = client.readJsonResponse(
            client.openJsonPost(
                "/rest/v1/rpc/$functionName",
                "{}".toByteArray(StandardCharsets.UTF_8),
                token,
                SecureApiClient.newIdempotencyKey()
            )
        )
        return String(bytes, StandardCharsets.UTF_8).trim().equals("true", ignoreCase = true)
    }

    private fun requireAccessToken(): String =
        accessTokenProvider()?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Please sign in again to use online status")

    private fun requireUuid(value: String) {
        require(value.matches(
            Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
        )) { "Invalid conversation id" }
    }
}
