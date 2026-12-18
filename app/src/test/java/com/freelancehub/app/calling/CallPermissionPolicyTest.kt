package com.freelancehub.app.calling

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CallPermissionPolicyTest {
    @Test fun audioCallRequestsMicrophoneOnly() {
        assertEquals(
            setOf(Manifest.permission.RECORD_AUDIO),
            CallPermissionPolicy.requiredPermissions("audio")
        )
    }

    @Test fun videoCallRequestsMicrophoneAndCamera() {
        assertEquals(
            setOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA),
            CallPermissionPolicy.requiredPermissions("video")
        )
    }

    @Test fun unsupportedCallTypeIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            CallPermissionPolicy.requiredPermissions("screen")
        }
    }
}
