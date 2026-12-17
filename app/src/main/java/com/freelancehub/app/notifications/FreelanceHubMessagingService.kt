package com.freelancehub.app.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.freelancehub.app.MainActivity
import com.freelancehub.app.calling.InAppCallActivity
import com.freelancehub.app.R
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.google.firebase.messaging.FirebaseMessaging
import com.freelancehub.app.data.RuntimeBackendConfig
import com.freelancehub.app.security.TokenStore
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

class FreelanceHubMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        super.onNewToken(token)
        PushTokenRegistrar.register(applicationContext, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val title = message.notification?.title
            ?: message.data["title"] ?: "Freelance Hub"
        val body = message.notification?.body
            ?: message.data["body"] ?: "You have a new notification."
        showNotification(this, title, body, message.data)
    }

    companion object {
        // A new channel ID is intentional: Android does not allow changing an
        // already-created channel from DEFAULT to HIGH importance.
        const val CHANNEL_ID = "freelance_hub_updates_v2"

        fun showNotification(
            context: Context,
            title: String,
            body: String,
            data: Map<String, String> = emptyMap()
        ) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "Freelance Hub updates",
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        description = "Job proposals, messages and account updates"
                        enableVibration(true)
                    }
                )
            }
            val callId = data["resource_id"]?.takeIf { it.isNotBlank() }
            val isIncomingCall = data["screen"] == "call" && callId != null
            val mediaType = data["media_type"]
                ?: if (title.contains("video", ignoreCase = true)) "video" else "audio"
            val callerName = body.substringBefore(" is calling you.")
                .takeIf { it.isNotBlank() && it != body }
                ?.take(80) ?: "Freelance Hub member"
            val intent = if (isIncomingCall) {
                InAppCallActivity.incomingIntent(
                    context,
                    requireNotNull(callId),
                    callerName,
                    mediaType,
                    data["notification_id"]
                )
            } else {
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    data["screen"]?.let { putExtra("notification_screen", it) }
                    data["resource_id"]?.let { putExtra("notification_resource_id", it) }
                }
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                (System.currentTimeMillis() and 0x7fffffff).toInt(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            // Android status-bar icons must be monochrome; the expanded notification
            // uses the actual app mark, cropped to the same circular navy badge.
            val largeIcon = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
            val iconCanvas = Canvas(largeIcon)
            val iconPath = Path().apply {
                addCircle(64f, 64f, 64f, Path.Direction.CW)
            }
            iconCanvas.save()
            iconCanvas.clipPath(iconPath)
            ContextCompat.getDrawable(context, R.drawable.ic_launcher)?.let { drawable ->
                drawable.setBounds(0, 0, 128, 128)
                drawable.draw(iconCanvas)
            }
            iconCanvas.restore()

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_mark)
                .setLargeIcon(largeIcon)
                .setContentTitle(title.take(120))
                .setContentText(body.take(300))
                .setStyle(NotificationCompat.BigTextStyle().bigText(body.take(1000)))
                .setCategory(if (isIncomingCall) NotificationCompat.CATEGORY_CALL else NotificationCompat.CATEGORY_MESSAGE)
                .setPriority(if (isIncomingCall) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setTimeoutAfter(if (isIncomingCall) 45_000L else 0L)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()
            val notificationId = if (isIncomingCall) {
                callId.hashCode() and 0x7fffffff
            } else {
                (System.currentTimeMillis() and 0x7fffffff).toInt()
            }
            manager.notify(notificationId, notification)
        }
    }
}

object PushTokenRegistrar {
    private val executor = Executors.newSingleThreadExecutor()

    fun refresh(context: Context) {
        FirebaseMessaging.getInstance().token
            .addOnSuccessListener { token -> register(context.applicationContext, token) }
            .addOnFailureListener { error ->
                android.util.Log.e("FreelanceHubPush", "Unable to retrieve FCM token", error)
            }
    }

    fun register(context: Context, fcmToken: String) {
        if (fcmToken.isBlank()) return
        executor.execute {
            runCatching {
                val config = RuntimeBackendConfig.current()
                require(config.isConfigured() && config.anonKey.isNotBlank())
                val accessToken = TokenStore(context.applicationContext).readAccessToken()
                    ?: return@runCatching
                val base = config.baseUrl.trimEnd('/')

                // The database function uses auth.uid() from this session and safely
                // transfers this device token if it was previously linked to another account.
                val payload = JSONObject()
                    .put("p_fcm_token", fcmToken)
                    .put("p_platform", "android")
                    .put("p_device_label", "${Build.MANUFACTURER} ${Build.MODEL}".take(120))
                    .toString()

                val connection = (URL("$base/rest/v1/rpc/register_device_push_token").openConnection() as HttpURLConnection)
                try {
                    connection.requestMethod = "POST"
                    connection.connectTimeout = 10000
                    connection.readTimeout = 15000
                    connection.doOutput = true
                    connection.setRequestProperty("apikey", config.anonKey)
                    connection.setRequestProperty("Authorization", "Bearer $accessToken")
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connection.outputStream.use { it.write(payload.toByteArray(StandardCharsets.UTF_8)) }
                    val status = connection.responseCode
                    if (status !in 200..299) {
                        val error = connection.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
                        error("Push token registration failed: HTTP $status ${error.take(300)}")
                    }
                } finally {
                    connection.disconnect()
                }
            }.onFailure { error ->
                android.util.Log.e("FreelanceHubPush", "Push token registration failed", error)
            }
        }
    }
    companion object {
        fun dismissIncomingCallNotification(context: Context, callId: String) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.cancel(callId.hashCode() and 0x7fffffff)
        }
    }

}
