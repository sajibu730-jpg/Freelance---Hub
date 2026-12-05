package com.freelancehub.app.auth

import android.content.Context
import com.freelancehub.app.data.BackendConfig
import com.freelancehub.app.data.RuntimeBackendConfig
import com.freelancehub.app.data.UserRole
import com.freelancehub.app.security.TokenStore
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

class AuthService(context: Context) {

    private val config: BackendConfig = RuntimeBackendConfig.current()
    private val tokenStore = TokenStore(context.applicationContext)
    private val executor = Executors.newSingleThreadExecutor()
    private val activityExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var pendingSignupSession: AuthSession? = null

    fun isConfigured(): Boolean =
        config.isConfigured() && config.anonKey.isNotBlank()

    fun authenticate(
        signup: Boolean,
        name: String,
        email: String,
        password: String,
        role: UserRole,
        callback: (Result<AuthSession>) -> Unit
    ) {
        executor.execute {
            val result = runCatching {
                require(isConfigured()) {
                    "Supabase configuration is incomplete. Check the project URL and anon key."
                }
                require(email.trim().isNotBlank()) { "Enter your email address." }
                require(password.isNotBlank()) { "Enter your password." }

                val payload = JSONObject().apply {
                    put("email", email.trim())
                    put("password", password)
                    if (signup) {
                        put(
                            "data",
                            JSONObject().apply {
                                put("display_name", name.trim())
                                put("role", role.name)
                            }
                        )
                    }
                }

                val path = if (signup) {
                    "/auth/v1/signup"
                } else {
                    "/auth/v1/token?grant_type=password"
                }

                val json = request("POST", path, payload.toString())
                val access = json.optString("access_token")
                val refresh = json.optString("refresh_token")

                if (access.isBlank() || refresh.isBlank()) {
                    error(
                        if (signup) {
                            "Account created. Check your email to confirm it, then sign in."
                        } else {
                            "Supabase did not return a valid session."
                        }
                    )
                }

                val user = json.optJSONObject("user")
                    ?: error("Supabase response did not contain a user.")

                val session = makeSession(
                    access = access,
                    refresh = refresh,
                    user = user,
                    defaultRole = role
                )

                tokenStore.saveSession(session.accessToken, session.refreshToken)
                recordPlatformActivity(session.accessToken, "login")
                session
            }

            callback(result)
        }
    }

    /**
     * Signup is deliberately split into account creation, email OTP verification,
     * mobile OTP verification, and profile persistence. Unverified users never
     * receive a saved app session.
     */
    fun createSignupAccount(
        name: String,
        email: String,
        password: String,
        role: UserRole,
        callback: (Result<String>) -> Unit
    ) {
        executor.execute {
            callback(runCatching {
                require(isConfigured()) { "Supabase configuration is incomplete." }
                require(name.trim().length in 2..80) { "Enter your full name." }
                require(email.trim().matches(Regex("""^[^\s@]+@[^\s@]+\.[^\s@]+$"""))) {
                    "Enter a valid email address."
                }
                require(password.length >= 8) { "Use at least 8 characters for your password." }
                val signupPayload = JSONObject().put("email", email.trim())
                    .put("password", password)
                    .put("data", JSONObject()
                        .put("display_name", name.trim())
                        .put("role", role.name))
                    .toString()
                val response = try {
                    request("POST", "/auth/v1/signup", signupPayload)
                } catch (signupError: Exception) {
                    val message = signupError.message.orEmpty()
                    val alreadyRegistered = message.contains("already registered", true) ||
                        message.contains("already exists", true) ||
                        message.contains("email_exists", true) ||
                        message.contains("user_already_exists", true)
                    if (alreadyRegistered) {
                        error("এই ইমেইল ঠিকানাটি আগে ব্যবহার করা হয়েছে। নতুন অ্যাকাউন্ট খুলতে অন্য ইমেইল ব্যবহার করুন।")
                    }
                    throw signupError
                }
                val user = response.optJSONObject("user") ?: response
                val userId = user.optString("id")
                require(userId.isNotBlank()) {
                    "Supabase did not create an account. Check the email address and try again."
                }
                userId
            })
        }
    }

    /** Confirms the Supabase signup email OTP and only then saves the session. */
    fun verifySignupEmail(email: String, otp: String, callback: (Result<AuthSession>) -> Unit) {
        executor.execute {
            callback(runCatching {
                val target = email.trim()
                require(target.matches(Regex("""^[^\s@]+@[^\s@]+\.[^\s@]+$"""))) {
                    "Enter the email used during signup."
                }
                require(otp.trim().matches(Regex("^[0-9]{8}$"))) {
                    "Enter the 8-digit email verification code."
                }
                val response = request(
                    "POST",
                    "/auth/v1/verify",
                    JSONObject().put("type", "signup")
                        .put("email", target)
                        .put("token", otp.trim())
                        .toString()
                )
                val user = response.optJSONObject("user")
                    ?: error("Email verification did not return an account.")
                require(user.optString("email_confirmed_at").isNotBlank()) {
                    "Supabase has not confirmed this email address yet."
                }
                val access = response.optString("access_token")
                val refresh = response.optString("refresh_token")
                require(access.isNotBlank() && refresh.isNotBlank()) {
                    "Email was verified, but Supabase did not return a secure session."
                }
                val session = makeSession(access, refresh, user, UserRole.FREELANCER)
                // Keep signup credentials in memory until mobile verification and
                // profile persistence succeed; relaunch must not bypass signup.
                pendingSignupSession = session
                session
            })
        }
    }

    /** Returns the in-memory session when resuming a previously verified signup. */
    fun pendingSignupSessionSnapshot(): AuthSession? = pendingSignupSession

    /** Requests a fresh signup confirmation code for an account that is still awaiting email verification. */
    fun resendSignupEmailOtp(email: String, callback: (Result<Unit>) -> Unit) {
        executor.execute {
            callback(runCatching {
                val target = email.trim()
                require(target.matches(Regex("""^[^\s@]+@[^\s@]+\.[^\s@]+$"""))) {
                    "Enter a valid email address before requesting a new code."
                }
                request(
                    "POST",
                    "/auth/v1/resend",
                    JSONObject().put("type", "signup").put("email", target).toString()
                )
                Unit
            })
        }
    }

    /** Checks whether a signup email or phone is already in use without exposing Auth users. */
    fun checkSignupIdentifier(kind: String, value: String, callback: (Result<Boolean>) -> Unit) {
        executor.execute {
            callback(runCatching {
                require(isConfigured()) { "Signup validation is unavailable because the backend is not configured." }
                require(kind == "email" || kind == "phone") { "Unsupported signup identifier." }
                val normalized = if (kind == "email") value.trim().lowercase() else value.trim()
                require(
                    if (kind == "email") normalized.matches(Regex("""^[^\s@]+@[^\s@]+\.[^\s@]+$"""))
                    else normalized.matches(Regex("""^\+[1-9][0-9]{7,14}$"""))
                ) { "Enter a valid signup contact." }

                val connection = URL(config.baseUrl.trim().trimEnd('/') + "/functions/v1/check-signup-identifier")
                    .openConnection() as HttpURLConnection
                try {
                    connection.requestMethod = "POST"
                    connection.connectTimeout = 10000
                    connection.readTimeout = 15000
                    connection.instanceFollowRedirects = false
                    connection.useCaches = false
                    connection.setRequestProperty("Accept", "application/json")
                    connection.setRequestProperty("apikey", config.anonKey)
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connection.doOutput = true
                    val payload = JSONObject().put("kind", kind).put("value", normalized).toString()
                    connection.outputStream.use {
                        it.write(payload.toByteArray(StandardCharsets.UTF_8))
                    }
                    val status = connection.responseCode
                    val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                    val responseText = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
                    val result = if (responseText.isBlank()) JSONObject() else JSONObject(responseText)
                    if (status !in 200..299) {
                        error(result.optString("error", "Signup contact validation failed. Please try again."))
                    }
                    result.optBoolean("duplicate", false)
                } finally {
                    connection.disconnect()
                }
            })
        }
    }

    /** Reads the server-controlled signup OTP channels. Missing flags fail closed. */
    fun getSignupOtpChannels(callback: (Result<SignupOtpChannels>) -> Unit) {
        executor.execute {
            callback(runCatching {
                require(isConfigured()) { "Backend is not configured." }
                val url = URL(
                    config.baseUrl.trim().trimEnd('/') +
                        "/rest/v1/app_feature_flags?key=in.(signup_sms_otp_enabled,signup_whatsapp_otp_enabled)&select=key,enabled"
                )
                val connection = url.openConnection() as HttpURLConnection
                try {
                    connection.requestMethod = "GET"
                    connection.connectTimeout = 8000
                    connection.readTimeout = 10000
                    connection.setRequestProperty("Accept", "application/json")
                    connection.setRequestProperty("apikey", config.anonKey)
                    connection.setRequestProperty("Authorization", "Bearer " + config.anonKey)
                    val status = connection.responseCode
                    if (status !in 200..299) error("Signup verification settings could not be loaded.")
                    val response = connection.inputStream.bufferedReader().use { it.readText() }
                    val rows = org.json.JSONArray(response)
                    var smsEnabled: Boolean? = null
                    var whatsappEnabled: Boolean? = null
                    for (index in 0 until rows.length()) {
                        val row = rows.optJSONObject(index) ?: continue
                        when (row.optString("key")) {
                            "signup_sms_otp_enabled" -> smsEnabled = row.optBoolean("enabled", false)
                            "signup_whatsapp_otp_enabled" -> whatsappEnabled = row.optBoolean("enabled", false)
                        }
                    }
                    require(smsEnabled != null && whatsappEnabled != null) {
                        "Signup verification settings are incomplete."
                    }
                    SignupOtpChannels(smsEnabled == true, whatsappEnabled == true)
                } finally {
                    connection.disconnect()
                }
            })
        }
    }

    /** Sends an 8-digit OTP through the selected, server-enabled channel. */
    fun sendSignupMobileOtp(phone: String, channel: String, callback: (Result<Unit>) -> Unit) {
        executor.execute {
            callback(runCatching {
                require(phone.matches(Regex("""^\+[1-9][0-9]{7,14}$"""))) {
                    "Enter a valid mobile number with country code."
                }
                require(channel == "sms" || channel == "whatsapp") { "Choose a supported verification channel." }
                signupMobileRequest("send", phone, channel = channel)
                Unit
            })
        }
    }

    /** Confirms the 8-digit OTP and records the Auth/profile number as verified. */
    fun verifySignupMobileOtp(phone: String, otp: String, channel: String, callback: (Result<Unit>) -> Unit) {
        executor.execute {
            callback(runCatching {
                require(phone.matches(Regex("""^\+[1-9][0-9]{7,14}$"""))) {
                    "Enter a valid mobile number with country code."
                }
                require(channel == "sms" || channel == "whatsapp") { "Choose a supported verification channel." }
                require(otp.trim().matches(Regex("^[0-9]{8}$"))) {
                    "Enter the 8-digit verification code."
                }
                val result = signupMobileRequest("verify", phone, otp.trim(), channel)
                require(result.optBoolean("verified") && result.optBoolean("profileSaved")) {
                    "Mobile verification completed, but the profile number was not saved."
                }
                Unit
            })
        }
    }

    /** Saves the profile after email verification; mobile may remain unverified until enabled. */
    fun saveSignupProfile(
        name: String,
        phone: String,
        country: String,
        gender: String,
        birthday: String,
        callback: (Result<Unit>) -> Unit
    ) {
        executor.execute {
            callback(runCatching {
                require(name.trim().length in 2..80) { "Enter your full name." }
                require(phone.matches(Regex("""^\+[1-9][0-9]{7,14}$"""))) {
                    "Enter a valid mobile number with country code."
                }
                require(country.trim().isNotBlank()) { "Enter your country." }
                require(gender.trim().isNotBlank()) { "Select your gender." }
                val parsedBirthday = runCatching {
                    java.time.LocalDate.parse(birthday.trim())
                }.getOrNull() ?: error("Enter your birthday in YYYY-MM-DD format.")
                require(!parsedBirthday.isAfter(java.time.LocalDate.now())) {
                    "Birthday cannot be in the future."
                }
                val pending = pendingSignupSession
                    ?: error("Your pending signup session expired. Please restart signup.")
                val access = pending.accessToken
                val user = request("GET", "/auth/v1/user", accessToken = access)
                val userId = user.optString("id")
                require(userId.isNotBlank() && user.optString("email_confirmed_at").isNotBlank()) {
                    "Verify your email address before saving your profile."
                }
                val authPhoneVerified = user.optString("phone_confirmed_at").isNotBlank() &&
                    user.optString("phone").trim() == phone
                val payload = JSONObject()
                    .put("id", userId)
                    .put("display_name", name.trim())
                    .put("mobile_number", phone)
                    .put("mobile_verified", authPhoneVerified)
                    .put("country", country.trim())
                    .put("gender", gender.trim())
                    .put("updated_at", java.time.Instant.now().toString())
                    // This method is called only after all six mandatory signup pages succeed.
                    .put("signup_completed_at", java.time.Instant.now().toString())
                payload.put("birthday", parsedBirthday.toString())
                val response = signupProfileUpsert(payload, access)
                require(response.length() == 1 &&
                    response.optJSONObject(0)?.optString("display_name") == name.trim() &&
                    response.optJSONObject(0)?.optString("mobile_number") == phone &&
                    response.optJSONObject(0)?.optBoolean("mobile_verified", false) == authPhoneVerified &&
                    response.optJSONObject(0)?.optString("signup_completed_at")?.isNotBlank() == true) {
                    "Supabase did not confirm that the profile and mobile verification status were saved."
                }
                tokenStore.saveSession(pending.accessToken, pending.refreshToken)
                recordPlatformActivity(pending.accessToken, "session_start")
                pendingSignupSession = null
                Unit
            })
        }
    }

    fun refresh(callback: (Result<AuthSession>) -> Unit) {
        executor.execute {
            callback(runCatching { refreshBlocking() })
        }
    }

    fun recordCurrentPlatformActivity(event: String = "app_open") {
        val access = tokenStore.readAccessToken() ?: return
        recordPlatformActivity(access, event)
    }

    private fun recordPlatformActivity(accessToken: String, event: String) {
        if (!isConfigured() || accessToken.isBlank()) return
        activityExecutor.execute {
            var connection: HttpURLConnection? = null
            try {
                val endpoint = URL(config.baseUrl.trimEnd('/') + "/functions/v1/track-platform-activity")
                connection = endpoint.openConnection() as HttpURLConnection
                connection.requestMethod = "POST"
                connection.connectTimeout = 5000
                connection.readTimeout = 5000
                connection.useCaches = false
                connection.instanceFollowRedirects = false
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setRequestProperty("apikey", config.anonKey)
                connection.setRequestProperty("Authorization", "Bearer ${accessToken.trim()}")
                connection.doOutput = true
                val body = JSONObject()
                    .put("platform", "android")
                    .put("event", event.take(32))
                    .toString()
                    .toByteArray(StandardCharsets.UTF_8)
                connection.outputStream.use { it.write(body) }
                connection.responseCode
            } catch (_: Exception) {
                // Activity analytics must never interrupt sign-in or app usage.
            } finally {
                connection?.disconnect()
            }
        }
    }

    fun restoreSession(callback: (Result<AuthSession>) -> Unit) {
        executor.execute {
            val result = runCatching {
                require(isConfigured()) { "Supabase is not configured." }

                val access = tokenStore.readAccessToken()
                    ?: error("No saved session is available.")

                try {
                    val json = request(
                        method = "GET",
                        path = "/auth/v1/user",
                        accessToken = access
                    )
                    val refresh = tokenStore.readRefreshToken().orEmpty()
                    makeSession(
                        access = access,
                        refresh = refresh,
                        user = json,
                        defaultRole = UserRole.FREELANCER
                    )
                } catch (error: AuthHttpException) {
                    // Only an expired/invalid access token should trigger refresh.
                    // Network errors, rate limits and server failures must preserve
                    // the locally stored session for a later retry.
                    if (error.status == 401 || error.status == 403) {
                        refreshBlocking()
                    } else {
                        throw error
                    }
                }
            }

            // A failed refresh with a definitive invalid-session response means
            // this device's refresh token is no longer usable. Do not clear tokens
            // for connectivity, rate-limit, or Supabase 5xx failures.
            if (result.exceptionOrNull() is AuthHttpException) {
                val authError = result.exceptionOrNull() as AuthHttpException
                if (authError.status == 400 &&
                    (authError.errorCode == "invalid_grant" ||
                        authError.errorCode == "refresh_token_not_found" ||
                        authError.message.orEmpty().contains("refresh token", ignoreCase = true) &&
                        authError.message.orEmpty().contains("invalid", ignoreCase = true))
                ) {
                    tokenStore.clear()
                }
            }
            result.getOrNull()?.let { recordPlatformActivity(it.accessToken, "session_start") }
            callback(result)
        }
    }

    @Synchronized
    fun accessTokenForApiBlocking(): String? {
        val access = tokenStore.readAccessToken() ?: return null

        val expiresAt = runCatching {
            val parts = access.split(".")
            require(parts.size == 3)

            val payloadBytes = android.util.Base64.decode(
                parts[1],
                android.util.Base64.URL_SAFE or
                    android.util.Base64.NO_WRAP or
                    android.util.Base64.NO_PADDING
            )

            JSONObject(
                String(payloadBytes, StandardCharsets.UTF_8)
            ).optLong("exp", 0L)
        }.getOrDefault(0L)

        if (expiresAt == 0L) return access

        return if (
            expiresAt <= System.currentTimeMillis() / 1000L + 90L
        ) {
            refreshBlocking().accessToken
        } else {
            access
        }
    }

    private fun refreshBlocking(): AuthSession {
        require(isConfigured()) { "Supabase is not configured." }

        val refreshToken = tokenStore.readRefreshToken()
            ?: error("No refresh session is available. Please sign in again.")

        val json = request(
            method = "POST",
            path = "/auth/v1/token?grant_type=refresh_token",
            body = JSONObject()
                .put("refresh_token", refreshToken)
                .toString()
        )

        val access = json.optString("access_token")
        val rotatedRefresh = json.optString("refresh_token")
        val user = json.optJSONObject("user")
            ?: error("Supabase response did not contain a user.")

        require(access.isNotBlank() && rotatedRefresh.isNotBlank()) {
            "Supabase did not return refreshed session tokens."
        }

        val session = makeSession(
            access = access,
            refresh = rotatedRefresh,
            user = user,
            defaultRole = UserRole.FREELANCER
        )

        tokenStore.saveSession(session.accessToken, session.refreshToken)
        return session
    }

    /** Clears a locally stored session when the user abandons an unfinished signup. */
    fun discardPendingSignupSession() {
        pendingSignupSession = null
        tokenStore.clear()
    }

    fun logout(callback: ((Result<Unit>) -> Unit)? = null) {
        executor.execute {
            val result = runCatching {
                val access = tokenStore.readAccessToken()

                if (isConfigured() && !access.isNullOrBlank()) {
                    request(
                        method = "POST",
                        path = "/auth/v1/logout?scope=local",
                        accessToken = access
                    )
                }
            }

            tokenStore.clear()
            callback?.invoke(result.map { Unit })
        }
    }

    /**
     * Requests a Supabase Auth change. Supabase sends the confirmation to the
     * configured email/SMS provider; this method never treats a request as verified.
     */
    /**
     * Sends Supabase's password-recovery email. The user must follow the
     * verified recovery link before choosing a new password.
     */
    fun requestPasswordReset(email: String, callback: (Result<Unit>) -> Unit) {
        executor.execute {
            callback(runCatching {
                require(isConfigured()) { "Password recovery is unavailable because the backend is not configured." }
                val target = email.trim()
                require(target.matches(Regex("""^[^\s@]+@[^\s@]+\.[^\s@]+$"""))) {
                    "Enter the email address for your account first."
                }
                request(
                    method = "POST",
                    path = "/auth/v1/recover?redirect_to=freelancehub%3A%2F%2Fauth%2Freset",
                    body = JSONObject().put("email", target).toString()
                )
                Unit
            })
        }
    }


    /**
     * Sends a one-time recovery code to the registered email or phone.
     * Phone delivery requires Supabase Phone Auth and a configured SMS provider.
     */
    fun requestRecoveryCode(identifier: String, isPhone: Boolean, callback: (Result<Unit>) -> Unit) {
        executor.execute {
            callback(runCatching {
                require(isConfigured()) { "Account recovery is currently unavailable. Please try again later." }
                val target = identifier.trim()
                if (isPhone) {
                    require(target.matches(Regex("""^\+[1-9][0-9]{7,14}$"""))) {
                        "Enter the mobile number with its country code, for example +9715XXXXXXXX."
                    }
                    mobileRecoveryRequest("send", target)
                } else {
                    require(target.matches(Regex("""^[^\s@]+@[^\s@]+\.[^\s@]+$"""))) {
                        "Enter the email address registered to your account."
                    }
                    request(
                        method = "POST",
                        path = "/auth/v1/recover",
                        body = JSONObject().put("email", target).toString()
                    )
                }
                Unit
            })
        }
    }

    /** Verifies the recovery OTP and stores the authenticated session on this device. */
    fun verifyRecoveryCode(
        identifier: String,
        otp: String,
        isPhone: Boolean,
        callback: (Result<Unit>) -> Unit
    ) {
        executor.execute {
            callback(runCatching {
                val expectedLength = 8
                require(otp.trim().matches(Regex("^[0-9]{$expectedLength}$"))) {
                    "Enter the $expectedLength-digit code sent to your registered contact."
                }
                val target = identifier.trim()
                val response = if (isPhone) {
                    val verified = mobileRecoveryRequest("verify", target, otp.trim())
                    val tokenHash = verified.optString("token_hash")
                    require(tokenHash.isNotBlank()) {
                        "The mobile number was verified, but a secure recovery session was not returned. Please request a new code."
                    }
                    request(
                        "POST",
                        "/auth/v1/verify",
                        JSONObject()
                            .put("token_hash", tokenHash)
                            .put("type", "recovery")
                            .toString()
                    )
                } else {
                    request(
                        "POST",
                        "/auth/v1/verify",
                        JSONObject()
                            .put("type", "recovery")
                            .put("token", otp.trim())
                            .put("email", target)
                            .toString()
                    )
                }
                val access = response.optString("access_token")
                val refresh = response.optString("refresh_token")
                val user = response.optJSONObject("user")
                    ?: error("Verification succeeded without an account session. Request a new code.")
                require(access.isNotBlank() && refresh.isNotBlank()) {
                    "Supabase did not return a valid login session. Please request a new code."
                }
                val session = makeSession(
                    access = access,
                    refresh = refresh,
                    user = user,
                    defaultRole = UserRole.FREELANCER
                )
                tokenStore.saveSession(session.accessToken, session.refreshToken)
                Unit
            })
        }
    }

    /** Optional password change after successful recovery-code verification. */
    fun updateVerifiedRecoveryPassword(newPassword: String, callback: (Result<Unit>) -> Unit) {
        executor.execute {
            callback(runCatching {
                require(newPassword.length >= 8) { "Use at least 8 characters for your new password." }
                val access = accessTokenForApiBlocking()
                    ?: error("Your verified recovery session has expired. Request a new code.")
                request(
                    method = "PUT",
                    path = "/auth/v1/user",
                    body = JSONObject().put("password", newPassword).toString(),
                    accessToken = access
                )
                Unit
            })
        }
    }

    /** Updates a password using the short-lived token returned by a verified recovery link. */
    fun updateRecoveryPassword(accessToken: String, newPassword: String, callback: (Result<Unit>) -> Unit) {
        executor.execute {
            callback(runCatching {
                require(accessToken.isNotBlank()) { "The recovery link is missing its access token. Request a new reset email." }
                require(newPassword.length >= 8) { "Use at least 8 characters for your new password." }
                request(
                    method = "PUT",
                    path = "/auth/v1/user",
                    body = JSONObject().put("password", newPassword).toString(),
                    accessToken = accessToken
                )
                Unit
            })
        }
    }

    fun requestEmailChange(newEmail: String, callback: (Result<Unit>) -> Unit) {
        executor.execute {
            callback(runCatching {
                require(newEmail.trim().contains("@")) { "Enter a valid email address." }
                val access = accessTokenForApiBlocking()
                    ?: error("Please sign in again before changing your email.")
                request(
                    method = "PUT",
                    path = "/auth/v1/user",
                    body = JSONObject().put("email", newEmail.trim()).toString(),
                    accessToken = access
                )
                Unit
            })
        }
    }

    fun requestPhoneChange(newPhone: String, callback: (Result<Unit>) -> Unit) {
        executor.execute {
            callback(runCatching {
                require(newPhone.matches(Regex("""^\+[1-9][0-9]{7,14}$"""))) {
                    "Enter a valid phone number with country code, such as +9715XXXXXXXX."
                }
                val access = accessTokenForApiBlocking()
                    ?: error("Please sign in again before changing your phone number.")
                request(
                    method = "PUT",
                    path = "/auth/v1/user",
                    body = JSONObject().put("phone", newPhone).toString(),
                    accessToken = access
                )
                Unit
            })
        }
    }

    /**
     * Verifies the OTP delivered by Supabase for a supported account change.
     * The exact type and contact must match the pending change and Auth settings.
     */
    /**
     * Verifies both confirmation codes when Supabase Secure Email Change is enabled.
     * One code is sent to the current email and another to the requested new email.
     */
    fun verifyEmailChange(
        currentEmail: String,
        newEmail: String,
        currentEmailOtp: String,
        newEmailOtp: String,
        callback: (Result<Unit>) -> Unit
    ) {
        executor.execute {
            callback(runCatching {
                require(currentEmail.trim().contains("@") && newEmail.trim().contains("@")) {
                    "A valid current and new email address are required."
                }
                require(currentEmailOtp.trim().matches(Regex("^[0-9]{8}$")) &&
                    newEmailOtp.trim().matches(Regex("^[0-9]{8}$"))) {
                    "Enter both 8-digit verification codes from your email messages."
                }

                val currentVerification = request(
                    "POST",
                    "/auth/v1/verify",
                    JSONObject()
                        .put("type", "email_change")
                        .put("email", currentEmail.trim())
                        .put("token", currentEmailOtp.trim())
                        .toString()
                )
                persistVerifiedSession(currentVerification)

                val newVerification = request(
                    "POST",
                    "/auth/v1/verify",
                    JSONObject()
                        .put("type", "email_change")
                        .put("email", newEmail.trim())
                        .put("token", newEmailOtp.trim())
                        .toString()
                )
                persistVerifiedSession(newVerification)

                val access = accessTokenForApiBlocking()
                    ?: error("Email verification was accepted, but your session expired. Sign in again and check Account Security.")
                val savedUser = request(
                    method = "GET",
                    path = "/auth/v1/user",
                    accessToken = access
                )
                require(savedUser.optString("email").trim().equals(newEmail.trim(), ignoreCase = true)) {
                    "Both email confirmations must be completed before the new address becomes active. Check both inboxes and enter each code."
                }
                Unit
            })
        }
    }

    /**
     * Verifies the OTP delivered by Supabase for a supported account change.
     * The exact type and contact must match the pending change and Auth settings.
     */
    fun verifyAccountChange(
        type: String,
        target: String,
        otp: String,
        callback: (Result<Unit>) -> Unit
    ) {
        executor.execute {
            callback(runCatching {
                require(type == "email_change" || type == "phone_change") {
                    "Unsupported verification type."
                }
                val expectedLength = 8
                require(otp.trim().matches(Regex("^[0-9]{$expectedLength}$"))) {
                    "Enter the $expectedLength-digit verification code from your message."
                }
                val payload = JSONObject().apply {
                    put("type", type)
                    put("token", otp.trim())
                    if (type == "email_change") put("email", target.trim())
                    else put("phone", target.trim())
                }
                val verification = request("POST", "/auth/v1/verify", payload.toString())
                persistVerifiedSession(verification)

                val access = accessTokenForApiBlocking()
                    ?: error("Verification was accepted, but your session expired. Sign in again and check Account Security.")
                val savedUser = request(
                    method = "GET",
                    path = "/auth/v1/user",
                    accessToken = access
                )
                if (type == "email_change") {
                    require(savedUser.optString("email").trim().equals(target.trim(), ignoreCase = true)) {
                        "The code was accepted, but the new email is not active yet. Complete both email confirmations if Secure Email Change is enabled."
                    }
                } else {
                    val savedPhone = savedUser.optString("phone").trim()
                    require(savedPhone == target.trim()) {
                        "The code was accepted, but Supabase has not confirmed the new phone number as the active account number yet. Check the SMS code and refresh Account Security before trying again."
                    }
                }
                Unit
            })
        }
    }

    private fun persistVerifiedSession(response: JSONObject) {
        val access = response.optString("access_token")
        val refresh = response.optString("refresh_token")
        val user = response.optJSONObject("user")
        if (access.isNotBlank() && refresh.isNotBlank() && user != null) {
            val session = makeSession(
                access = access,
                refresh = refresh,
                user = user,
                defaultRole = UserRole.FREELANCER
            )
            tokenStore.saveSession(session.accessToken, session.refreshToken)
        }
    }

    /**
     * Password updates are deliberately separate from contact-change verification.
     * The caller must only expose this after its required verification step.
     */
    fun updatePassword(currentPassword: String, newPassword: String, callback: (Result<Unit>) -> Unit) {
        executor.execute {
            callback(runCatching {
                require(currentPassword.isNotBlank()) { "Enter your current password to verify this change." }
                require(newPassword.length >= 8) { "Use at least 8 characters for your password." }
                val access = accessTokenForApiBlocking()
                    ?: error("Please sign in again before changing your password.")
                request(
                    method = "PUT",
                    path = "/auth/v1/user",
                    body = JSONObject()
                        .put("current_password", currentPassword)
                        .put("password", newPassword)
                        .toString(),
                    accessToken = access
                )
                Unit
            })
        }
    }

    /** Reads the server-controlled mobile recovery feature flag. Fails closed. */
    fun isMobileRecoveryEnabled(callback: (Result<Boolean>) -> Unit) {
        executor.execute {
            callback(runCatching {
                require(isConfigured()) { "Backend is not configured." }
                val url = URL(
                    config.baseUrl.trim().trimEnd('/') +
                        "/rest/v1/app_feature_flags?key=eq.mobile_recovery_enabled&select=enabled"
                )
                val connection = url.openConnection() as HttpURLConnection
                try {
                    connection.requestMethod = "GET"
                    connection.connectTimeout = 8000
                    connection.readTimeout = 10000
                    connection.setRequestProperty("Accept", "application/json")
                    connection.setRequestProperty("apikey", config.anonKey)
                    connection.setRequestProperty("Authorization", "Bearer " + config.anonKey)
                    val status = connection.responseCode
                    if (status !in 200..299) error("Feature settings could not be loaded.")
                    val response = connection.inputStream.bufferedReader().use { it.readText() }
                    val rows = org.json.JSONArray(response)
                    rows.length() > 0 && rows.optJSONObject(0)?.optBoolean("enabled", false) == true
                } finally {
                    connection.disconnect()
                }
            })
        }
    }

    private fun signupMobileRequest(
        action: String,
        phone: String,
        code: String? = null,
        channel: String = "sms"
    ): JSONObject {
        require(action == "send" || action == "verify") { "Invalid signup verification action." }
        require(channel == "sms" || channel == "whatsapp") { "Invalid signup verification channel." }
        val access = pendingSignupSession?.accessToken
            ?: accessTokenForApiBlocking()
            ?: error("Verify your email address and sign in before mobile verification.")
        val payload = JSONObject()
            .put("action", action)
            .put("phone", phone)
            .put("channel", channel)
        if (!code.isNullOrBlank()) payload.put("code", code)
        val connection = URL(config.baseUrl.trim().trimEnd('/') + "/functions/v1/signup-mobile-verification")
            .openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("apikey", config.anonKey)
            connection.setRequestProperty("Authorization", "Bearer $access")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.doOutput = true
            connection.outputStream.use {
                it.write(payload.toString().toByteArray(StandardCharsets.UTF_8))
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            val result = if (text.isBlank()) JSONObject() else JSONObject(text)
            if (status !in 200..299) {
                error(result.optString("error", "Signup mobile verification failed (HTTP $status)."))
            }
            return result
        } finally {
            connection.disconnect()
        }
    }

    private fun signupProfileUpsert(payload: JSONObject, access: String): org.json.JSONArray {
        val url = URL(config.baseUrl.trim().trimEnd('/') + "/rest/v1/profiles?on_conflict=id")
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 10000
            connection.readTimeout = 20000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("apikey", config.anonKey)
            connection.setRequestProperty("Authorization", "Bearer $access")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Prefer", "resolution=merge-duplicates,return=representation")
            connection.doOutput = true
            connection.outputStream.use {
                it.write(payload.toString().toByteArray(StandardCharsets.UTF_8))
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val message = runCatching { JSONObject(text).optString("message") }
                    .getOrDefault("")
                error("Profile save failed (HTTP $status): $message")
            }
            return org.json.JSONArray(text)
        } finally {
            connection.disconnect()
        }
    }

    private fun mobileRecoveryRequest(
        action: String,
        phone: String,
        code: String? = null
    ): JSONObject {
        require(isConfigured()) { "Account recovery is unavailable because the backend is not configured." }
        require(action == "send" || action == "verify") { "Invalid mobile recovery action." }

        val payload = JSONObject()
            .put("action", action)
            .put("phone", phone)
        if (!code.isNullOrBlank()) payload.put("code", code)

        val connection = URL(config.baseUrl.trim().trimEnd('/') + "/functions/v1/mobile-recovery")
            .openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15000
            connection.readTimeout = 25000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("apikey", config.anonKey)
            connection.setRequestProperty("Authorization", "Bearer " + config.anonKey)
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.doOutput = true
            connection.outputStream.use {
                it.write(payload.toString().toByteArray(StandardCharsets.UTF_8))
            }

            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val responseText = stream?.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= 1024 * 1024) { "Recovery response is too large." }
                    output.write(buffer, 0, count)
                }
                String(output.toByteArray(), StandardCharsets.UTF_8)
            }.orEmpty()

            val response = if (responseText.isBlank()) JSONObject() else JSONObject(responseText)
            if (status !in 200..299) {
                error(response.optString("error", "Mobile recovery request failed."))
            }
            return response
        } finally {
            connection.disconnect()
        }
    }

    private fun makeSession(
        access: String,
        refresh: String,
        user: JSONObject,
        defaultRole: UserRole
    ): AuthSession {
        val email = user.optString("email").ifBlank { user.optString("phone") }
        require(email.isNotBlank()) { "Supabase user contact information is missing." }

        val metadata = user.optJSONObject("user_metadata")
        val name = metadata?.optString("display_name")
            ?.takeIf { !it.isNullOrBlank() }
            ?: email.substringBefore("@")

        val roleName = metadata?.optString("role")
            ?.takeIf { !it.isNullOrBlank() }

        val role = runCatching {
            UserRole.valueOf(roleName ?: defaultRole.name)
        }.getOrDefault(defaultRole)

        return AuthSession(
            accessToken = access,
            refreshToken = refresh,
            email = email,
            name = name,
            role = role
        )
    }

    private fun request(
        method: String,
        path: String,
        body: String? = null,
        accessToken: String? = null
    ): JSONObject {
        require(isConfigured()) { "Supabase configuration is incomplete." }
        require(path.startsWith("/auth/v1/")) { "Invalid authentication path." }

        val baseUrl = config.baseUrl.trim().trimEnd('/')
        val connection = (URL(baseUrl + path).openConnection() as HttpURLConnection)

        try {
            connection.requestMethod = method
            connection.connectTimeout = 10000
            connection.readTimeout = 20000
            connection.instanceFollowRedirects = false
            connection.useCaches = false

            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("apikey", config.anonKey)

            if (!accessToken.isNullOrBlank()) {
                connection.setRequestProperty(
                    "Authorization",
                    "Bearer $accessToken"
                )
            }

            if (body != null) {
                connection.setRequestProperty(
                    "Content-Type",
                    "application/json; charset=utf-8"
                )
                connection.doOutput = true
                connection.outputStream.use {
                    it.write(body.toByteArray(StandardCharsets.UTF_8))
                }
            }

            val status = connection.responseCode
            val stream = if (status in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }

            val response = stream?.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0

                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break

                    total += count
                    require(total <= 1024 * 1024) {
                        "Supabase response is too large."
                    }

                    output.write(buffer, 0, count)
                }

                String(output.toByteArray(), StandardCharsets.UTF_8)
            }.orEmpty()

            if (status !in 200..299) {
                val errorJson = runCatching { JSONObject(response) }.getOrElse { JSONObject() }
                val message = errorJson.optString(
                    "msg",
                    errorJson.optString(
                        "message",
                        errorJson.optString(
                            "error_description",
                            errorJson.optString("error", "Request failed")
                        )
                    )
                )
                val errorCode = errorJson.optString("error_code",
                    errorJson.optString("code", errorJson.optString("error")))

                if (
                    path == "/auth/v1/user" &&
                    method == "PUT" &&
                    (message.contains("already been registered", ignoreCase = true) ||
                        message.contains("email_exists", ignoreCase = true))
                ) {
                    error("This email address is already registered to another account. Use an email address that is not linked to an existing account.")
                }

                if (status >= 500 && (path == "/auth/v1/signup" || path == "/auth/v1/resend")) {
                    error("EMAIL_DELIVERY_FAILED: Supabase could not send the email verification message. Check the project's SMTP configuration and credentials before retrying.")
                }

                throw AuthHttpException(status, errorCode, "Supabase HTTP $status: $message")
            }

            if (response.isBlank()) return JSONObject()
            return JSONObject(response)
        } finally {
            connection.disconnect()
        }
    }
}

private class AuthHttpException(
    val status: Int,
    val errorCode: String,
    message: String
) : Exception(message)

data class SignupOtpChannels(
    val smsEnabled: Boolean,
    val whatsappEnabled: Boolean
)

data class AuthSession(
    val accessToken: String,
    val refreshToken: String,
    val email: String,
    val name: String,
    val role: UserRole
)
