
package com.freelancehub.app.data

import com.freelancehub.app.network.SecureApiClient
import com.freelancehub.app.security.MessageValidation
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/** Server-backed messaging and notification source. */
class RemoteCommunicationRepository(
    private val client: SecureApiClient,
    private val accessTokenProvider: () -> String?
) {
    fun listConversations(limit: Int = 50, cursor: String? = null): List<RemoteConversation> {
        require(limit in 1..50)
        val token = requireAccessToken()
        val userId = currentUserId(token)
        val payload = JSONObject().put("p_limit", limit).toString()
            .toByteArray(StandardCharsets.UTF_8)
        val rows = JSONArray(String(
            client.readJsonResponse(
                client.openJsonPost(
                    "/rest/v1/rpc/list_my_conversations",
                    payload,
                    token,
                    SecureApiClient.newIdempotencyKey()
                )
            ),
            StandardCharsets.UTF_8
        ))

        return (0 until rows.length()).map { i ->
            val x = rows.getJSONObject(i)
            RemoteConversation(
                id = x.getString("id"),
                jobId = x.optString("job_id", "").takeUnless { it == "null" }.orEmpty(),
                participantId = x.getString("participant_id"),
                participantName = x.optString("participant_name").takeUnless { it == "null" }.orEmpty(),
                lastMessage = x.optString("last_message").takeUnless { it == "null" }.orEmpty(),
                lastMessageAt = x.optString("last_message_at").takeUnless { it == "null" }
                    ?: x.optString("updated_at", ""),
                unreadCount = x.optInt("unread_count"),
                messageCount = x.optInt("message_count"),
                participantPhotoPath = x.optString("participant_photo_path")
                    .takeUnless { it.isBlank() || it == "null" }
            )
        }
    }

    fun listConversationPreferences(): Map<String, Pair<Boolean, Boolean>> {
        val token = requireAccessToken()
        val rows = JSONArray(String(
            client.readJsonResponse(client.openGet("/rest/v1/rpc/list_my_conversation_preferences", token)),
            StandardCharsets.UTF_8
        ))
        return (0 until rows.length()).associate { index ->
            val row = rows.getJSONObject(index)
            row.getString("conversation_id") to
                (row.optBoolean("is_favorite") to row.optBoolean("manually_unread"))
        }
    }

    fun setConversationPreference(
        conversationId: String,
        isFavorite: Boolean? = null,
        manuallyUnread: Boolean? = null
    ) {
        requireUuid(conversationId)
        require(isFavorite != null || manuallyUnread != null)
        val token = requireAccessToken()
        val payload = JSONObject().put("p_conversation_id", conversationId)
            .put("p_is_favorite", isFavorite?.let { org.json.JSONObject.wrap(it) } ?: JSONObject.NULL)
            .put("p_manually_unread", manuallyUnread?.let { org.json.JSONObject.wrap(it) } ?: JSONObject.NULL)
            .toString().toByteArray(StandardCharsets.UTF_8)
        client.readJsonResponse(client.openJsonPost(
            "/rest/v1/rpc/set_my_conversation_preference", payload, token,
            SecureApiClient.newIdempotencyKey()
        ))
    }

    data class InboxMessageSearchResult(
        val messageId: String,
        val conversationId: String,
        val senderId: String,
        val body: String,
        val createdAt: String,
        val conversation: RemoteConversation
    )

    fun searchInboxMessages(query: String, limit: Int = 100): List<InboxMessageSearchResult> {
        val normalized = query.trim()
        require(normalized.length in 2..100) { "Enter at least 2 characters to search messages." }
        require(limit in 1..100)
        val token = requireAccessToken()
        val payload = JSONObject().put("p_query", normalized).put("p_limit", limit)
            .toString().toByteArray(StandardCharsets.UTF_8)
        val rows = JSONArray(String(
            client.readJsonResponse(client.openJsonPost(
                "/rest/v1/rpc/search_my_inbox_messages", payload, token,
                SecureApiClient.newIdempotencyKey()
            )),
            StandardCharsets.UTF_8
        ))
        val currentUser = currentUserId(token)
        return (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            val clientId = row.getString("client_id")
            val freelancerId = row.getString("freelancer_id")
            val participantId = if (clientId == currentUser) freelancerId else clientId
            val conversationId = row.getString("conversation_id")
            val body = row.optString("body")
            InboxMessageSearchResult(
                messageId = row.getString("message_id"),
                conversationId = conversationId,
                senderId = row.getString("sender_id"),
                body = body,
                createdAt = row.optString("created_at"),
                conversation = RemoteConversation(
                    id = conversationId,
                    jobId = row.optString("job_id").takeUnless { it == "null" }.orEmpty(),
                    participantId = participantId,
                    participantName = row.optString("participant_name").takeUnless { it == "null" }.orEmpty(),
                    lastMessage = body,
                    lastMessageAt = row.optString("created_at"),
                    unreadCount = 0,
                    messageCount = 0,
                    participantPhotoPath = row.optString("participant_photo_path")
                        .takeUnless { it.isBlank() || it == "null" }
                )
            )
        }
    }

    fun listArchivedConversationIds(): Set<String> {
        val token = requireAccessToken()
        val rows = JSONArray(String(
            client.readJsonResponse(client.openGet("/rest/v1/rpc/list_my_archived_conversations", token)),
            StandardCharsets.UTF_8
        ))
        return (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.optString("conversation_id") }
            .filter { it.isNotBlank() }.toSet()
    }

    fun setConversationArchived(conversationId: String, archived: Boolean) {
        requireUuid(conversationId)
        val token = requireAccessToken()
        val payload = JSONObject().put("p_conversation_id", conversationId)
            .put("p_is_archived", archived).toString().toByteArray(StandardCharsets.UTF_8)
        client.readJsonResponse(client.openJsonPost(
            "/rest/v1/rpc/set_my_conversation_archived", payload, token,
            SecureApiClient.newIdempotencyKey()
        ))
    }

    fun startClientConversation(jobId: String): String {
        requireUuid(jobId)
        val token = requireAccessToken()
        val payload = JSONObject().put("p_job_id", jobId)
            .toString().toByteArray(StandardCharsets.UTF_8)
        val response = client.readJsonResponse(
            client.openJsonPost(
                "/rest/v1/rpc/start_client_conversation",
                payload,
                token,
                SecureApiClient.newIdempotencyKey()
            )
        )
        val raw = String(response, StandardCharsets.UTF_8).trim()
        val id = if (raw.startsWith("\"")) raw.trim('"') else runCatching {
            JSONObject(raw).optString("start_client_conversation")
        }.getOrDefault(raw)
        requireUuid(id)
        return id
    }

    fun listMessages(conversationId: String, limit: Int = 50, cursor: String? = null): List<RemoteMessage> {
        requireUuid(conversationId)
        require(limit in 1..50)
        val token = requireAccessToken()
        val basePath = "/rest/v1/messages?select=id,conversation_id,sender_id,body,read_at,created_at,edited_at,deleted_at,reply_to_message_id,message_reactions(emoji,user_id),message_attachments(id,file_name,mime_type,size_bytes,storage_path,created_at)" +
            "&conversation_id=eq.$conversationId&order=created_at.desc,id.desc"
        val newestFirst = mutableListOf<RemoteMessage>()
        var offset = 0
        while (true) {
            val path = "$basePath&limit=$limit&offset=$offset"
            val rows = JSONArray(String(
                client.readJsonResponse(client.openGet(path, token)),
                StandardCharsets.UTF_8
            ))
            for (index in 0 until rows.length()) {
                newestFirst += parseMessage(rows.getJSONObject(index))
            }
            if (rows.length() < limit) break
            offset += rows.length()
        }
        return newestFirst.asReversed()
    }

    /**
     * Fetch only the newest page for live chat refreshes. The UI merges this page
     * with the already-loaded history so older messages remain available without
     * downloading the entire conversation every few seconds.
     */
    fun listLatestMessages(conversationId: String, limit: Int = 50): List<RemoteMessage> {
        requireUuid(conversationId)
        require(limit in 1..50)
        val token = requireAccessToken()
        val path = "/rest/v1/messages?select=id,conversation_id,sender_id,body,read_at,created_at,edited_at,deleted_at,reply_to_message_id,message_reactions(emoji,user_id),message_attachments(id,file_name,mime_type,size_bytes,storage_path,created_at)" +
            "&conversation_id=eq.$conversationId&order=created_at.desc,id.desc&limit=$limit"
        val rows = JSONArray(String(
            client.readJsonResponse(client.openGet(path, token)),
            StandardCharsets.UTF_8
        ))
        return (0 until rows.length()).map { index ->
            parseMessage(rows.getJSONObject(index))
        }.asReversed()
    }

    fun listConversationAttachments(conversationId: String): List<RemoteMessageAttachment> {
        requireUuid(conversationId)
        val token = requireAccessToken()
        val path = "/rest/v1/message_attachments?select=id,file_name,mime_type,size_bytes,storage_path,created_at&conversation_id=eq.$conversationId&order=created_at.desc,id.desc&limit=1000"
        val rows = JSONArray(String(
            client.readJsonResponse(client.openGet(path, token)),
            StandardCharsets.UTF_8
        ))
        return (0 until rows.length()).map { index ->
            val item = rows.getJSONObject(index)
            RemoteMessageAttachment(
                id = item.optString("id", ""),
                fileName = item.optString("file_name", "Attachment"),
                mimeType = item.optString("mime_type", "application/octet-stream"),
                sizeBytes = item.optLong("size_bytes"),
                storagePath = item.optString("storage_path", ""),
                createdAt = item.optString("created_at", "")
            )
        }
    }

    fun sendMessage(conversationId: String, body: String, replyToMessageId: String? = null): RemoteMessage {
        requireUuid(conversationId)
        val token = requireAccessToken()
        val normalized = MessageValidation.normalize(body)
        val validationError = MessageValidation.validate(normalized)
        require(validationError == null) { validationError ?: "Invalid message" }

        val senderId = currentUserId(token)
        val payload = JSONObject()
            .put("conversation_id", conversationId)
            .put("sender_id", senderId)
            .put("body", normalized)
            .apply { if (replyToMessageId != null) { requireUuid(replyToMessageId); put("reply_to_message_id", replyToMessageId) } }
            .toString()
            .toByteArray(StandardCharsets.UTF_8)

        val response = client.readJsonResponse(
            client.openJsonPost(
                "/rest/v1/messages?select=id,conversation_id,sender_id,body,read_at,created_at,edited_at,deleted_at,reply_to_message_id,message_reactions(emoji,user_id),message_attachments(id,file_name,mime_type,size_bytes,storage_path,created_at)",
                payload,
                token,
                SecureApiClient.newIdempotencyKey(),
                preferRepresentation = true
            )
        )
        val rows = JSONArray(String(response, StandardCharsets.UTF_8))
        val saved = rows.optJSONObject(0)
            ?: throw IllegalStateException("The server did not return the saved message.")
        return parseMessage(saved)
    }

    fun editMessage(messageId: String, newBody: String): Boolean {
        requireUuid(messageId)
        val normalized = MessageValidation.normalize(newBody)
        val validationError = MessageValidation.validate(normalized)
        require(validationError == null) { validationError ?: "Invalid message" }
        val token = requireAccessToken()
        val payload = JSONObject().put("body", normalized).toString().toByteArray(StandardCharsets.UTF_8)
        val response = client.readJsonResponse(
            client.openJsonPatch(
                "/rest/v1/messages?id=eq.$messageId",
                payload, token, SecureApiClient.newIdempotencyKey(),
                preferRepresentation = true
            )
        )
        return JSONArray(String(response, StandardCharsets.UTF_8)).length() > 0
    }

    fun sendFileMessage(
        conversationId: String,
        fileName: String,
        mimeType: String,
        bytes: ByteArray
    ): RemoteMessage {
        requireUuid(conversationId)
        require(fileName.isNotBlank() && fileName.length <= 255)
        val token = requireAccessToken()
        val userId = currentUserId(token)
        val safeName = fileName.replace(Regex("[\\r\\n]"), " ").trim().take(255)
        val storagePath = client.uploadMessageAttachment(conversationId, userId, bytes, mimeType, token)
        var sentMessageId: String? = null
        try {
            val message = sendMessage(conversationId, "📎 $safeName")
            sentMessageId = message.id
            val attachmentPayload = JSONObject()
                .put("message_id", message.id)
                .put("conversation_id", conversationId)
                .put("uploaded_by", userId)
                .put("storage_path", storagePath)
                .put("file_name", safeName)
                .put("mime_type", mimeType)
                .put("size_bytes", bytes.size)
                .toString().toByteArray(StandardCharsets.UTF_8)
            client.readJsonResponse(
                client.openJsonPost(
                    "/rest/v1/message_attachments",
                    attachmentPayload, token, SecureApiClient.newIdempotencyKey(),
                    preferMinimal = true
                ),
                allowEmptySuccess = true
            )
            return message.copy(attachments = listOf(RemoteMessageAttachment(
                id = "", fileName = safeName, mimeType = mimeType,
                sizeBytes = bytes.size.toLong(), storagePath = storagePath, createdAt = ""
            )))
        } catch (failure: Throwable) {
            runCatching { client.deleteMessageAttachment(storagePath, token) }
            sentMessageId?.let { runCatching { deleteMessage(it) } }
            throw failure
        }
    }

    fun downloadMessageAttachment(storagePath: String): ByteArray {
        val token = requireAccessToken()
        return client.downloadMessageAttachment(storagePath, token)
    }

    /**
     * Finds an existing conversation with a specific participant. This does not create
     * a conversation; only the Client's job-scoped RPC may do that.
     */
    fun findConversationWith(participantId: String): RemoteConversation? {
        requireUuid(participantId)
        return listConversations(50).firstOrNull { it.participantId == participantId }
    }

    /**
     * For a Freelancer, the other participant is the Client. A reply is allowed only
     * after the Client's first message is present in the existing conversation.
     */
    fun hasClientSentFirstMessage(conversationId: String, clientId: String): Boolean {
        requireUuid(conversationId)
        requireUuid(clientId)
        val token = requireAccessToken()
        val path = "/rest/v1/messages?select=id,sender_id&conversation_id=eq.$conversationId&order=created_at.asc,id.asc&limit=1"
        val rows = JSONArray(String(
            client.readJsonResponse(client.openGet(path, token)),
            StandardCharsets.UTF_8
        ))
        val first = rows.optJSONObject(0) ?: return false
        return first.optString("sender_id") == clientId
    }

    /**
     * Returns an existing conversation only when the Client is its first sender.
     * This is a read-only gate for Freelancer reply navigation; it never creates
     * a conversation or bypasses the server-side message trigger.
     */
    fun findReplyableConversationWith(clientId: String): RemoteConversation? {
        requireUuid(clientId)
        val conversation = findConversationWith(clientId) ?: return null
        return conversation.takeIf {
            hasClientSentFirstMessage(it.id, clientId)
        }
    }

    data class UserBlockStatus(val iBlockedThem: Boolean, val theyBlockedMe: Boolean)

    fun getUserBlockStatus(otherUserId: String): UserBlockStatus {
        requireUuid(otherUserId)
        val token = requireAccessToken()
        val payload = JSONObject().put("p_other_user_id", otherUserId)
            .toString().toByteArray(StandardCharsets.UTF_8)
        val bytes = client.readJsonResponse(client.openJsonPost(
            "/rest/v1/rpc/get_user_block_status", payload, token,
            SecureApiClient.newIdempotencyKey()
        ))
        val rows = JSONArray(String(bytes, StandardCharsets.UTF_8))
        val row = rows.optJSONObject(0) ?: throw IllegalStateException("Unable to read block status.")
        return UserBlockStatus(
            iBlockedThem = row.optBoolean("i_blocked_them"),
            theyBlockedMe = row.optBoolean("they_blocked_me")
        )
    }

    fun blockUser(otherUserId: String) {
        requireUuid(otherUserId)
        val token = requireAccessToken()
        val payload = JSONObject().put("p_other_user_id", otherUserId)
            .toString().toByteArray(StandardCharsets.UTF_8)
        client.readJsonResponse(client.openJsonPost(
            "/rest/v1/rpc/block_user", payload, token,
            SecureApiClient.newIdempotencyKey()
        ))
    }

    fun unblockUser(otherUserId: String) {
        requireUuid(otherUserId)
        val token = requireAccessToken()
        val payload = JSONObject().put("p_other_user_id", otherUserId)
            .toString().toByteArray(StandardCharsets.UTF_8)
        client.readJsonResponse(client.openJsonPost(
            "/rest/v1/rpc/unblock_user", payload, token,
            SecureApiClient.newIdempotencyKey()
        ))
    }

    fun deleteMessage(messageId: String): Boolean {
        requireUuid(messageId)
        val token = requireAccessToken()
        val payload = JSONObject().put("deleted_at", java.time.Instant.now().toString())
            .toString().toByteArray(StandardCharsets.UTF_8)
        client.readJsonResponse(client.openJsonPatch(
            "/rest/v1/messages?id=eq.$messageId",
            payload, token, SecureApiClient.newIdempotencyKey()
        ))
        return true
    }

    fun setMessageReaction(messageId: String, emoji: String): Boolean {
        requireUuid(messageId)
        require(emoji in listOf("👍", "❤️", "😂", "😮", "😢", "🙏", "🔥", "🎉", "👏", "🥰", "💯", "🤔"))
        val token = requireAccessToken()
        val userId = currentUserId(token)
        client.readJsonResponse(
            client.openDelete(
                "/rest/v1/message_reactions?message_id=eq.$messageId&user_id=eq.$userId", token
            ),
            allowEmptySuccess = true
        )
        val payload = JSONObject().put("message_id", messageId)
            .put("user_id", userId).put("emoji", emoji)
            .toString().toByteArray(StandardCharsets.UTF_8)
        client.readJsonResponse(
            client.openJsonPost(
                "/rest/v1/message_reactions",
                payload, token, SecureApiClient.newIdempotencyKey(),
                preferMinimal = true
            ),
            allowEmptySuccess = true
        )
        return true
    }

    // Mark all incoming messages in an opened conversation as read via a server-side,
    // auth.uid()-scoped RPC. The client cannot mark another user's messages as read.
    fun markConversationMessagesRead(conversationId: String): Boolean {
        requireUuid(conversationId)
        val token = requireAccessToken()
        val payload = JSONObject().put("p_conversation_id", conversationId)
            .toString().toByteArray(StandardCharsets.UTF_8)
        client.readJsonResponse(
            client.openJsonPost(
                "/rest/v1/rpc/mark_conversation_messages_read",
                payload, token, SecureApiClient.newIdempotencyKey(),
                preferMinimal = true
            ),
            allowEmptySuccess = true
        )
        return true
    }

    fun listNotifications(limit: Int = 50, cursor: String? = null): List<RemoteNotification> {
        require(limit in 1..50)
        val token = requireAccessToken()
        val path = "/rest/v1/notifications?select=id,title,body,created_at,is_read,read_at,notification_type,target_type,target_id,actor_id" +
            "&order=created_at.desc&limit=$limit"
        val rows = JSONArray(String(
            client.readJsonResponse(client.openGet(path, token)),
            StandardCharsets.UTF_8
        ))

        return (0 until rows.length()).map { i ->
            val x = rows.getJSONObject(i)
            RemoteNotification(
                id = x.getString("id"),
                title = x.optString("title", ""),
                message = x.optString("body", ""),
                createdAt = x.optString("created_at", ""),
                read = x.optBoolean("is_read", false),
                notificationType = x.optString("notification_type", ""),
                targetType = x.optString("target_type", ""),
                targetId = x.optString("target_id", "").takeIf { it.isNotBlank() && it != "null" },
                actorId = x.optString("actor_id", "").takeIf { it.isNotBlank() && it != "null" }
            )
        }
    }

    fun markNotificationRead(notificationId: String): Boolean {
        requireUuid(notificationId)
        val token = requireAccessToken()
        val payload = JSONObject()
            .put("is_read", true)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)

        client.readJsonResponse(
            client.openJsonPatch(
                "/rest/v1/notifications?id=eq.$notificationId",
                payload,
                token,
                SecureApiClient.newIdempotencyKey()
            )
        )
        return true
    }

    fun deleteNotification(notificationId: String): Boolean {
        requireUuid(notificationId)
        val token = requireAccessToken()
        client.readJsonResponse(
            client.openDelete("/rest/v1/notifications?id=eq.$notificationId", token)
        )
        return true
    }

    private fun currentUserId(token: String): String {
        val user = JSONObject(String(
            client.readJsonResponse(client.openGet("/auth/v1/user", token)),
            StandardCharsets.UTF_8
        ))
        val id = user.optString("id")
        requireUuid(id)
        return id
    }

    private fun requireAccessToken(): String =
        accessTokenProvider()?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Please sign in again to use Messages")

    private fun parseMessage(x: JSONObject) = RemoteMessage(
        id = x.getString("id"),
        conversationId = x.getString("conversation_id"),
        senderId = x.getString("sender_id"),
        senderName = "",
        body = x.optString("body", ""),
        createdAt = x.optString("created_at", ""),
        editedAt = x.optString("edited_at", "").takeIf { it.isNotBlank() && it != "null" },
        read = !x.isNull("read_at"),
        deleted = !x.isNull("deleted_at"),
        replyToMessageId = x.optString("reply_to_message_id", "").takeIf { it.isNotBlank() && it != "null" },
        reactions = buildList {
            val a = x.optJSONArray("message_reactions") ?: JSONArray()
            for (i in 0 until a.length()) add(a.getJSONObject(i).optString("emoji"))
        }.filter { it.isNotBlank() }.groupingBy { it }.eachCount(),
        attachments = buildList {
            val a = x.optJSONArray("message_attachments") ?: JSONArray()
            for (i in 0 until a.length()) {
                val item = a.getJSONObject(i)
                add(RemoteMessageAttachment(
                    id = item.optString("id", ""),
                    fileName = item.optString("file_name", "Attachment"),
                    mimeType = item.optString("mime_type", "application/octet-stream"),
                    sizeBytes = item.optLong("size_bytes"),
                    storagePath = item.optString("storage_path", ""),
                    createdAt = item.optString("created_at", "")
                ))
            }
        }
    )

    private fun requireUuid(value: String) {
        require(value.matches(
            Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
        )) { "Invalid resource id" }
    }
}

data class RemoteConversation(
    val id: String,
    val jobId: String,
    val participantId: String,
    val participantName: String,
    val lastMessage: String,
    val lastMessageAt: String,
    val unreadCount: Int,
    val messageCount: Int = 0,
    val participantPhotoPath: String? = null
)

data class RemoteMessage(
    val id: String,
    val conversationId: String,
    val senderId: String,
    val senderName: String,
    val body: String,
    val createdAt: String,
    val read: Boolean,
    val deleted: Boolean = false,
    val replyToMessageId: String? = null,
    val reactions: Map<String, Int> = emptyMap(),
    val editedAt: String? = null,
    val attachments: List<RemoteMessageAttachment> = emptyList()
)

data class RemoteMessageAttachment(
    val id: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val storagePath: String,
    val createdAt: String
)

data class RemoteNotification(
    val id: String,
    val title: String,
    val message: String,
    val createdAt: String,
    val read: Boolean,
    val notificationType: String = "",
    val targetType: String = "",
    val targetId: String? = null,
    val actorId: String? = null
)
