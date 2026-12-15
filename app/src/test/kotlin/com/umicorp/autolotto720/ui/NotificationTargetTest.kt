package com.umicorp.autolotto720.ui

import com.umicorp.autolotto720.scheduler.Notifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationTargetTest {
    private val settingsPage = 3

    @Test fun budgetTabOpensSettingsAndFocusesTheBudgetSection() {
        val target = notificationTarget(Notifications.TAB_BUDGET)
        assertEquals(NotificationTarget.Budget, target)
        assertEquals(settingsPage, target!!.page)
    }

    @Test fun existingTabsKeepTheirPagesAndSignals() {
        assertEquals(NotificationTarget.History, notificationTarget(Notifications.TAB_HISTORY))
        assertEquals(2, NotificationTarget.History.page)
        assertEquals(NotificationTarget.Settings, notificationTarget(Notifications.TAB_SETTINGS))
        assertEquals(NotificationTarget.ChargeHistory, notificationTarget(Notifications.TAB_CHARGE_HISTORY))
        assertEquals(settingsPage, NotificationTarget.Settings.page)
        assertEquals(settingsPage, NotificationTarget.ChargeHistory.page)
    }

    @Test fun unknownOrMissingTabStaysPut() {
        assertNull(notificationTarget(null))
        assertNull(notificationTarget("unknown"))
    }
}
