package com.umicorp.autolotto720.ui.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

/**
 * Activity가 아닌 Context에서 startActivity 호출 시의 크래시를 막는 안전 런처.
 *
 * 언어를 system이 아닌 값으로 바꾸면 [com.umicorp.autolotto720.ui.LocalizedApp]이 `createConfigurationContext`로
 * 만든 **비-Activity Context**를 LocalContext로 주입한다. 그 컨텍스트로 `startActivity`를
 * `FLAG_ACTIVITY_NEW_TASK` 없이 호출하면 AndroidRuntimeException으로 죽는다(충전/오픈소스/후원/배터리/정확알람).
 *
 * 실제 Activity를 찾으면 그대로(태스크 유지), 못 찾으면 NEW_TASK를 붙여 실행한다. 처리할 액티비티가
 * 없으면(예: 일부 기기의 배터리 최적화 인텐트) 조용히 무시한다.
 */
fun Context.launchActivitySafely(intent: Intent) {
    val activity = findActivity()
    try {
        if (activity != null) {
            activity.startActivity(intent)
        } else {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    } catch (e: Exception) {
        // 처리 가능한 Activity가 없음 — 원본 url_launcher/Intent도 동일 상황에선 아무 동작 안 함.
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** 런타임 권한과 앱 알림 토글을 모두 반영한다(API 33+에서 권한이 없으면 false). */
internal fun notificationsEnabled(context: Context): Boolean =
    NotificationManagerCompat.from(context).areNotificationsEnabled()

internal fun openAppNotificationSettings(context: Context) {
    context.launchActivitySafely(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
    )
}

/** 시스템 권한 대화상자로 알림을 켤 수 있는가. 아니면(권한은 있는데 앱 알림이 꺼짐, API 32 이하) 시스템 알림 설정으로 보낸다. */
internal fun canAskNotificationPermission(sdkInt: Int, permissionGranted: Boolean): Boolean =
    sdkInt >= Build.VERSION_CODES.TIRAMISU && !permissionGranted

/** 거부 응답 뒤 근거 안내 대상도 아니면 시스템이 대화상자를 더는 띄우지 않는다(영구 거부). */
internal fun shouldOpenSettingsAfterDenial(granted: Boolean, showRationale: Boolean): Boolean =
    !granted && !showRationale
