package com.freelancehub.app

import android.util.Log

/**
 * Temporary, privacy-safe diagnostics for the intermittent Inbox coroutine lifecycle warning.
 * Never log message text, account identifiers, or conversation identifiers.
 */
internal object InboxLifecycleDiagnostics {
    private const val TAG = "FH_INBOX_LIFECYCLE"

    fun event(name: String, detail: String = "") {
        Log.d(TAG, if (detail.isBlank()) name else "$name: $detail")
    }

    fun failure(name: String, throwable: Throwable) {
        Log.e(TAG, name, throwable)
    }
}
