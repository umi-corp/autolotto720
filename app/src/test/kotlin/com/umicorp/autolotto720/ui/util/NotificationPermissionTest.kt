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

    @Test fun `settings open only when no dialog could be shown before or after the request`() {
        assertTrue(shouldOpenSettingsAfterDenial(granted = false, rationaleBefore = false, rationaleAfter = false))
    }

    @Test fun `an explicit denial in the dialog does not jump to settings`() {
        assertFalse(shouldOpenSettingsAfterDenial(granted = false, rationaleBefore = false, rationaleAfter = true))
        assertFalse(shouldOpenSettingsAfterDenial(granted = false, rationaleBefore = true, rationaleAfter = false))
        assertFalse(shouldOpenSettingsAfterDenial(granted = true, rationaleBefore = false, rationaleAfter = false))
    }
}
