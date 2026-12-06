package com.freelancehub.app.data

import com.freelancehub.app.network.SecureApiClient
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/** Authenticated RPC client for user-submitted complaints and warning appeals. */
class RemoteProtectionRepository(
    private val client: SecureApiClient,
    private val accessTokenProvider: () -> String?
) {
    fun submitReport(
        reportedUserId: String,
        category: String,
        description: String,
        jobId: String? = null
    ): String {
        requireUuid(reportedUserId)
        require(category in CATEGORIES) { "Choose a valid complaint category." }
        val normalized = description.trim()
        require(normalized.length in 20..5000) {
            "Please describe the concern in 20 to 5000 characters."
        }
        jobId?.takeIf { it.isNotBlank() }?.let(::requireUuid)

        val payload = JSONObject()
            .put("p_reported_user_id", reportedUserId)
            .put("p_category", category)
            .put("p_description", normalized)
            .put("p_job_id", jobId?.takeIf { it.isNotBlank() })
            .put("p_contract_id", JSONObject.NULL)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)

        val response = client.readJsonResponse(
            client.openJsonPost(
                "/rest/v1/rpc/submit_protection_report",
                payload,
                requireAccessToken(),
                SecureApiClient.newIdempotencyKey()
            )
        )
        return parseUuidScalar(response, "The server did not confirm the complaint.")
    }

    fun submitAppeal(enforcementId: String, reason: String): String {
        requireUuid(enforcementId)
        val normalized = reason.trim()
        require(normalized.length in 20..3000) {
            "Please explain your appeal in 20 to 3000 characters."
        }
        val payload = JSONObject()
            .put("p_enforcement_id", enforcementId)
            .put("p_appeal_reason", normalized)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)

        val response = client.readJsonResponse(
            client.openJsonPost(
                "/rest/v1/rpc/submit_protection_appeal",
                payload,
                requireAccessToken(),
                SecureApiClient.newIdempotencyKey()
            )
        )
        return parseUuidScalar(response, "The server did not confirm the appeal.")
    }

    private fun requireAccessToken(): String =
        accessTokenProvider()?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Please sign in again.")

    private fun parseUuidScalar(bytes: ByteArray, message: String): String {
        val raw = String(bytes, StandardCharsets.UTF_8).trim()
        val value = runCatching {
            if (raw.startsWith("\"") && raw.endsWith("\"")) {
                org.json.JSONTokener(raw).nextValue() as String
            } else raw
        }.getOrDefault(raw)
        require(value.matches(
            Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
        )) { message }
        return value
    }

    private fun requireUuid(value: String) {
        require(value.matches(
            Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
        )) { "Invalid account or record id." }
    }

    companion object {
        val CATEGORIES = setOf(
            "fraud", "harassment", "spam", "non_delivery",
            "misrepresentation", "policy_violation", "other"
        )
    }
}
