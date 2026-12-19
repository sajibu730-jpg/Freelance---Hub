package com.freelancehub.app.calling

import android.Manifest

/** Runtime permissions are requested only after the user starts or accepts a call. */
object CallPermissionPolicy {
    fun requiredPermissions(mediaType: String): Set<String> {
        require(mediaType == "audio" || mediaType == "video") {
            "Choose audio or video."
        }
        return buildSet {
            add(Manifest.permission.RECORD_AUDIO)
            if (mediaType == "video") add(Manifest.permission.CAMERA)
        }
    }
}
