package com.umicorp.autolotto720.ui.util

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

internal fun notificationsEnabled(context: Context): Boolean =
    NotificationManagerCompat.from(context).areNotificationsEnabled()

internal fun openAppNotificationSettings(context: Context) {
    context.launchActivitySafely(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
    )
}

internal fun canAskNotificationPermission(sdkInt: Int, permissionGranted: Boolean): Boolean =
    sdkInt >= Build.VERSION_CODES.TIRAMISU && !permissionGranted

/**
 * 영구 거부 상태에서는 시스템이 대화상자 없이 거부를 돌려주고 요청 전후 모두 근거 안내 대상이 아니다.
 * 사용자가 대화상자에서 직접 거부하면 근거 안내 값이 요청 전후로 달라진다.
 */
internal fun shouldOpenSettingsAfterDenial(granted: Boolean, rationaleBefore: Boolean, rationaleAfter: Boolean): Boolean =
    !granted && !rationaleBefore && !rationaleAfter
