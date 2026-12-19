package com.freelancehub.app.diagnostics

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Temporary startup diagnostic capture. Writes uncaught exception details to
 * the public Downloads folder so a device-only user can share the crash log.
 */
object CrashLogCapture {
    private const val TAG = "FreelanceHubCrashCapture"
    private val installed = AtomicBoolean(false)

    fun install(context: Context) {
        if (!installed.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val stack = StringWriter().also { writer ->
                    PrintWriter(writer).use { out ->
                        out.println("Freelance Hub uncaught exception")
                        out.println("Time: " + Date())
                        out.println("Thread: " + thread.name)
                        out.println("Android SDK: " + Build.VERSION.SDK_INT)
                        out.println("Device: " + Build.MANUFACTURER + " " + Build.MODEL)
                        out.println()
                        throwable.printStackTrace(out)
                    }
                }.toString()

                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, "FreelanceHub-crash-$stamp.txt")
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                }
                val uri = appContext.contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    values
                ) ?: error("Could not create crash log in Downloads")
                appContext.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
                    it.write(stack)
                } ?: error("Could not write crash log")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    appContext.contentResolver.update(
                        uri,
                        ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                        null,
                        null
                    )
                }
                Log.e(TAG, "Crash log saved to Downloads: $uri")
            }.onFailure {
                Log.e(TAG, "Unable to save crash log", it)
            }
            if (previous != null) previous.uncaughtException(thread, throwable)
            else {
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
    }
}
