package com.umicorp.autolotto720.ui.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationPermissionTest {
    @Test fun `dialog is used only on api 33 and above while the permission is missing`() {
        assertTrue(canAskNotificationPermission(sdkInt = 33, permissionGranted = false))
        assertFalse(canAskNotificationPermission(sdkInt = 33, permissionGranted = true))
        assertFalse(canAskNotificationPermission(sdkInt = 32, permissionGranted = false))
    }

    @Test fun `denial without rationale means the dialog can no longer be shown`() {
        assertTrue(shouldOpenSettingsAfterDenial(granted = false, showRationale = false))
        assertFalse(shouldOpenSettingsAfterDenial(granted = false, showRationale = true))
        assertFalse(shouldOpenSettingsAfterDenial(granted = true, showRationale = false))
    }
}
