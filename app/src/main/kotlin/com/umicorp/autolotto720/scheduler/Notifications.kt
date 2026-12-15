package com.umicorp.autolotto720.scheduler

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.umicorp.autolotto720.MainActivity
import com.umicorp.autolotto720.R
import com.umicorp.autolotto720.data.Rank720
import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.data.lumpPrize
import java.time.LocalDate
import java.util.Locale

/**
 * 백그라운드 알림 (원본 `SchedulerService.showNotification` 포트).
 *
 * 이 파일의 문구는 하드코딩 한국어 — 원본 `scheduler_service.dart`/`balance_alert_service.dart`와 동일(DESIGN §3).
 * 자동 충전 알림(`ChargeNotifier`, 채널 `auto_charge`)과 예약 구매의 세트 결과·예산 알림은 저장된 앱 언어로 리소스 문구를 고른다.
 * 기본 채널은 원본 `autolotto_channel`("AutoLotto 알림", importance HIGH)과 1:1.
 *
 * 알림 ID(원본과 동일): 자동구매 성공=1, 결과확인=2, 잔액부족=50, 자동 충전=60, 재등록실패=98, 오류=99.
 */
object Notifications {

    /** 브랜드 그린(Task10 리시드 0xFF1B7F4B) — 작은 아이콘·앱 이름 액센트 색상 (아이콘 아트 자체는 기존 ic_launcher 유지). */
    private const val BRAND_GREEN = 0xFF0E9E57.toInt() // Neon Vault primary(에메랄드)와 일치

    private const val CHANNEL_ID = "autolotto720_channel"
    private const val CHANNEL_NAME = "AutoLotto720 알림"
    private const val CHANNEL_DESC = "로또 구매/당첨 알림"

    /** 알림 탭 시 이동할 탭 — MainActivity 인텐트 extra 계약. */
    const val EXTRA_TAB = "navigate_tab"
    const val TAB_HISTORY = "history"
    const val TAB_SETTINGS = "settings"

    /** 설정 탭으로 가서 충전 기록 시트를 연다(자동 충전 알림). */
    const val TAB_CHARGE_HISTORY = "charge_history"

    /** 설정 탭으로 가서 예산 한도 섹션까지 스크롤한다(예약 구매 예산 초과 알림). */
    const val TAB_BUDGET = "budget"

    /**
     * 알림 표시. 본문이 여러 줄이므로 BigTextStyle로 전체 노출(원본 flutter_local_notifications가
     * 멀티라인 body를 그대로 보여준 동작과 동등).
     *
     * POST_NOTIFICATIONS(API33+) 미허용 시 시스템이 조용히 무시한다 — 권한 요청 UI는 다음 슬라이스(설정/홈).
     */
    fun show(
        context: Context,
        title: String,
        body: String,
        id: Int,
        tab: String? = null,
        channelId: String = CHANNEL_ID,
        channelName: String = CHANNEL_NAME,
    ) {
        ensureChannel(context, channelId, channelName)
        // 탭 시 앱 실행(+지정 탭 이동). contentIntent가 없으면 알림을 눌러도 아무 일도 없다(사용자 피드백).
        val contentIntent = PendingIntent.getActivity(
            context,
            id,
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                tab?.let { putExtra(EXTRA_TAB, it) }
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, channelId)
            .setContentIntent(contentIntent)
            .setSmallIcon(R.mipmap.ic_launcher) // 원본도 @mipmap/ic_launcher를 알림 아이콘으로 사용
            .setColor(BRAND_GREEN) // 작은 아이콘/앱 이름 액센트에 브랜드 그린 적용
            .setColorized(false)
            // adaptive-icon XML은 decodeResource로 디코드 불가(null) → 풀사이즈 래스터 로고 사용
            // (런처 전경은 오버스캔용 45% 축소본이라 largeIcon에선 콘텐츠가 너무 작게 보임)
            .setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.splash_logo))
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(id, notification)
    }

    /** 이미 있는 채널이면 이름만 갱신된다(언어가 바뀐 뒤 채널 이름도 따라간다). */
    private fun ensureChannel(context: Context, channelId: String, channelName: String) {
        val channel = NotificationChannel(channelId, channelName, NotificationManager.IMPORTANCE_HIGH).apply {
            if (channelId == CHANNEL_ID) description = CHANNEL_DESC
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /** 천단위 콤마 — 원본 `_formatPrize`/`_formatNumber`의 수동 콤마 삽입과 동일(로케일 고정 콤마). */
    fun formatThousands(n: Long): String = String.format(Locale.US, "%,d", n)

    /**
     * 연금복권720+ 등수 → 한글 라벨(DESIGN §연금복권720+ 룰). PENDING(추첨 대기)은 CheckResultWorker가
     * [com.umicorp.autolotto720.data.RankChecker720]로 로컬 재계산해 넘기므로 알림에는 사실상 등장하지 않는다.
     */
    fun rank720Label(rank: Rank720): String = when (rank) {
        Rank720.FIRST -> "1등"
        Rank720.SECOND -> "2등"
        Rank720.THIRD -> "3등"
        Rank720.FOURTH -> "4등"
        Rank720.FIFTH -> "5등"
        Rank720.SIXTH -> "6등"
        Rank720.SEVENTH -> "7등"
        Rank720.BONUS -> "보너스"
        Rank720.NONE -> "미당첨"
        Rank720.PENDING -> "추첨 대기"
    }

    /** 3~7등 알림 문구용 라벨 — 금액은 [lumpPrize](data)가 단일 출처, 동기화는 NotificationsPrizeTableTest가 핀. */
    private val lumpPrizeTexts: Map<Rank720, String> = mapOf(
        Rank720.THIRD to "100만원",
        Rank720.FOURTH to "10만원",
        Rank720.FIFTH to "5만원",
        Rank720.SIXTH to "5천원",
        Rank720.SEVENTH to "1천원",
    )

    /** 등수 → 당첨금 표기. 1·2등·보너스는 연금식("월 …×N년" 고정액), 3~7등은 고정 일시금, 그 외는 빈 문자열. */
    fun rank720PrizeText(rank: Rank720): String = when (rank) {
        Rank720.FIRST -> "월 700만원×20년"
        Rank720.SECOND, Rank720.BONUS -> "월 100만원×10년"
        Rank720.NONE, Rank720.PENDING -> ""
        else -> lumpPrizeTexts[rank] ?: ""
    }

    /**
     * 등수 → 일시금(원). 3~7등만 단일 총액 합산 대상(1·2등·보너스는 연금식이라 0).
     * [lumpPrize](data 단일 출처)에서 파생 — 내역 파싱과 알림 총액이 같은 표를 읽어 어긋나지 않는다.
     */
    fun lumpSumPrizeOf(rank: Rank720): Long = rank.lumpPrize
}

/**
 * 잔액 부족 체크·알림 (원본 `BalanceAlertService.checkAndNotify` 포트).
 *
 * 임계값 비교 + 같은 날 중복 방지(last_date) + 부족 시 알림. 백그라운드(구매 후 잔액 체크)와
 * 앱 내(자동로그인 직후) 양쪽에서 호출된다 — 원본과 동일.
 */
object BalanceAlert {

    private const val NOTIF_ID = 50

    /**
     * 잔액을 체크하고 임계값 이하면 알림(같은 날 1회). 실패는 원본처럼 조용히 삼킨다.
     * @param balance 현재 잔액
     * @param enabled null이면 SecureStore에서 읽음
     * @param threshold null이면 SecureStore에서 읽음
     */
    fun checkAndNotify(context: Context, balance: Int, enabled: Boolean? = null, threshold: Int? = null) {
        try {
            val store = SecureStore(context)
            val isEnabled = enabled ?: store.getBalanceAlertEnabled()
            if (!isEnabled) return

            val thresh = threshold ?: store.getBalanceAlertThreshold()
            if (balance > thresh) return

            // 같은 날 중복 알림 방지 (yyyy-MM-dd)
            val today = LocalDate.now().toString()
            if (store.getBalanceAlertLastDate() == today) return
            store.setBalanceAlertLastDate(today)

            Notifications.show(
                context,
                title = "💰 잔액 부족",
                body = "예치금 잔액이 ${Notifications.formatThousands(balance.toLong())}원입니다. 충전이 필요합니다.",
                id = NOTIF_ID,
                tab = Notifications.TAB_SETTINGS, // 충전/임계값 UI가 설정 탭에 있음
            )
        } catch (_: Exception) {
            // 원본 debugPrint 후 무시와 동일 (백그라운드 알림 실패가 본 작업을 막지 않도록)
        }
    }
}
