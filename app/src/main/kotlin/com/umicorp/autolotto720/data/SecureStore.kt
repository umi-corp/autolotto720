package com.umicorp.autolotto720.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.umicorp.autolotto720.charge.Attempt
import com.umicorp.autolotto720.charge.AttemptState
import com.umicorp.autolotto720.charge.ChargeCodec
import com.umicorp.autolotto720.charge.ChargeData
import com.umicorp.autolotto720.charge.DEFAULT_CHARGE_AMOUNT
import com.umicorp.autolotto720.support.newSupportKey
import java.time.LocalDate

/**
 * 보안저장 키 문자열 — Flutter `SecureStorageService`와 1:1.
 * 오타 방지용 단일 출처. 백그라운드(AlarmManager 리시버)가 raw 문자열로 읽는 키도 전부 여기서 나온다.
 */
object SecureKeys {
    const val USER_ID = "dhlottery_user_id"
    const val PASSWORD = "dhlottery_password"
    const val AUTO_ENABLED = "auto_purchase_enabled"
    const val AUTO_GAMES = "auto_games"
    const val AUTO_PURCHASE_DAY = "auto_purchase_day"
    const val AUTO_PURCHASE_HOUR = "auto_purchase_hour"
    const val AUTO_PURCHASE_MINUTE = "auto_purchase_minute"
    const val LANGUAGE = "app_language"
    const val BALANCE_ALERT_ENABLED = "balance_alert_enabled"
    const val BALANCE_ALERT_THRESHOLD = "balance_alert_threshold"
    const val BALANCE_ALERT_LAST_DATE = "balance_alert_last_date"

    /** "번호" 탭 설정(NumberConfig720 JSON) — 5슬롯 sealed 상태·폴백정책·schemaVersion·revision. */
    const val NUMBER_CONFIG = "number_config"

    /** 네이티브 전용(Flutter에 없던 키) — 자동구매 중복 결제 방지용 마지막 구매 회차. ALL(이관 목록) 미포함. */
    const val LAST_PURCHASED_ROUND = "last_purchased_round"

    /** [LAST_PURCHASED_ROUND]를 기록한 계정 ID — 계정 전환 시 남의 회차 가드로 막히지 않게 스코프를 준다. ALL 미포함. */
    const val LAST_PURCHASE_OWNER = "last_purchase_owner"

    const val DAILY_BUDGET = "daily_budget"
    const val WEEKLY_BUDGET = "weekly_budget"
    /** 지출 원장(JSON): 시도별 {round, epochDay, amount}. 7일 초과 항목은 기록 시 정리. */
    const val SPEND_LEDGER = "spend_ledger"
    /** connPro 진입 직전 선기록 — {round, epochDay, amount}. 미결 잔존 시 해당 회차 재결제 차단.
     *  ponytail: 계정 스코프 없음 — 멀티계정에서 A의 미결 PENDING이 B의 같은 회차 구매를 과차단할 수 있으나
     *  무결제(안전측)라 수용. 빈발 시 userId를 넣어 계정 일치 시에만 차단으로 승급. */
    const val PENDING_PURCHASE = "pending_purchase"
    /** 예약 구매 진행 기록(JSON, com.umicorp.autolotto720.SetProgress). 재실행 알림 전용. ALL 미포함. */
    const val SET_PROGRESS = "set_purchase_progress"

    const val LAST_AUTO_RUN = "last_auto_run"

    /** 네이티브 전용 — 문의 게시판 기기 키(로그 금지)와 상태 "확인 필요". ALL(이관 목록) 미포함. */
    const val SUPPORT_KEY = "support_key"
    const val SUPPORT_CHECK_NEEDED = "support_check_needed"

    /** 예치금 자동 충전. 비밀번호(로그 금지)·설정·기록·시도 몫. ALL 미포함. */
    const val CHARGE_PIN = "charge_pin"
    const val CHARGE_ENABLED = "charge_enabled"
    const val CHARGE_AMOUNT = "charge_amount"
    const val CHARGE_CONSENT_VERSION = "charge_consent_version"
    const val CHARGE_CONSENT_AT = "charge_consent_at"
    const val CHARGE_PAUSED = "charge_paused"
    const val CHARGE_OWNER = "charge_owner"
    const val CHARGE_RECORDS = "charge_records"
    const val CHARGE_ATTEMPT_ROUND = "charge_attempt_round"
    const val CHARGE_ATTEMPT_DATE = "charge_attempt_date"
    const val CHARGE_ATTEMPT_STATE = "charge_attempt_state"
    const val CHARGE_ATTEMPT_RECORD = "charge_attempt_record"
    const val CHARGE_ATTEMPT_CONFIRM = "charge_attempt_confirm"
    const val CHARGE_ATTEMPT_OWNER = "charge_attempt_owner"

    /** 마이그레이션·일괄 처리용 전체 키 목록. */
    val ALL = listOf(
        USER_ID, PASSWORD, AUTO_ENABLED, AUTO_GAMES, NUMBER_CONFIG,
        AUTO_PURCHASE_DAY, AUTO_PURCHASE_HOUR, AUTO_PURCHASE_MINUTE, LANGUAGE,
        BALANCE_ALERT_ENABLED, BALANCE_ALERT_THRESHOLD, BALANCE_ALERT_LAST_DATE,
        DAILY_BUDGET, WEEKLY_BUDGET, SPEND_LEDGER, PENDING_PURCHASE,
    )
}

/**
 * 보안저장소 (자격증명·자동구매설정·수동번호·알림설정 영속화) — Flutter `SecureStorageService` 포트.
 *
 * 영속 진실의 출처. EncryptedSharedPreferences(Android Keystore 암호화)를 쓴다:
 * MasterKey=AES256_GCM, 키=AES256_SIV, 값=AES256_GCM.
 *
 * Flutter와 1:1 충실도 규칙:
 * - 모든 값을 **문자열**로 저장(불리언="true"/"false", 정수=10진 문자열). 원본 flutter_secure_storage가
 *   문자열만 저장했고, 백그라운드가 raw 키로 읽어 같은 방식으로 파싱하던 패턴을 그대로 유지하기 위함.
 * - 기본값/파싱 규칙도 원본 getter와 동일(미설정 시 day=5(금, 판매개시 다음날·지정번호 선점 최적), hour=9, minute=0, threshold=5000,
 *   language="system" 등).
 *
 * 백그라운드 리시버도 같은 `Context`로 인스턴스를 만들어 직접 읽는다(원본의 백그라운드 isolate 직접읽기 패턴 유지).
 */
class SecureStore internal constructor(context: Context, preferences: SharedPreferences?) {
    constructor(context: Context) : this(context, null)

    private val appContext = context.applicationContext

    private val prefs: SharedPreferences = preferences ?: retryOnce { createPrefs(PREFS_FILE) }

    /**
     * Keystore 일시 오류 방어 — 1회 재시도(100ms) 후 재실패는 그대로 던진다(조용한 기본값 위장 금지).
     * 근거: 645 제보 증상이 다음 실행에서 자가복구됨 = transient. 영속 keyset 손상 복구(파일 리셋 =
     * 자격증명 파괴)는 범위 밖. 읽기·생성은 멱등이라 광범위 재시도가 무해하다.
     */
    private fun <T> retryOnce(block: () -> T): T = try {
        block()
    } catch (e: Exception) {
        Thread.sleep(100)
        block()
    }

    // MasterKey 생성도 Keystore 접근이라 재시도 경계 안에 둔다.
    @Suppress("DEPRECATION") // security-crypto는 deprecated지만 표준·동작 (DESIGN §6). 제거 시 Tink/Keystore.
    private fun createPrefs(fileName: String): SharedPreferences = EncryptedSharedPreferences.create(
        appContext,
        fileName,
        MasterKey.Builder(appContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    /** 모든 getter의 단일 읽기 경로 — 복호화 일시 실패 1회 재시도, throw 계약 유지. */
    private fun read(key: String): String? = retryOnce { prefs.getString(key, null) }

    // === 계정 ===

    fun saveCredentials(userId: String, password: String) {
        // money-path: commit()으로 즉시 디스크 영속화 (원본 await write 의미 유지, 로그인 직후 강제종료에도 자격증명 보존).
        prefs.edit()
            .putString(SecureKeys.USER_ID, userId)
            .putString(SecureKeys.PASSWORD, password)
            .commit()
    }

    fun getCredentials(): Credentials = Credentials(
        userId = read(SecureKeys.USER_ID),
        password = read(SecureKeys.PASSWORD),
    )

    fun hasCredentials(): Boolean {
        val c = getCredentials()
        return c.userId != null && c.password != null
    }

    fun deleteCredentials() {
        prefs.edit()
            .remove(SecureKeys.USER_ID)
            .remove(SecureKeys.PASSWORD)
            .commit()
    }

    // === 자동 구매 설정 ===

    fun setAutoEnabled(enabled: Boolean) = putString(SecureKeys.AUTO_ENABLED, enabled.toString())

    fun getAutoEnabled(): Boolean = read(SecureKeys.AUTO_ENABLED) == "true"

    fun setAutoGames(games: Int) = putString(SecureKeys.AUTO_GAMES, games.toString())

    /** int.tryParse(val ?? '') ?? 0 와 동일. */
    fun getAutoGames(): Int = read(SecureKeys.AUTO_GAMES)?.toIntOrNull() ?: 0

    // === "번호" 탭 설정 (NumberConfig720 JSON) ===

    /** committed 5슬롯+폴백정책+revision JSON 저장. 저장은 구매를 무장하지 않는다(게이트·동의 별개).
     *  money-path: commit() 반환으로 영속 성공 확인 — 호출부가 실패 시 StateFlow/saved를 낙관 갱신하지 않게 한다. */
    fun setNumberConfig(json: String): Boolean = prefs.edit().putString(SecureKeys.NUMBER_CONFIG, json).commit()

    /** 저장된 JSON(없으면 null → 마이그레이션/기본값 폴백). 파싱·sanitize는 [NumberConfig720.fromJson]. */
    fun getNumberConfig(): String? = read(SecureKeys.NUMBER_CONFIG)

    // === 구매 시간 설정 ===

    /** 구매 요일 (1=월 ~ 7=일). */
    fun setAutoPurchaseDay(day: Int) = putString(SecureKeys.AUTO_PURCHASE_DAY, day.toString())

    fun getAutoPurchaseDay(): Int = read(SecureKeys.AUTO_PURCHASE_DAY)?.toIntOrNull() ?: 5

    fun setAutoPurchaseHour(hour: Int) = putString(SecureKeys.AUTO_PURCHASE_HOUR, hour.toString())

    fun getAutoPurchaseHour(): Int = read(SecureKeys.AUTO_PURCHASE_HOUR)?.toIntOrNull() ?: 9

    fun setAutoPurchaseMinute(minute: Int) = putString(SecureKeys.AUTO_PURCHASE_MINUTE, minute.toString())

    fun getAutoPurchaseMinute(): Int = read(SecureKeys.AUTO_PURCHASE_MINUTE)?.toIntOrNull() ?: 0

    // === 언어 설정 ===

    fun setLanguage(lang: String) = putString(SecureKeys.LANGUAGE, lang)

    fun getLanguage(): String = read(SecureKeys.LANGUAGE) ?: "system"

    // === 잔액 부족 알림 ===

    fun setBalanceAlertEnabled(enabled: Boolean) = putString(SecureKeys.BALANCE_ALERT_ENABLED, enabled.toString())

    fun getBalanceAlertEnabled(): Boolean = read(SecureKeys.BALANCE_ALERT_ENABLED) == "true"

    fun setBalanceAlertThreshold(threshold: Int) = putString(SecureKeys.BALANCE_ALERT_THRESHOLD, threshold.toString())

    fun getBalanceAlertThreshold(): Int =
        read(SecureKeys.BALANCE_ALERT_THRESHOLD)?.toIntOrNull() ?: 5000

    fun setBalanceAlertLastDate(date: String) = putString(SecureKeys.BALANCE_ALERT_LAST_DATE, date)

    fun getBalanceAlertLastDate(): String? = read(SecureKeys.BALANCE_ALERT_LAST_DATE)

    // === 자동구매 멱등 가드 ===

    /** 구매 성공 직후 기록(commit) — Worker 재실행 시 같은 회차 중복 결제 방지. */
    fun setLastPurchasedRound(round: Int) = putString(SecureKeys.LAST_PURCHASED_ROUND, round.toString())

    fun getLastPurchasedRound(): Int = read(SecureKeys.LAST_PURCHASED_ROUND)?.toIntOrNull() ?: 0

    /** [LAST_PURCHASED_ROUND]를 기록한 계정 — 회차 가드를 계정 스코프(AppContainer.accountScopedRound)로 판정. */
    fun getLastPurchaseOwner(): String? = read(SecureKeys.LAST_PURCHASE_OWNER)

    /**
     * (회차, 소유 계정)을 **한 Editor·한 commit()으로 원자 저장** — 부분 기록(회차만/소유만) 방지.
     * commit() 반환값을 그대로 돌려주어(비동기 apply 아님) 호출부가 영속 성공을 확인할 수 있게 한다.
     */
    fun setLastPurchase(round: Int, userId: String): Boolean =
        prefs.edit()
            .putString(SecureKeys.LAST_PURCHASED_ROUND, round.toString())
            .putString(SecureKeys.LAST_PURCHASE_OWNER, userId)
            .commit()

    // === 예산 한도 (사용자 설정, 원 단위) ===

    /** money-path: commit() 반환으로 영속 성공 확인 — false면 호출부가 StateFlow를 낙관 갱신하지 않는다. */
    fun setDailyBudget(won: Int): Boolean = prefs.edit().putString(SecureKeys.DAILY_BUDGET, won.toString()).commit()
    fun getDailyBudget(): Int = read(SecureKeys.DAILY_BUDGET)?.toIntOrNull() ?: 5000

    /** money-path: commit() 반환으로 영속 성공 확인 — false면 호출부가 StateFlow를 낙관 갱신하지 않는다. */
    fun setWeeklyBudget(won: Int): Boolean = prefs.edit().putString(SecureKeys.WEEKLY_BUDGET, won.toString()).commit()
    fun getWeeklyBudget(): Int = read(SecureKeys.WEEKLY_BUDGET)?.toIntOrNull() ?: 5000

    // === 지출 원장 / PENDING ===

    fun getSpendLedger(): String? = read(SecureKeys.SPEND_LEDGER)
    fun setSpendLedger(json: String): Boolean = prefs.edit().putString(SecureKeys.SPEND_LEDGER, json).commit()

    /** 지출을 원장에 더하고 7일 초과 정리 후 저장. commit 성공 여부 반환(성공·부분·결과불명 공통). */
    fun recordSpend(round: Int, today: Long, amount: Int): Boolean {
        val next = BudgetGuard.record(BudgetGuard.parseLedger(getSpendLedger()), SpendEntry(round, today, amount), today)
        return setSpendLedger(BudgetGuard.toJson(next))
    }

    fun getPendingPurchase(): String? = read(SecureKeys.PENDING_PURCHASE)
    /** money-path: commit() 반환으로 영속 성공 확인 — false면 호출부가 결제에 진입하지 않는다. */
    fun setPendingPurchase(json: String): Boolean = prefs.edit().putString(SecureKeys.PENDING_PURCHASE, json).commit()
    /** money-path: commit() 반환으로 해제 성공을 확인 — false면 PENDING이 디스크에 남아 호출부가 "해소됨"으로 보고하면 안 된다. */
    fun clearPendingPurchase(): Boolean = prefs.edit().remove(SecureKeys.PENDING_PURCHASE).commit()

    /**
     * 세트 1개의 결제 뒤 기록을 **한 Editor·한 commit()으로** 쓴다: 회차 가드([setLastPurchase]와 같은 키) +
     * 원장 [amount] + PENDING([pending], null이면 삭제) + 진행 기록([progress], null이면 그대로).
     * false면 아무것도 쓰이지 않았다 — 기존 PENDING이 백업 가드로 남는다.
     */
    fun recordSet(round: Int, owner: String, epochDay: Long, amount: Int, pending: String?, progress: String?): Boolean {
        val ledger = BudgetGuard.record(BudgetGuard.parseLedger(getSpendLedger()), SpendEntry(round, epochDay, amount), epochDay)
        val e = prefs.edit()
            .putString(SecureKeys.LAST_PURCHASED_ROUND, round.toString())
            .putString(SecureKeys.LAST_PURCHASE_OWNER, owner)
            .putString(SecureKeys.SPEND_LEDGER, BudgetGuard.toJson(ledger))
        if (pending == null) e.remove(SecureKeys.PENDING_PURCHASE) else e.putString(SecureKeys.PENDING_PURCHASE, pending)
        if (progress != null) e.putString(SecureKeys.SET_PROGRESS, progress)
        return e.commit()
    }

    fun getSetProgress(): String? = read(SecureKeys.SET_PROGRESS)

    fun clearSetProgress(): Boolean = prefs.edit().remove(SecureKeys.SET_PROGRESS).commit()

    fun getLastAutoRun(): AutoRunRecord? = AutoRunRecord.fromJson(read(SecureKeys.LAST_AUTO_RUN))

    fun setLastAutoRun(record: AutoRunRecord): Boolean =
        prefs.edit().putString(SecureKeys.LAST_AUTO_RUN, record.toJson()).commit()

    // === 문의 게시판 ===

    fun getSupportKey(): String? = read(SecureKeys.SUPPORT_KEY)

    fun getSupportCheckNeeded(): Boolean = read(SecureKeys.SUPPORT_CHECK_NEEDED) == "true"

    fun setSupportCheckNeeded(v: Boolean) = putString(SecureKeys.SUPPORT_CHECK_NEEDED, v.toString())

    /** "문의"를 누를 때: 키가 없으면 만들고 "확인 필요"를 켠다. 연속 탭에도 키는 하나. */
    @Synchronized
    fun startSupportInquiry(): String {
        val key = getSupportKey() ?: newSupportKey()
        prefs.edit()
            .putString(SecureKeys.SUPPORT_KEY, key)
            .putString(SecureKeys.SUPPORT_CHECK_NEEDED, "true")
            .commit()
        return key
    }

    // === 예치금 자동 충전 ===

    /** 충전 상태 전체(비밀번호 포함 — 로그 금지). */
    fun readCharge(): ChargeData = synchronized(CHARGE_LOCK) { readChargeUnlocked() }

    /**
     * 충전 상태 읽기-수정-쓰기의 단일 경로. 워커와 화면이 서로 다른 인스턴스를 쓰므로 동반 객체 락으로 직렬화하고,
     * 바뀐 키 전부를 한 번의 commit으로 쓴다. commit 실패는 던진다(돈 경로에서 조용한 실패 금지).
     */
    fun updateCharge(change: (ChargeData) -> ChargeData): ChargeData = synchronized(CHARGE_LOCK) {
        val next = change(readChargeUnlocked())
        val e = prefs.edit()
        fun put(key: String, value: String?) { if (value == null) e.remove(key) else e.putString(key, value) }
        put(SecureKeys.CHARGE_PIN, next.pin)
        put(SecureKeys.CHARGE_ENABLED, next.enabled.toString())
        put(SecureKeys.CHARGE_AMOUNT, next.amount.toString())
        put(SecureKeys.CHARGE_CONSENT_VERSION, next.consentVersion.toString())
        put(SecureKeys.CHARGE_CONSENT_AT, next.consentAt)
        put(SecureKeys.CHARGE_PAUSED, next.paused.toString())
        put(SecureKeys.CHARGE_OWNER, next.owner)
        put(SecureKeys.CHARGE_RECORDS, ChargeCodec.encode(next.records))
        put(SecureKeys.CHARGE_ATTEMPT_ROUND, next.attempt?.round?.toString())
        put(SecureKeys.CHARGE_ATTEMPT_DATE, next.attempt?.date?.toString())
        put(SecureKeys.CHARGE_ATTEMPT_STATE, next.attempt?.state?.name)
        put(SecureKeys.CHARGE_ATTEMPT_RECORD, next.attempt?.recordId?.toString())
        put(SecureKeys.CHARGE_ATTEMPT_CONFIRM, next.attempt?.confirmTapped?.toString())
        put(SecureKeys.CHARGE_ATTEMPT_OWNER, next.attempt?.owner)
        check(e.commit()) { "charge_commit_failed" }
        next
    }

    /** 충전 도중 매 탭 전 확인: 켜져 있고 비밀번호가 있고 같은 계정인가(비밀번호는 복호화하지 않는다). */
    fun chargeStillOn(owner: String): Boolean = synchronized(CHARGE_LOCK) {
        read(SecureKeys.CHARGE_ENABLED) == "true" && read(SecureKeys.CHARGE_OWNER) == owner && prefs.contains(SecureKeys.CHARGE_PIN)
    }

    private fun readChargeUnlocked() = ChargeData(
        pin = read(SecureKeys.CHARGE_PIN),
        enabled = read(SecureKeys.CHARGE_ENABLED) == "true",
        amount = read(SecureKeys.CHARGE_AMOUNT)?.toIntOrNull() ?: DEFAULT_CHARGE_AMOUNT,
        consentVersion = read(SecureKeys.CHARGE_CONSENT_VERSION)?.toIntOrNull() ?: 0,
        consentAt = read(SecureKeys.CHARGE_CONSENT_AT),
        paused = read(SecureKeys.CHARGE_PAUSED) == "true",
        owner = read(SecureKeys.CHARGE_OWNER),
        records = ChargeCodec.decode(read(SecureKeys.CHARGE_RECORDS)),
        attempt = readAttempt(),
    )

    private fun readAttempt(): Attempt? {
        val round = read(SecureKeys.CHARGE_ATTEMPT_ROUND)?.toIntOrNull() ?: return null
        val date = read(SecureKeys.CHARGE_ATTEMPT_DATE)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
        val state = read(SecureKeys.CHARGE_ATTEMPT_STATE)?.let { runCatching { AttemptState.valueOf(it) }.getOrNull() } ?: return null
        val recordId = read(SecureKeys.CHARGE_ATTEMPT_RECORD)?.toLongOrNull() ?: return null
        return Attempt(
            round, date, state, recordId,
            owner = read(SecureKeys.CHARGE_ATTEMPT_OWNER),
            confirmTapped = read(SecureKeys.CHARGE_ATTEMPT_CONFIRM) == "true",
        )
    }

    // === 전체 초기화 ===

    fun clearAll() = synchronized(CHARGE_LOCK) {
        prefs.edit().clear().commit()
    }

    private fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).commit()
    }

    /** Flutter의 record `({String? userId, String? password})` 대응. */
    data class Credentials(val userId: String?, val password: String?)

    private companion object {
        const val PREFS_FILE = "autolotto720_secure_prefs"

        // 충전 상태 읽기-수정-쓰기 직렬화(인스턴스가 여럿이라 동반 객체 락).
        val CHARGE_LOCK = Any()
    }
}
