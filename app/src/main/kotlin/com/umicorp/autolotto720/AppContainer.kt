package com.umicorp.autolotto720

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.umicorp.autolotto720.charge.AutoChargeStep
import com.umicorp.autolotto720.charge.CHARGE_NOTICE_VERSION
import com.umicorp.autolotto720.charge.ChargeData
import com.umicorp.autolotto720.charge.ChargeSite
import com.umicorp.autolotto720.charge.ChargeView
import com.umicorp.autolotto720.charge.clearChargeWebData
import com.umicorp.autolotto720.data.BudgetGuard
import com.umicorp.autolotto720.data.FallbackPolicy
import com.umicorp.autolotto720.data.LEDGER_ZONE
import com.umicorp.autolotto720.data.Ledger
import com.umicorp.autolotto720.data.LedgerLock
import com.umicorp.autolotto720.data.LedgerStore
import com.umicorp.autolotto720.data.LedgerSync
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.data.Slot720
import com.umicorp.autolotto720.data.SpendEntry
import com.umicorp.autolotto720.data.Ticket720
import com.umicorp.autolotto720.dhlottery.AuthService
import com.umicorp.autolotto720.dhlottery.DhlotteryException
import com.umicorp.autolotto720.dhlottery.DhlotterySession
import com.umicorp.autolotto720.dhlottery.Feature720
import com.umicorp.autolotto720.dhlottery.HistoryService720
import com.umicorp.autolotto720.dhlottery.LedgerService720
import com.umicorp.autolotto720.dhlottery.PurchaseResult720
import com.umicorp.autolotto720.dhlottery.PurchaseService720
import com.umicorp.autolotto720.dhlottery.ResultService720
import com.umicorp.autolotto720.dhlottery.Round720
import com.umicorp.autolotto720.dhlottery.resolveUnresolved
import com.umicorp.autolotto720.scheduler.AlarmScheduler
import com.umicorp.autolotto720.scheduler.BalanceAlert
import com.umicorp.autolotto720.scheduler.PurchaseLock
import com.umicorp.autolotto720.support.SupportApi
import com.umicorp.autolotto720.support.SupportState
import com.umicorp.autolotto720.support.boardLang
import com.umicorp.autolotto720.support.deviceLabel
import com.umicorp.autolotto720.support.nextSupportState
import com.umicorp.autolotto720.support.shouldCheckSupport
import com.umicorp.autolotto720.support.supportBoardUrl
import com.umicorp.autolotto720.update.AppUpdater
import com.umicorp.autolotto720.update.UpdateInfo
import java.io.File
import com.umicorp.autolotto720.ui.vm.HistoryViewModel
import com.umicorp.autolotto720.ui.vm.HomeViewModel
import com.umicorp.autolotto720.ui.vm.PurchaseSetupViewModel
import com.umicorp.autolotto720.ui.vm.SettingsViewModel
import com.umicorp.autolotto720.util.OnceGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

/**
 * 앱 스코프 컴포지션 루트 (원본 Riverpod `ProviderScope` + 전역 프로바이더 대응).
 *
 * 두 가지를 한곳에 모은다:
 *  1) **공유 서비스** — 로그인 세션을 앱 전역에서 공유하기 위한 단일 [DhlotterySession]/[AuthService]/
 *     [SecureStore]/[AlarmScheduler]. (백그라운드 Worker는 자체 세션을 쓴다 — 이미 구현됨.)
 *  2) **공유 반응형 상태** — 화면 간(홈↔설정 등) 즉시 동기화되어야 하는 값들의 단일 출처(StateFlow).
 *     원본 전역 프로바이더(isLoggedIn/balance/autoEnabled/...)와 1:1.
 *
 * 중앙 설계 사실(이중 상태): 설정 변경은 **StateFlow(UI 반응) + SecureStore(영속) 양쪽**에 써야 한다.
 * 백그라운드 알람 콜백은 위젯/플로우 접근 없이 SecureStore를 raw 키로 직접 읽으므로, 백그라운드가
 * 필요로 하는 값은 반드시 SecureStore에도 영속해야 한다. 그 양방향 쓰기를 이 클래스의 setter들이 일원화한다.
 */
class AppContainer(context: Context) {

    private val appContext: Context = context.applicationContext

    // === 공유 서비스 ===
    val store = SecureStore(appContext)
    val session = DhlotterySession()
    val auth = AuthService(session)
    val scheduler = AlarmScheduler(appContext)

    // === 720 서비스 ===
    val resultService720 = ResultService720()
    val historyService720 = HistoryService720(session, resultService720)
    val ledgerStore = LedgerStore(File(appContext.filesDir, "ledger"), "720")

    // === 공유 반응형 상태 (원본 전역 프로바이더와 1:1) ===
    private val _isLoggedIn = MutableStateFlow(false)
    val isLoggedIn: StateFlow<Boolean> = _isLoggedIn.asStateFlow()

    /** null = 아직 모름(미로그인·조회 실패). 실패를 0으로 위장하면 허위 "잔액 부족" 알림이 나간다. */
    private val _balance = MutableStateFlow<Int?>(null)
    val balance: StateFlow<Int?> = _balance.asStateFlow()

    private val _autoEnabled = MutableStateFlow(false)
    val autoEnabled: StateFlow<Boolean> = _autoEnabled.asStateFlow()

    private val _autoGames = MutableStateFlow(0)
    val autoGames: StateFlow<Int> = _autoGames.asStateFlow()

    // "번호" 탭 설정(5슬롯 sealed 상태·폴백정책). 화면 하이드레이션의 단일 출처.
    private val _numberConfig = MutableStateFlow(NumberConfig720.empty())
    val numberConfig: StateFlow<NumberConfig720> = _numberConfig.asStateFlow()

    // 설정 저장 직렬화 락 — read-modify-write(revision 증가)가 빠른 세트 토글에서 병렬 IO로 순서 뒤집혀
    // 화면 모드와 디스크 모드가 어긋나면(→ worker가 잘못된 금액 결제) 위험. 락을 IO 전환 전에 잡아 launch 순서=저장 순서 보장.
    private val configMutex = Mutex()

    private val _autoPurchaseDay = MutableStateFlow(5)     // 기본 금요일(판매개시 다음날, 지정번호 선점 최적) — SecureStore 기본값과 동일
    val autoPurchaseDay: StateFlow<Int> = _autoPurchaseDay.asStateFlow()

    private val _autoPurchaseHour = MutableStateFlow(9)
    val autoPurchaseHour: StateFlow<Int> = _autoPurchaseHour.asStateFlow()

    private val _autoPurchaseMinute = MutableStateFlow(0)
    val autoPurchaseMinute: StateFlow<Int> = _autoPurchaseMinute.asStateFlow()

    private val _balanceAlertEnabled = MutableStateFlow(false)
    val balanceAlertEnabled: StateFlow<Boolean> = _balanceAlertEnabled.asStateFlow()

    private val _balanceAlertThreshold = MutableStateFlow(5000)
    val balanceAlertThreshold: StateFlow<Int> = _balanceAlertThreshold.asStateFlow()

    // 예산 한도(원) — 즉시/예약 구매 공통 가드. 초기값은 SecureStore 기본과 동일(5000). 구매 경로는
    // store를 직접 읽으므로 이 플로우는 설정 화면 반응형 표시 전용(백그라운드 정합엔 무관).
    private val _dailyBudget = MutableStateFlow(5000)
    val dailyBudget: StateFlow<Int> = _dailyBudget.asStateFlow()

    private val _weeklyBudget = MutableStateFlow(5000)
    val weeklyBudget: StateFlow<Int> = _weeklyBudget.asStateFlow()

    private val _language = MutableStateFlow("system")     // "system"/"ko"/"en"/"ja"
    val language: StateFlow<String> = _language.asStateFlow()

    private val _loggedInUserId = MutableStateFlow<String?>(null)
    val loggedInUserId: StateFlow<String?> = _loggedInUserId.asStateFlow()

    /** 예치금 자동 충전 상태(비밀번호 제외). 워커가 백그라운드에서 바꿀 수 있어 [refreshCharge]로 다시 읽는다. */
    private val _charge = MutableStateFlow(ChargeView.EMPTY)
    val charge: StateFlow<ChargeView> = _charge.asStateFlow()

    /** 마지막 구매 회차(멱등 가드) — 즉시 구매 CTA 모드(첫/추가) 분기의 단일 출처. */
    private val _lastPurchasedRound = MutableStateFlow(0)
    val lastPurchasedRound: StateFlow<Int> = _lastPurchasedRound.asStateFlow()

    // === 업데이트 안내 ===
    private val _updateInfo = MutableStateFlow<UpdateInfo?>(null)
    val updateInfo: StateFlow<UpdateInfo?> = _updateInfo.asStateFlow()

    // === 프로세스 스코프 하이드레이션 (645 crosscheck 포트: rememberSaveable 복원으로 스플래시가
    //     스킵돼도 AppRoot가 재호출 — 성공 1회, 실패는 재시도 가능해야 한다) ===

    private val hydrationGate = OnceGate()

    /** 하이드레이션 성공 여부 — 구매설정 저장 게이트용(실데이터 로드 전 빈 슬롯 덮어쓰기 방지). */
    private val _hydrated = MutableStateFlow(false)
    val hydrated: StateFlow<Boolean> = _hydrated.asStateFlow()

    private val _hydrationFailed = MutableStateFlow(false)
    val hydrationFailed: StateFlow<Boolean> = _hydrationFailed.asStateFlow()

    /** 설정 하이드레이션 1회 보장. 실패는 [hydrationFailed]로 노출(다음 호출이 재시도). 던지지 않는다. */
    suspend fun ensureHydrated() {
        try {
            hydrationGate.run { loadSettings() }
            _hydrated.value = true
            _hydrationFailed.value = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _hydrationFailed.value = true
        }
    }

    /** SecureStore → 플로우. 네트워크 없음. 전 키를 먼저 읽고 일괄 반영(부분 하이드레이션 방지). */
    private suspend fun loadSettings() = withContext(Dispatchers.IO) {
        val autoEnabled = store.getAutoEnabled()
        val autoGames = store.getAutoGames()
        val numberConfig = loadNumberConfig()
        val day = store.getAutoPurchaseDay()
        val hour = store.getAutoPurchaseHour()
        val minute = store.getAutoPurchaseMinute()
        val alertEnabled = store.getBalanceAlertEnabled()
        val alertThreshold = store.getBalanceAlertThreshold()
        val daily = store.getDailyBudget()
        val weekly = store.getWeeklyBudget()
        val language = store.getLanguage()
        val currentUser = store.getCredentials().userId
        val recordedRound = store.getLastPurchasedRound()
        val recordedOwner = store.getLastPurchaseOwner()

        // G1 마이그레이션: 소유 계정 키 신설 이전 기록은 owner=null → 현재 계정으로 1회 스탬프
        // (레거시=기기스코프 복원, 중복결제 방지). 읽기 완료 후·플로우 발행 전 — 예외는 발행 없이
        // 전파되고, commit=false면 backfilled=false로 남아 발행이 디스크 사실(owner=null)을 따른다
        // (메모리-디스크 발산 방지, crosscheck R2).
        val backfilled = shouldBackfillOwner(recordedRound, recordedOwner, currentUser) &&
            store.setLastPurchase(recordedRound, currentUser!!)

        _autoEnabled.value = autoEnabled
        _autoGames.value = autoGames
        _numberConfig.value = numberConfig
        _autoPurchaseDay.value = day
        _autoPurchaseHour.value = hour
        _autoPurchaseMinute.value = minute
        _balanceAlertEnabled.value = alertEnabled
        _balanceAlertThreshold.value = alertThreshold
        _dailyBudget.value = daily
        _weeklyBudget.value = weekly
        _language.value = language
        _loggedInUserId.value = currentUser
        _lastPurchasedRound.value =
            accountScopedRound(recordedRound, if (backfilled) currentUser else recordedOwner, currentUser)
        recoverStaleCharge()
        _charge.value = store.readCharge().view()
        // 앱 실행마다 알람 재무장(자동구매 활성 시). 업데이트·강제종료·OEM 정리로 소실된 알람 복구 — 멱등.
        // 별도 runCatching: 알람 재무장 실패가 설정 하이드레이션 실패로 위장하지 않게(취소는 전파).
        runCatching { scheduler.rescheduleAll() }
            .onFailure { if (it is CancellationException) throw it }
    }

    /** GitHub 릴리스에서 새 버전 확인 → updateInfo 세팅(없으면 null). AppShell 진입 시 호출. */
    suspend fun checkForUpdate() {
        _updateInfo.value = AppUpdater.check(BuildConfig.VERSION_NAME)
    }

    fun dismissUpdate() { _updateInfo.value = null }

    // === 문의 게시판 (docs/DESIGN-support-board.md) ===

    private val supportApi = SupportApi()

    private val _supportDot = MutableStateFlow(false)
    val supportDot: StateFlow<Boolean> = _supportDot.asStateFlow()

    /** 진행 중 확인의 옛 응답이 탭 뒤 "확인 필요"를 끄지 않게 하는 탭 세대. */
    @Volatile
    private var supportTaps = 0

    /** "문의" 탭: 키 준비·"확인 필요" 켜기 → 게시판 주소. 저장소 오류는 throw. */
    suspend fun prepareSupportBoard(): String = withContext(Dispatchers.IO) {
        val key = store.startSupportInquiry()
        supportTaps++
        supportBoardUrl(
            lang = boardLang(_language.value, Locale.getDefault().language),
            appVersion = BuildConfig.VERSION_NAME,
            device = deviceLabel(Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE),
            key = key,
        )
    }

    /** ON_START(앱 시작·게시판 복귀)마다 호출. 취소 외에는 던지지 않는다. */
    suspend fun checkSupport() {
        val taps = supportTaps
        try {
            val (key, needed) = withContext(Dispatchers.IO) { store.getSupportKey() to store.getSupportCheckNeeded() }
            if (key == null || !shouldCheckSupport(key, needed)) return
            val status = supportApi.status(key)
            if (taps != supportTaps) return
            val next = nextSupportState(SupportState(_supportDot.value, needed), status)
            _supportDot.value = next.dot
            if (next.checkNeeded != needed) withContext(Dispatchers.IO) { store.setSupportCheckNeeded(next.checkNeeded) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 저장소 일시 오류 — 아무것도 바꾸지 않는다.
        }
    }

    // === 자동 로그인 (645 crosscheck 포트: 공유 세션의 모든 auth.login/logout은 loginMutex로 직렬화.
    //     락 중첩 방향: **loginMutex ⊃ PurchaseLock 한 방향만** — 645와 반대다(645는 즉시구매가 공유
    //     세션이라 PurchaseLock ⊃ loginMutex였지만, 720 즉시구매·워커는 전용 세션이라 loginMutex를
    //     잡지 않는다 — PurchaseLock 보유 중 loginMutex 획득 경로가 없어 이 방향이 데드락 프리).
    //     645 코드를 추가 포팅할 때 역방향 중첩을 들여오지 말 것) ===

    private val loginMutex = Mutex()

    private val _autoLoginFailed = MutableStateFlow(false)
    val autoLoginFailed: StateFlow<Boolean> = _autoLoginFailed.asStateFlow()

    /** 자동 재시도 가능 여부 — 자격증명 거절(INVALID_CREDENTIALS)은 재시도해도 소용없다. */
    @Volatile
    var autoLoginRetryable = false
        private set

    /**
     * 저장된 자격증명으로 자동 로그인 + 잔액 + 잔액부족 체크. single-flight(tryLock) —
     * 진행 중이면 no-op. 실패는 [autoLoginFailed]로 노출(과거의 조용한 무시 대체). 던지지 않는다.
     * @return true = 이 호출이 실제 수행됨(락 획득). false = 다른 로그인이 진행 중이라 스킵 —
     *         호출자가 자기 호출의 실패 여부로 재시도를 판단할 때 선점 상태를 오독하지 않게 한다.
     */
    suspend fun autoLogin(): Boolean = withContext(Dispatchers.IO) {
        if (!loginMutex.tryLock()) return@withContext false   // 이미 로그인 진행 중
        try {
            // 잔존 세션 재검증(crosscheck R1 F7): 비파괴 복원·프로세스 복원으로 살아남은 세션이
            // 서버측에선 만료됐을 수 있다 — 검증 없이 단락하면 CloudDone+죽은 세션이 고착된다.
            // 만료 확인 시 isLoggedIn이 강등돼 아래 전체 로그인 경로로 자연 진행한다.
            if (auth.isLoggedIn && auth.revalidate()) {
                // 로그인은 성공했는데 publish 코루틴이 취소된 분기(회전 등) — UI 상태만 동기화.
                if (!_isLoggedIn.value) {
                    _isLoggedIn.value = true
                    runCatching { _loggedInUserId.value = store.getCredentials().userId }
                        .onFailure { if (it is CancellationException) throw it }
                }
                _autoLoginFailed.value = false
                runCatching { refreshBalance() }   // 회전·복원 경로의 잔액 0 잔존 방지(F7). 취소는 전파(G2).
                    .onFailure { if (it is CancellationException) throw it }
                return@withContext true
            }
            val cred = try {
                store.getCredentials()
            } catch (e: CancellationException) {
                throw e   // 취소를 실패 플래그로 오기록 금지(crosscheck R1)
            } catch (e: Exception) {
                _autoLoginFailed.value = true
                autoLoginRetryable = true
                return@withContext true
            }
            val id = cred.userId
            val pw = cred.password
            if (id == null || pw == null) {
                // 자격증명 없음 = 정상 비로그인 — 직전 일시 실패의 amber가 남지 않게 정리(crosscheck R1 F5).
                _autoLoginFailed.value = false
                autoLoginRetryable = false
                return@withContext true
            }
            try {
                auth.login(id, pw)
                _isLoggedIn.value = true
                _loggedInUserId.value = id
                _autoLoginFailed.value = false
                // 조회 실패(null)면 잔액을 갱신하지도, 부족 알림을 쏘지도 않는다 — 아래 refreshBalance와 동일 규칙.
                auth.getBalance()?.let { b ->
                    _balance.value = b
                    BalanceAlert.checkAndNotify(appContext, b, _balanceAlertEnabled.value, _balanceAlertThreshold.value)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _autoLoginFailed.value = true
                autoLoginRetryable = (e as? DhlotteryException)?.message != "INVALID_CREDENTIALS"
                // 플로우를 세션 사실과 동기화(crosscheck R3 H1): revalidate 강등 후 재로그인 실패면
                // false → amber 노출·재시도 경로 활성. 오프라인 복원(비파괴, prevLoggedIn=true)이면
                // true 유지 — 멀쩡한 세션 표시가 강등되지 않는다.
                _isLoggedIn.value = auth.isLoggedIn
            }
            true
        } finally {
            loginMutex.unlock()
        }
    }

    // === 계정 ===

    /**
     * 수동 로그인(설정 화면). 실패 시 throw(INVALID_CREDENTIALS 등) — 호출자가 매핑. 잔액알림은 안 함(원본과 동일).
     * @return true = 다른 계정이라 이전 계정의 자동 충전 비밀번호·기록을 지웠고 안내(`chargeSnackAccountChanged`)가 필요하다.
     */
    suspend fun login(id: String, pw: String): Boolean = withContext(Dispatchers.IO) {
        // 세션 변경·자격증명 커밋·상태 발행을 한 전이로 직렬화(crosscheck R1 F2) — 락 밖 커밋 창에
        // logout/autoLogin이 끼어들어 "세션과 UI·디스크가 어긋난 상태"가 남는 것을 막는다.
        val chargeWiped = loginMutex.withLock {
            auth.login(id, pw)
            val wiped = try {
                // 자격증명 커밋은 구매 임계구역과도 직렬화(PurchaseLock) — 워커/즉시구매의 자격증명 읽기·충전과 경합 방지.
                // 충전 데이터는 계정의 기록 — 다른 계정 로그인 시 지운다(같은 계정 재로그인은 보존).
                PurchaseLock.mutex.withLock {
                    store.saveCredentials(id, pw)
                    val charge = store.readCharge()
                    if (charge.owner != null && charge.owner != id) {
                        store.updateCharge { it.wipeAccount() }
                        charge
                    } else {
                        null
                    }
                }
            } catch (e: Exception) {
                // 커밋 실패가 "UI는 실패 표시·세션만 새 계정" 부분 커밋으로 남지 않게 세션 롤백(전이 원자성).
                // auth.logout()은 로컬 정리(쿠키 clear+플래그)라 네트워크·취소와 무관하게 완료된다.
                runCatching { auth.logout() }
                _isLoggedIn.value = false
                _loggedInUserId.value = null   // 로그아웃 상태와 쌍 정합(crosscheck R2)
                throw e
            }
            _isLoggedIn.value = true
            _loggedInUserId.value = id
            _autoLoginFailed.value = false
            // 회차 가드는 계정 스코프 — 기록은 건드리지 않고 판정 시점에 소유 계정으로 대조한다([accountScopedRound]).
            // 다른 계정 로그인 시 이 계정 기준 0(=미구매), 같은 계정 재로그인 시 기록 보존.
            _lastPurchasedRound.value = accountScopedRound(store.getLastPurchasedRound(), store.getLastPurchaseOwner(), id)
            // 잔액도 전이 안에서 — 락 밖이면 로그아웃 경합 시 0으로 초기화된 잔액을 늦게 덮어쓸 수
            // 있다(crosscheck R3 H2). auth.login(6왕복)이 이미 락 안이라 추가 지연은 1왕복뿐.
            auth.getBalance()?.let { _balance.value = it }
            wiped
        }
        if (chargeWiped != null) clearChargeWebData()
        _charge.value = store.readCharge().view()
        chargeWiped?.noticeOnWipe == true
    }

    /** @return true = 자동 충전이 켜져 있었거나 기록이 있어 지웠고 안내(`chargeSnackLogout`)가 필요하다. */
    suspend fun logout(): Boolean = withContext(Dispatchers.IO) {
        // 전이 전체를 직렬화(crosscheck R1 F2) — 진행 중 login/autoLogin의 늦은 커밋이 로그아웃을
        // 무효화(자격증명 재저장·상태 되살림)하지 못하게 한다. 자격증명 삭제는 login의 저장과
        // 대칭으로 PurchaseLock과도 직렬화(워커의 자격증명 읽기 경합 방지).
        val charge = loginMutex.withLock {
            auth.logout()
            // 충전 비밀번호는 즉시 지운다(진행 중 충전은 다음 탭 전에 멈춘다). 나머지는 충전·구매가 끝난 뒤 지운다.
            val charge = store.readCharge()
            if (charge.pin != null) store.updateCharge { it.disable() }
            PurchaseLock.mutex.withLock {
                store.deleteCredentials()
                store.updateCharge { it.wipeAccount() }
            }
            // 자격증명 없는 자동구매는 매주 조용히 무동작(+다른 계정 재로그인 시 이전 설정으로 재개 위험)
            // → 로그아웃과 함께 해제·알람 취소. 비로그인 상태에선 스위치가 잠겨 사용자가 끌 수도 없다.
            if (_autoEnabled.value) setAutoEnabled(false)
            _isLoggedIn.value = false
            _balance.value = null
            _loggedInUserId.value = null
            _autoLoginFailed.value = false  // 자격증명 없음 = 실패 상태 아님(amber 해제)
            charge
        }
        if (charge.everUsed) clearChargeWebData()
        _charge.value = store.readCharge().view()
        charge.noticeOnWipe
    }

    /**
     * [DEBUG 전용] 감독 하 단발 반자동 1매 실구매 — el AES 계약(PurchaseService720) 실기기 검증용.
     * 스케줄 자동구매(AutoPurchaseWorker의 [com.umicorp.autolotto720.dhlottery.Feature720] 게이트)와는 독립.
     * connPro는 비멱등이라 실패해도 재시도하지 않고 결과 문자열만 돌려준다(호출부가 사용자에게 표시).
     */
    suspend fun debugPurchaseOne(): String = withContext(Dispatchers.IO) {
        if (!_isLoggedIn.value) return@withContext "로그인 후 시도하세요"
        try {
            // DEBUG 전용: worker·즉시구매와 실결제 경로를 직렬화(PurchaseLock)만 보장한다. 예산·PENDING 가드는
            // 계약 검증용이라 의도적으로 생략 — 단, 락은 필수(락 없이 svc.purchase 시 worker와 동시 실결제 가능).
            val result = PurchaseLock.mutex.withLock {
                // 번호 탭에 설정된 게임이 있으면 그대로(수동/반자동/전부자동), 없으면 반자동 1매로 계약만 검증.
                val svc = PurchaseService720(auth, session)
                val config = _numberConfig.value
                val round = Round720.getUpcomingDrawRound(ZonedDateTime.now(Round720.KST))   // 회차 주입 — 모든 경로 동일 회차(TOCTOU 제거)
                if (config.gameCount > 0) svc.purchase(config, round) else svc.purchase(games = 1, round = round)
            }
            refreshBalance()
            if (result.tickets.isEmpty()) "구매한 게임 없음 (지정번호 점유 + 구매 포기 정책)"
            else "구매 성공: " + result.tickets.joinToString(", ") { "${it.jo}조 ${it.number}" } +
                " (${result.round}회, ₩${result.amount})" +
                (result.partialFailure?.let { " · 미결제 ${it.failedGames}게임: ${it.cause.message}" } ?: "")
        } catch (e: Exception) {
            "구매 실패: ${e.message}"
        }
    }

    /**
     * [DEBUG 전용] 자동구매 회차 멱등 가드([AutoPurchaseWorker.isRoundAlreadyPurchased]) 리셋.
     * 같은 회차를 예약 워커로 다시 구매하는 테스트용 — 0(=미구매)으로 되돌린다. 프로덕션 경로엔 노출 안 됨.
     */
    fun debugResetPurchasedRound(): String {
        store.setLastPurchasedRound(0)
        _lastPurchasedRound.value = 0   // 즉시 구매 CTA(첫/추가 분기)도 같이 되돌린다.
        return "회차기록 리셋됨 — 다음 예약 워커 실행 시 이번 회차를 실제 구매합니다"
    }

    /**
     * 잔액 재조회 + 잔액부족 체크(원본 home/_refreshBalance). [from]=즉시구매 전용 세션 등 다른 로그인 세션 지정용.
     * 조회 실패(null)는 마지막 성공값을 유지하고 알림도 보내지 않는다 — 서버가 느린 것을
     * "예치금 0원"으로 통보하면 그날 중복방지 잠금이 걸려 진짜 부족 알림까지 막힌다.
     */
    suspend fun refreshBalance(from: AuthService = auth) {
        val b = from.getBalance() ?: return
        _balance.value = b
        BalanceAlert.checkAndNotify(appContext, b, _balanceAlertEnabled.value, _balanceAlertThreshold.value)
    }

    /** 워커가 백그라운드에서 회차를 갱신했을 수 있어 즉시 구매 CTA 탭 때 재읽기(계정 스코프). */
    suspend fun refreshLastPurchasedRound() = withContext(Dispatchers.IO) {
        _lastPurchasedRound.value =
            accountScopedRound(store.getLastPurchasedRound(), store.getLastPurchaseOwner(), store.getCredentials().userId)
    }

    // === 즉시 구매 (번호 탭 CTA — 645 docs/DESIGN-instant-purchase.md의 720 포트) ===

    /** 구매 요청 후 결과를 확인 못 한 실패(네트워크·타임아웃) — 재시도 유도 금지 신호. */
    class PurchaseResultUnknownException(cause: Throwable) : Exception(cause)

    /** 확정 다이얼로그가 표시한 회차와 실제 회차가 달라 구매 없이 중단한 경우. */
    class RoundChangedException : Exception()

    /** Mutex 획득 시점에 판매시간이 종료되어 구매 없이 중단한 경우(락 대기 중 경계 통과). */
    class SaleClosedException : Exception()

    /** 결제는 성공했으나 로컬 회차 가드 영속화(commit)에 실패한 경우 — 결과를 실어 성공(경고)로 표시한다. */
    class PurchaseRecordFailedException(val result: PurchaseResult720) : Exception()

    /**
     * 즉시 구매. [expectedRound]는 확정 다이얼로그가 표시한 회차 — Mutex 안에서 현재 회차와 대조해
     * 다르면 [RoundChangedException](구매 요청 없음, 표시≠결제 방지). [extra]=false(첫 구매:
     * 저장된 [config] 슬롯 그대로 — 조/번호 지정 포함)는 회차 가드 재판정 후 이미 구매된 회차면
     * null(= "방금 구매됨"), [extra]=true(추가)는 가드로 막지 않는다(서버 주간한도가 방어선). 추가 구매는
     * [extraSet]=true면 모든조 세트(₩5,000, 새 자동번호), false면 완전자동 [autoGames]게임 — 둘 다 저장
     * 수동번호를 재사용하지 않아 첫 구매와 중복되지 않는다. 세션 만료 대비 매번 재로그인(워커 패턴). 성공 응답
     * 관측 즉시 성공 확정 — 회차+계정 기록 실패가 성공 결과를 가리면 재시도를 오유도하므로 runCatching. 잔액 갱신은 락 밖(실패 무시).
     * 세트 모드(첫 구매는 저장한 세트 수, 추가 구매는 1세트)는 [instantBuySets]로 사고 세트 시작마다 [onSetStart]를 부른다.
     */
    suspend fun instantPurchase(
        extra: Boolean,
        expectedRound: Int,
        autoGames: Int,
        config: NumberConfig720?,
        extraSet: Boolean = false,
        onSetStart: (set: Int, sets: Int) -> Unit = { _, _ -> },
    ): PurchaseResult720? {
        // 방어적 kill switch — 워커와 대칭(F2). 계약이 깨져 게이트를 내리면 실결제 경로를 CTA 게이트와 이중으로 막는다.
        check(Feature720.PURCHASE_ENABLED) { "instant purchase is gated off" }
        // 즉시 구매 전용 세션(F5) — 공유 auth/session은 수동 login()/logout()이 PurchaseLock 밖에서 변이하므로
        // 구매 중 세션이 덮일 수 있다. 워커와 동일하게 자체 세션으로 격리해 경합을 원천 차단한다.
        val purchaseSession = DhlotterySession()
        val purchaseAuth = AuthService(purchaseSession)
        val result = PurchaseLock.mutex.withLock {
            // 락 대기 중 판매 마감·회차 경계를 넘었을 수 있어 게이트 전부를 락 안에서 재평가.
            val now = ZonedDateTime.now(Round720.KST)
            val saleOpen = SettingsViewModel.isValidPurchaseTime(now.dayOfWeek.value, now.hour, now.minute)
            val round = Round720.getUpcomingDrawRound(now)
            // 자격증명·로컬 검증은 네트워크 이전 — purchase try 밖(아래)에서 평가해 "결과 불명" 오분류를 막는다(F9).
            val cred = store.getCredentials()
            val id = requireNotNull(cred.userId) { "로그인이 필요합니다." }
            val pw = requireNotNull(cred.password) { "로그인이 필요합니다." }
            // 회차 가드는 계정 스코프(F4) — 다른 계정 기록이면 이 계정 기준 미구매(0). A→B→A 단일 슬롯 한계는 수용(주석).
            val recorded = accountScopedRound(store.getLastPurchasedRound(), store.getLastPurchaseOwner(), id)
            _lastPurchasedRound.value = recorded
            when (purchaseGate(extra, recorded, round, expectedRound, saleOpen)) {
                PurchaseGate.SALE_CLOSED -> throw SaleClosedException()
                PurchaseGate.ROUND_CHANGED -> throw RoundChangedException()
                PurchaseGate.ALREADY_PURCHASED -> return@withLock null  // 워커 선점 — 이미 구매됨
                PurchaseGate.PROCEED -> Unit
            }

            // ① 미결 PENDING이 이번 회차에 남아 있으면 직전 결제 결과 불명 — extra 포함 모든 결제 금지(F2).
            // 순서 고정(PENDING 잔존 → 예산): 예산 예외보다 "결과 불명" 안내를 먼저 표면화해 사용자 안내를 정확히 한다.
            // 차단 전에 서버 내역으로 직전 결과를 확증해본다 — 성립했음이 확인되면 빗장을 스스로 풀어야
            // 한다. 안 그러면 "내역 탭에서 확인 후 다시 시도해주세요"가 그 회차 안에서는 성립 불가한 안내가 된다.
            val pendingRaw = store.getPendingPurchase()
            val pending = parsePending(pendingRaw)
            if (pending?.round == round) {
                // 다른 계정(또는 레거시)의 PENDING은 이 계정 내역으로 풀지 않는다 — 풀면 회차 가드가 이 계정으로
                // 스탬프되고, 원 계정 복귀 시 accountScopedRound가 가드를 무효로 봐 같은 회차를 재구매한다.
                val settled = if (canSettlePendingAs(parsePendingOwner(pendingRaw), id)) {
                    purchaseAuth.login(id, pw)                      // 내역 조회에 로그인 세션 필요
                    settlePending(pending, parsePendingLedgerOk(pendingRaw), id, recentTickets(purchaseSession))
                } else {
                    null
                }
                if (settled == null) {
                    _lastPurchasedRound.value = round
                    throw PurchaseResultUnknownException(DhlotteryException("직전 구매 결과가 확인되지 않았습니다. 내역을 확인해주세요."))
                }
                // 해소됨 = 직전 결제가 실제로 성립했다. 여기서 결제를 이어가면 안 된다 —
                // 얼럿이 "다시 시도해주세요"라고 안내했으므로 사용자는 직전 시도가 실패한 줄 알고 누른 것이고,
                // 그대로 진행하면 성립한 결제 위에 한 건을 더 얹는다(extra는 회차 가드를 우회하므로 첫 구매만
                // 막아서는 못 잡는다). 확증 결과만 돌려주고 멈춘다 — 더 사려면 사용자가 다시 누르면 된다.
                return@withLock PurchaseResult720(round, settled, pending.amount, confirmedByHistory = true)
            }

            // ② 예산 가드 — 결제 진입 전, 미결 PENDING까지 더해 일/회차 한도를 검사(초과 시 미결제·미기록·미커밋).
            val today = java.time.LocalDate.now(Round720.KST).toEpochDay()
            val ledger = BudgetGuard.parseLedger(store.getSpendLedger())
            val attempt = instantAttempt(
                extra, extraSet, autoGames, config, ledger, today, round, store.getDailyBudget(), store.getWeeklyBudget(), pending,
            )

            // 위 PENDING 블록은 throw나 return으로만 빠져나가므로 여기 도달했다면 아직 로그인 전이다.
            purchaseAuth.login(id, pw)                              // 세션 만료 대비 매번 재로그인(워커 패턴)

            val svc = PurchaseService720(purchaseAuth, purchaseSession)
            val sets = instantSetCount(extra, extraSet, config)
            if (sets != null) {
                val r = instantBuySets(
                    sets, round, today, id, store, ledger, Clock.system(Round720.KST),
                    purchase = { setConfig, setRound -> svc.purchase(setConfig, setRound) },
                    balance = { purchaseAuth.getBalance() },
                    history = { recentTickets(purchaseSession) },
                    onSetStart = onSetStart,
                )
                withContext(NonCancellable) {
                    _lastPurchasedRound.value = round
                    if (r.recordFailed) {
                        runCatching { setAutoEnabled(false) }
                        throw PurchaseRecordFailedException(r)
                    }
                }
                return@withLock r
            }
            val cfg = if (extra) null else requireNotNull(config) { "구매할 게임 설정이 없습니다." }

            // connPro 진입 전 선기록(round·epochDay·amount) — 결과 불명·프로세스 사망 시 이 회차 재결제 차단.
            // commit 실패면 결제에 들어가지 않는다(fail-closed). 원장은 확정 후에만 기록되고, 그 전엔 이 PENDING이 예산에 반영된다.
            if (!store.setPendingPurchase(pendingJson(round, today, attempt, owner = id))) {
                throw DhlotteryException("결제 준비에 실패했습니다. 다시 시도해주세요.")
            }

            val r = try {
                // 추가 구매: 세트면 모든조 세트(SA·새 자동번호 5매), 아니면 완전자동 N게임 — 둘 다 저장 수동번호 미사용(중복 구매 방지).
                // round 주입(TOCTOU 제거). 세트 config는 setMode만 보므로 빈 config에 플래그만 세운다(purchaseSet은 슬롯 무시).
                if (extra) {
                    if (extraSet) svc.purchase(NumberConfig720.empty().copy(setMode = true), round = round)
                    else svc.purchase(games = autoGames, round = round)
                } else {
                    svc.purchase(cfg!!, round = round)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e             // 취소는 재래핑 금지(구조적 동시성, F1)
                // 720 서비스는 결과 불명도 DhlotteryException으로 던진다 — 오분류는 중복 결제 위험(F14로 분리).
                when (val f = classifyPurchaseFailure(e)) {
                    is PurchaseFailure.Rejected -> {
                        runCatching { store.clearPendingPurchase() }   // 무결제 확정 — PENDING 해제, 예산 미반영
                        throw f.cause                                  // 서버 확정 거절 — 메시지 그대로(재시도 안전)
                    }
                    is PurchaseFailure.Unknown -> {
                        // 결과 불명 → 회차 가드 커밋 + 시도 전액 원장 기록. PENDING은 **확증 못 하면 유지**(worker Unknown과 대칭).
                        // extra 구매가 회차 가드를 우회하므로 PENDING을 함부로 지우면 결과 불명 회차에 extra로 재진입해 이중결제 가능.
                        // 대신 사용자에게 "확인 필요"를 떠넘기기 전에 서버 내역으로 실제 접수 여부를 즉시 대조한다 —
                        // 확증되면 결과 불명이 아니라 성공이므로 정상 성공 결과로 돌려준다. 조회·커밋 전체가 취소 불가(F1·F3).
                        // 커밋을 먼저 끝낸다 — 조회(네트워크)를 앞에 두면 그 왕복 동안 프로세스가 죽었을 때
                        // "가드·원장 없이 PENDING만 남은" 상태가 되어 오확정 창이 RTT만큼 넓어진다(확증 판정은
                        // 조회 이전 원장 스냅샷 `ledger`를 쓰므로 순서를 바꿔도 결과는 같다).
                        val committed = withContext(NonCancellable) {
                            val ok = runCatching { store.setLastPurchase(round, id) }.getOrDefault(false)
                            val ledgerOk = runCatching { store.recordSpend(round, today, attempt) }.getOrDefault(false)   // 전액
                            // 원장 반영 여부를 PENDING에 남긴다 — 이후 해소 시 기대 금액을 정확히 계산하기 위함
                            // (마커 쓰기가 실패하면 미기록으로 보수 평가되므로 안전 측으로 닫힌다).
                            if (ledgerOk) runCatching { store.setPendingPurchase(pendingJson(round, today, attempt, ledgerOk = true, owner = id)) }
                            ok to ledgerOk
                        }
                        // 조회는 취소 가능 구간 — 락은 잡고 있지만 CE로 끊을 수 있어야 한다(F7: NonCancellable 안에
                        // 네트워크를 넣으면 응답 지연이 곧 전역 구매 정지).
                        val seen = recentTickets(purchaseSession)
                        // 기대 금액 = 조회 이전 원장 스냅샷의 이 회차 지출 + 이번 시도(방금 기록했으므로 스냅샷엔 없다).
                        if (isRoundCoveredByHistory(round, BudgetGuard.spentInRound(ledger, round) + attempt, seen)) {
                            val settled = withContext(NonCancellable) {
                                _lastPurchasedRound.value = round
                                // 이 회차 티켓 전체를 싣는다 — 원장 응답의 구매일(eltOrdrDt)이 날짜 단위라 같은 회차의
                                // 이전 구매와 이번 시도를 구분할 수 없다. confirmedByHistory로 그 사실을 화면에 알려
                                // "1게임 샀는데 5게임 완료?"로 읽히지 않게 한다(실기기 검증에서 드러난 혼동).
                                val r = PurchaseResult720(round, seen.filter { it.round == round }, attempt, confirmedByHistory = true)
                                // 커밋이 하나라도 실패했거나 해제가 영속되지 않으면 PENDING은 마지막 남은 가드 —
                                // 지우지 않고 성공(경고) 경로로 넘긴다.
                                if (!committed.first || !committed.second ||
                                    !runCatching { store.clearPendingPurchase() }.getOrDefault(false)
                                ) {
                                    runCatching { setAutoEnabled(false) }
                                    throw PurchaseRecordFailedException(r)
                                }
                                r
                            }
                            // 확증됐으면 여기서 반환 — 아래 성공 보상 블록은 이미 이 안에서 끝냈다(원장 이중 기록 금지).
                            return@withLock settled
                        }
                        throw PurchaseResultUnknownException(f.cause)   // 확증 실패 — 재시도 유도 금지
                    }
                }
            }
            // 성공 확정 — 결제는 됨. 필수 보상(가드·원장 커밋·실패 시 예약중단)은 취소 불가 구간에서 — CE가 끊지 못하게 한다(G3, F3).
            withContext(NonCancellable) {
                _lastPurchasedRound.value = r.round                      // 인메모리 가드(이 세션 CTA 보호)
                val committed = runCatching { store.setLastPurchase(round, id) }.getOrDefault(false)   // round 주입값과 동일
                // money-path 방호: recordSpend(EncryptedSharedPreferences commit) 예외가 PurchaseRecordFailedException 경로를
                // 이탈해 ViewModel 일반 catch → "구매 실패" 오보(결제 완료 후)로 새지 않게 runCatching(setLastPurchase와 일관).
                val ledgerOk = runCatching { store.recordSpend(round, today, if (r.partialFailure != null) attempt else r.amount) }.getOrDefault(false)  // 부분은 시도 전액
                // 부분 성공이라도 미확정(Unknown) 게임이 있으면 PENDING 유지 — extra 재진입 이중결제 창을 막는다.
                // partialFailure가 없거나(완전 성공) cause가 Rejected(서버 확정 거절, 무결제)일 때만 PENDING 해제 안전.
                val resolvable = r.partialFailure == null || classifyPurchaseFailure(r.partialFailure!!.cause) is PurchaseFailure.Rejected
                if (committed && ledgerOk && resolvable) {
                    runCatching { store.clearPendingPurchase() }   // 가드+원장 반영 완료 & 미확정 게임 없음 → PENDING 해제 안전
                } else if (!committed || !ledgerOk) {
                    // 디스크 가드/원장 미반영 → 워커 재구매 가능. 예약 자동구매 중단 + PENDING을 백업으로 유지.
                    runCatching { setAutoEnabled(false) }
                    throw PurchaseRecordFailedException(r)               // 결제 성공은 유지(재결제 문구 금지)
                }
                // committed && ledgerOk 이지만 !resolvable(부분 Unknown) → PENDING 유지, 예외는 안 던짐(부분 성공은 성공 결과).
            }
            r
        } ?: return null
        // 잔액 갱신은 락 밖 — 전용 세션(방금 로그인)으로 조회해 공유 세션 만료와 무관하게 정확. 실패해도 성공 표시 유지.
        runCatching { refreshBalance(purchaseAuth) }.onFailure { if (it is CancellationException) throw it }
        return result
    }

    /**
     * 결과 대조용 최근 구매 내역([from] 세션은 로그인돼 있어야 한다).
     * 조회 실패·세션 만료는 [HistoryService720]가 빈 목록으로 돌려주므로 그대로 fail-closed로 흐른다.
     */
    private suspend fun recentTickets(from: DhlotterySession): List<Ticket720> {
        val to = java.time.LocalDate.now(Round720.KST)
        return runCatching { HistoryService720(from, resultService720).fetchPurchases(to.minusDays(14), to) }
            .onFailure { if (it is CancellationException) throw it }   // 취소를 빈 목록(=미확증)으로 오분류하지 않는다(F1)
            .getOrDefault(emptyList())
    }

    /**
     * 결과 불명 PENDING 해소 — [tickets]가 직전 결제를 확증하면 회차 가드·원장을 **재커밋한 뒤** PENDING을 해제한다.
     * 확증에 성공해 해제까지 끝내면 그 회차 티켓을, 아니면 null을 돌려준다.
     *
     * 재커밋이 핵심: PENDING은 커밋 실패 시 마지막 남은 회차 가드라, 디스크 가드를 세우지 않고 지우면
     * 프로세스 재시작 뒤 같은 회차를 다시 산다. **가드·원장·해제 셋 중 하나라도 실패하면 아무것도 지우지 않고**
     * null을 돌려 PENDING에 백업 역할을 계속 맡긴다. 판정은 [isRoundCoveredByHistory](금액 대조, fail-closed).
     *
     * 호출부가 [PurchaseLock]을 잡은 상태를 전제한다(락 재진입 없음).
     */
    private suspend fun settlePending(
        pending: SpendEntry,
        pendingInLedger: Boolean,
        userId: String,
        tickets: List<Ticket720>,
    ): List<Ticket720>? =
        // 커밋~해제는 취소 불가 — 중간에 끊겨 "가드 미기록 + PENDING 해제"가 되면 이중결제 창이 열린다(F3와 동일 정책).
        withContext(NonCancellable) {
            val roundSpend = BudgetGuard.spentInRound(BudgetGuard.parseLedger(store.getSpendLedger()), pending.round)
            val expected = expectedRoundAmount(roundSpend, pending.amount, pendingInLedger)
            if (!isRoundCoveredByHistory(pending.round, expected, tickets)) return@withContext null
            // 아래 셋은 instantPurchase 성공 경로의 `committed && ledgerOk` 불변식과 같은 계약 — 하나라도 실패하면 해제 금지.
            if (!runCatching { store.setLastPurchase(pending.round, userId) }.getOrDefault(false)) return@withContext null
            // 시도가 아직 원장에 없을 때만 보충 — 이미 반영됐으면 중복 계상 금지.
            val ledgerOk = pendingInLedger || run {
                val ok = runCatching { store.recordSpend(pending.round, pending.epochDay, pending.amount) }.getOrDefault(false)
                // 보충 성공을 PENDING에 즉시 새긴다 — 이 갱신 없이 아래 해제가 실패하면 원장엔 반영됐는데 마커는
                // false로 남아, 다음 판정이 같은 금액을 한 번 더 더해(기대 금액 과대) 그 회차가 영구 미확증이 된다.
                if (ok) {
                    runCatching {
                        store.setPendingPurchase(
                            pendingJson(pending.round, pending.epochDay, pending.amount, ledgerOk = true, owner = userId),
                        )
                    }
                }
                ok
            }
            if (!ledgerOk) return@withContext null
            if (!runCatching { store.clearPendingPurchase() }.getOrDefault(false)) return@withContext null
            // 인메모리 가드는 디스크 상태가 모두 확정된 뒤에 — 중간 실패로 빠져나갈 때 메모리만 앞서 나가지 않게 한다.
            _lastPurchasedRound.value = pending.round
            tickets.filter { it.round == pending.round }
        }

    /**
     * 내역 탭 로드 결과로 PENDING 해소 시도([tickets]는 방금 조회한 목록 — 추가 네트워크 없음).
     * 구매 경로가 이미 자기 대조로 빗장을 풀지만, 얼럿 문구가 안내하는 "내역 탭에서 확인"도 실제로
     * 동작하게 해 사용자가 구매를 다시 누르지 않고도 풀리게 한다.
     *
     * [ticketsOwner]=그 목록을 조회한 계정. 조회는 락 밖에서 끝났으므로 락을 잡는 사이 계정이 바뀔 수 있다 —
     * 다른 계정의 티켓으로 현재 계정 PENDING을 해소하면 오확정이므로, 락 안에서 소유자 일치를 재확인한다.
     */
    suspend fun reconcilePendingPurchase(tickets: List<Ticket720>, ticketsOwner: String?) = PurchaseLock.mutex.withLock {
        withContext(Dispatchers.IO) {
            val raw = store.getPendingPurchase()
            val p = parsePending(raw)
            val userId = store.getCredentials().userId
            // 티켓을 조회한 계정 == 지금 계정 == PENDING을 만든 계정, 셋이 모두 같을 때만 해소한다.
            if (p != null && userId != null && ticketsOwner == userId && canSettlePendingAs(parsePendingOwner(raw), userId)) {
                settlePending(p, parsePendingLedgerOk(raw), userId, tickets)
            }
        }
    }

    // === 자동구매 설정 (write-through: 플로우 + SecureStore + 알람) ===

    suspend fun setAutoEnabled(v: Boolean) = withContext(Dispatchers.IO) {
        _autoEnabled.value = v
        store.setAutoEnabled(v)
        if (v) {
            scheduler.scheduleAutoPurchase()
            scheduler.scheduleCheckResult()
        } else {
            scheduler.cancelAll()
        }
    }

    suspend fun setAutoGames(n: Int) = withContext(Dispatchers.IO) {
        _autoGames.value = n
        store.setAutoGames(n)
    }

    // === "번호" 탭 설정 (§10 마이그레이션·§3 sanitize) ===

    /**
     * 저장 JSON → 설정. 없으면 빈 설정(초기설정은 게임 없음 — 구 매수 마이그레이션 폐기, 사용자 피드백).
     * 일회성 정리: [isLegacyAutoMigrationArtifact] 산출물만 빈 설정으로 교체 영속화한다. 세트 모드는 제외 —
     * 세트를 첫 저장하면 rev=1·빈 슬롯이라 예전엔 이 정리에 잘못 걸려 앱 재시작마다 슬롯 모드로 초기화됐다.
     * 손상/미지 스키마는 [NumberConfig720.fromJson]이 안전 기본값으로 떨어뜨린다.
     */
    private fun loadNumberConfig(): NumberConfig720 {
        val saved = NumberConfig720.fromJson(store.getNumberConfig()) ?: return NumberConfig720.empty()
        if (isLegacyAutoMigrationArtifact(saved)) {
            val reset = NumberConfig720.empty().copy(revision = saved.revision + 1)  // 단조 증가 유지
            store.setNumberConfig(reset.toJson())
            return reset
        }
        return saved
    }

    /**
     * committed 5슬롯+폴백정책 영속화. revision은 단조 증가(원복해도 신규). 게임 수(autoGames)도 함께 반영.
     * **저장이 구매를 무장하지 않는다** — autoEnabled/게이트/동의는 건드리지 않는다(설계 §9, 안전조건).
     *
     * [configMutex]를 **IO 전환 전에** 잡아(호출자가 Main.immediate에서 순차 launch하므로) launch 순서=저장 순서를
     * 보장한다 — 빠른 세트 토글에서 병렬 IO 저장이 뒤집혀 디스크에 잘못된 setMode가 남는 레이스를 막는다.
     * commit 성공 시에만 StateFlow(_numberConfig)를 갱신 — 실패 시 화면(낮은 한도)과 디스크(옛 값)가 어긋나지 않게 한다.
     * @return commit 성공 여부 — 호출자(토글)가 성공 시에만 `saved`를 켜 미저장 구매를 막는다.
     */
    suspend fun saveNumberConfig(
        slots: List<Slot720>,
        fallback: FallbackPolicy,
        setMode: Boolean = _numberConfig.value.setMode,
        setCount: Int? = null,
    ): Boolean = configMutex.withLock {
        withContext(Dispatchers.IO) {
            // 락 안에서 읽어 RMW 직렬화 — setCount=null은 락 안의 저장값을 유지한다(기본 인자는 호출 시점에 평가된다).
            val next = nextSavedConfig(_numberConfig.value, slots, fallback, setMode, setCount)
            val ok = store.setNumberConfig(next.toJson())
            if (ok) {
                _numberConfig.value = next   // commit 성공 후에만 반영(낙관 갱신 금지)
                // 게임 수는 설정된(non-Unset) 슬롯 수와 동기화(설정 화면 표기·구 워커 매수 키 정합). 구매 활성화 아님.
                // ponytail: 임시 브리지 — 게이트 오픈 후 워커가 numberConfig를 단일 출처로 삼으면 이 autoGames 미러링은 제거 예정.
                _autoGames.value = next.gameCount
                store.setAutoGames(next.gameCount)
            }
            ok
        }
    }

    suspend fun setAutoPurchaseDay(day: Int) = withContext(Dispatchers.IO) {
        _autoPurchaseDay.value = day
        store.setAutoPurchaseDay(day)            // 스토어 먼저 — 스케줄러가 스토어를 다시 읽는다
        if (_autoEnabled.value) scheduler.scheduleAutoPurchase()
    }

    suspend fun setAutoPurchaseTime(hour: Int, minute: Int) = withContext(Dispatchers.IO) {
        _autoPurchaseHour.value = hour
        _autoPurchaseMinute.value = minute
        store.setAutoPurchaseHour(hour)
        store.setAutoPurchaseMinute(minute)
        if (_autoEnabled.value) scheduler.scheduleAutoPurchase()
    }

    suspend fun setLanguage(lang: String) = withContext(Dispatchers.IO) {
        _language.value = lang
        store.setLanguage(lang)
    }

    suspend fun setBalanceAlertEnabled(v: Boolean) = withContext(Dispatchers.IO) {
        _balanceAlertEnabled.value = v
        store.setBalanceAlertEnabled(v)
    }

    suspend fun setBalanceAlertThreshold(v: Int) = withContext(Dispatchers.IO) {
        _balanceAlertThreshold.value = v
        store.setBalanceAlertThreshold(v)
    }

    // 예산 범위 방어(컨테이너 하한/상한) — UI coerceBudget(1,000~150,000)와 동일 경계를 money-path에도 둔다.
    // commit 성공 후에만 StateFlow 갱신 — 실패 시 화면(낮은 한도)과 구매 가드(옛 높은 한도)가 어긋나지 않게.

    suspend fun setDailyBudget(v: Int) = withContext(Dispatchers.IO) {
        val won = v.coerceIn(BUDGET_MIN, BUDGET_MAX)
        if (store.setDailyBudget(won)) _dailyBudget.value = won
    }

    suspend fun setWeeklyBudget(v: Int) = withContext(Dispatchers.IO) {
        val won = v.coerceIn(BUDGET_MIN, BUDGET_MAX)
        if (store.setWeeklyBudget(won)) _weeklyBudget.value = won
    }

    /** 누적 요약 원장 동기화(+프리필). 연결 실패는 IOException. */
    suspend fun syncLedger(userId: String, onProgress: (Ledger) -> Unit): Ledger = withContext(Dispatchers.IO) {
        LedgerSync(ledgerStore, { OffsetDateTime.now(LEDGER_ZONE) }, resolve = { resolveUnresolved(it, resultService720) })
            .run(userId, LedgerService720(session, resultService720), onProgress)
    }

    // === 데이터 초기화 (원본 설정 화면 `_showResetDialog`) ===
    suspend fun resetAll() = withContext(Dispatchers.IO) {
        val chargeUsed = store.readCharge().everUsed
        // 전이 전체를 직렬화(crosscheck R2 G1) — login/logout과 동일 원칙. 락 밖이면 진행 중 로그인의
        // 늦은 커밋이 "전체 초기화 후 자격증명 잔존"을 만든다. 디스크 초기화는 워커의 자격증명·원장
        // 접근과도 직렬화(PurchaseLock 대칭, 허용 중첩 방향 loginMutex ⊃ PurchaseLock 준수).
        loginMutex.withLock {
            PurchaseLock.mutex.withLock { store.clearAll() }
            LedgerLock.mutex.withLock { ledgerStore.clearAll() }
            auth.logout()
            scheduler.cancelAll()  // 삭제된 설정을 참조하는 알람 제거 (원본 대비 의도된 보강)
            _isLoggedIn.value = false
            _balance.value = null
            _autoEnabled.value = false
            _autoGames.value = 0
            _numberConfig.value = NumberConfig720.empty()
            _autoPurchaseDay.value = 5
            _autoPurchaseHour.value = 9
            _autoPurchaseMinute.value = 0
            _balanceAlertEnabled.value = false
            _balanceAlertThreshold.value = 5000
            _dailyBudget.value = 5000
            _weeklyBudget.value = 5000
            _loggedInUserId.value = null
            _lastPurchasedRound.value = 0   // clearAll이 회차·소유 계정 기록도 지운다 — 플로우를 stale로 두지 않는다.
            _autoLoginFailed.value = false
            _supportDot.value = false  // clearAll이 기기 키·"확인 필요"도 지운다
            // 초기화 = 메모리·디스크 모두 기본값으로 확정 — 하이드레이션 상태도 일관되게(저장 게이트·amber 해제).
            _hydrated.value = true
            _hydrationFailed.value = false
        }
        if (chargeUsed) clearChargeWebData()
        _charge.value = ChargeView.EMPTY
    }

    // === 예치금 자동 충전(실험) ===

    /** 화면 진입·포그라운드 복귀 때 워커가 바꾼 충전 상태를 다시 읽는다. 살아 있는 프로세스에 남은 진행 중 시도도 복구한다. */
    suspend fun refreshCharge() = withContext(Dispatchers.IO) {
        recoverStaleCharge()
        runCatching { _charge.value = store.readCharge().view() }
    }

    /**
     * 앞선 충전이 결과를 쓰기 전에 프로세스가 끝났으면 미확인·정지로 바꾸고 알린다. 충전은 PurchaseLock 안에서만
     * 돌므로, 락을 바로 얻으면 진행 중인 충전이 없다는 뜻이다(워커도 락 안에서 같은 복구를 한다).
     */
    private fun recoverStaleCharge() {
        if (!PurchaseLock.mutex.tryLock()) return
        try {
            AutoChargeStep.recoverStale(appContext, store)
        } catch (_: Exception) {
        } finally {
            PurchaseLock.mutex.unlock()
        }
    }

    sealed interface ChargeLink {
        data class Linked(val maintenance: Boolean) : ChargeLink
        data object NotLinked : ChargeLink
        data object Failed : ChargeLink
    }

    /** 켜기 시트 단계 0: 케이뱅크 간편충전 연결 확인(읽기만, 돈 안 움직임). */
    suspend fun checkChargeLink(): ChargeLink = withContext(Dispatchers.IO) {
        try {
            val info = ChargeSite(session).easyChargeInfo()
            when {
                !info.linked -> ChargeLink.NotLinked
                else -> ChargeLink.Linked(maintenance = info.maintenance || !info.usable)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ChargeLink.Failed
        }
    }

    /** 켜기 흐름의 마지막 단계: 비밀번호·금액·동의 일시·고지 판을 한꺼번에 저장한다(SPEC AC1). */
    suspend fun enableCharge(pin: String, amount: Int) = withContext(Dispatchers.IO) {
        val owner = requireNotNull(_loggedInUserId.value ?: store.getCredentials().userId) { "로그인이 필요합니다." }
        updateCharge { it.enable(pin, amount, CHARGE_NOTICE_VERSION, nowIso(), owner) }
    }

    /** 끄기: 확인 없이 바로 비밀번호를 지운다. 기록은 남는다(F6·F11). */
    suspend fun disableCharge() = withContext(Dispatchers.IO) { updateCharge { it.disable() } }

    suspend fun changeChargePin(pin: String) = withContext(Dispatchers.IO) { updateCharge { it.changePin(pin) } }

    suspend fun setChargeAmount(amount: Int) = withContext(Dispatchers.IO) { updateCharge { it.changeAmount(amount) } }

    /** 정지에서 다시 켜기. [reconsent]는 고지 판이 바뀐 뒤 바뀐 고지를 본 경우. */
    suspend fun resumeCharge(newPin: String?, reconsent: Boolean) = withContext(Dispatchers.IO) {
        updateCharge { d -> d.resume(newPin).let { if (reconsent) it.reconsent(CHARGE_NOTICE_VERSION, nowIso()) else it } }
    }

    suspend fun reconsentCharge() = withContext(Dispatchers.IO) {
        updateCharge { it.reconsent(CHARGE_NOTICE_VERSION, nowIso()) }
    }

    /** 정지 중이거나 충전 진행 중이면 지우지 않는다(화면은 그때 버튼 대신 안내를 보인다). */
    suspend fun clearChargeHistory() = withContext(Dispatchers.IO) { updateCharge { it.clearHistory() ?: it } }

    private fun updateCharge(change: (ChargeData) -> ChargeData) {
        _charge.value = store.updateCharge(change).view()
    }

    private fun nowIso(): String = OffsetDateTime.now(LEDGER_ZONE).toString()

    /** 화면별 ViewModel 팩토리(컴포지션 루트가 컨테이너 주입). */
    val viewModelFactory: ViewModelProvider.Factory = viewModelFactory {
        initializer { HomeViewModel(this@AppContainer) }
        initializer { PurchaseSetupViewModel(this@AppContainer) }
        initializer { HistoryViewModel(this@AppContainer) }
        initializer { SettingsViewModel(this@AppContainer) }
    }
}

/**
 * Application 서브클래스 — 프로세스 1개당 [AppContainer] 1개(applicationContext 기반).
 * 매니페스트 `android:name=".AutoLotto720Application"`로 등록.
 */
class AutoLotto720Application : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

/** Compose/Activity에서 앱 스코프 컨테이너 접근. */
val Context.appContainer: AppContainer
    get() = (applicationContext as AutoLotto720Application).container

/**
 * 실패 2분류(순수) — 720 `PurchaseService720`는 645와 달리 **결과 불명**(비-JSON/복호화 실패 응답,
 * 미지 resultCode)도 `DhlotteryException`으로 던진다. 그 메시지에 심긴 "결과 불명" 표식을 보고
 * 서버 확정 거절(재시도 안전)과 결과 불명(재시도 유도 금지)을 가른다 — 비멱등 connPro 뒤일 수 있어
 * 오분류는 곧 중복 결제 위험. 서비스가 문구를 바꿔도 이 표식은 유지해야 한다
 * (`PurchaseService720Test`의 "html error response treated as unknown result"가 서비스 쪽을 고정).
 */
fun isUnknownResultMessage(message: String?): Boolean = message?.contains("결과 불명") == true

/** 실패 2분류 결과(순수) — [Rejected]=서버 확정 거절(재시도 안전), [Unknown]=결과 불명(재시도 유도 금지). */
sealed interface PurchaseFailure {
    val cause: Throwable
    data class Rejected(override val cause: Throwable) : PurchaseFailure
    data class Unknown(override val cause: Throwable) : PurchaseFailure
}

/**
 * 구매 실패를 재시도 안전(Rejected)/금지(Unknown)로 가르는 순수 함수(F14).
 * 720 `PurchaseService720`는 645와 달리 결과 불명도 `DhlotteryException`으로 던지므로,
 * DhlotteryException이면서 "결과 불명" 표식이 **없을 때만** 확정 거절(Rejected)로 본다.
 * 그 외(표식 있는 DhlotteryException, 비-DhlotteryException 전부)는 비멱등 connPro 뒤일 수 있어 Unknown.
 */
fun classifyPurchaseFailure(e: Throwable): PurchaseFailure = when {
    e is DhlotteryException && !isUnknownResultMessage(e.message) -> PurchaseFailure.Rejected(e)
    else -> PurchaseFailure.Unknown(e)
}

/**
 * 계정 스코프 회차 가드(순수, F4) — 기록 소유자가 현재 계정과 다르면 0(=이 계정 미구매)으로 본다.
 * 로그인 시 기록을 리셋하지 않고 판정 시점에 대조 → 계정 A→B→A에서 A 자기 가드가 지워지던 홀을 막는다.
 * owner=null은 **레거시 기록**(소유 계정 키 신설 이전) — 기기 스코프였던 원 동작대로 현재 계정 것으로 신뢰한다.
 * 엄격 비교로 0을 주면 업데이트 직후 이미 구매한 회차를 다시 사 중복결제(G1). loadSettings 백필이 이후 스탬프한다.
 * 단일 슬롯 한계: A→B(구매)→A는 B가 슬롯을 덮어 여전히 못 막는다("autolotto 정책 그대로" 수용).
 */
fun accountScopedRound(recordedRound: Int, recordedOwner: String?, currentUserId: String?): Int =
    if (currentUserId != null && (recordedOwner == null || recordedOwner == currentUserId)) recordedRound else 0

/** G1 백필 판정(순수) — 레거시(owner 없는) 회차 기록이 있고 로그인돼 있으면 현재 계정으로 1회 스탬프한다. */
fun shouldBackfillOwner(recordedRound: Int, recordedOwner: String?, currentUserId: String?): Boolean =
    recordedRound > 0 && recordedOwner == null && currentUserId != null

/** Mutex 내 구매 게이트(순수) — 판매 종료·회차 변경은 모드 공통 중단, 회차 가드는 첫 구매에만. */
enum class PurchaseGate { PROCEED, ALREADY_PURCHASED, ROUND_CHANGED, SALE_CLOSED }

fun purchaseGate(extra: Boolean, recordedRound: Int, currentRound: Int, expectedRound: Int, saleOpen: Boolean): PurchaseGate = when {
    !saleOpen -> PurchaseGate.SALE_CLOSED
    currentRound != expectedRound -> PurchaseGate.ROUND_CHANGED
    !extra && recordedRound >= currentRound -> PurchaseGate.ALREADY_PURCHASED
    else -> PurchaseGate.PROCEED
}

/** 예산 한도 방어 경계(원) — UI coerceBudget(SettingsScreen)과 동일. money-path 하한/상한 클램프. */
private const val BUDGET_MIN = 1000
private const val BUDGET_MAX = 150000

/** 설정 기준 시도 금액(원) — 세트 수×5,000, 슬롯 모드 게임수×1,000. */
fun attemptAmount(config: NumberConfig720): Int =
    if (config.setMode) config.setCount * SET_PRICE else config.gameCount * 1000

/** 추가 구매 시도 금액(원) — 모든조 세트 5,000, 완전자동 게임수×1,000. */
fun extraAttemptAmount(extraSet: Boolean, autoGames: Int): Int =
    if (extraSet) SET_PRICE else autoGames * 1000

/**
 * 구버전 "매수→전부자동" 마이그레이션 산출물 판정(순수) — rev=1이고 수동/반자동 슬롯이 없는 저장본만 정리 대상.
 * **세트 모드는 제외**: 세트는 조 편집이 없어 빈 슬롯이 정상이고 의도적 사용자 선택(schema v2)이라 레거시 산출물이 아니다.
 * 이 제외가 없으면 세트를 첫 저장(rev=1)한 사용자의 설정이 loadNumberConfig에서 매번 슬롯 모드로 초기화된다.
 */
fun isLegacyAutoMigrationArtifact(config: NumberConfig720): Boolean =
    config.revision == 1L && !config.setMode &&
        config.slots.none { it is Slot720.SemiAuto || it is Slot720.Manual }

/**
 * connPro 선기록 JSON {round, epochDay, amount, ledgerOk, owner} — 앞 셋은 check(pending=…)와 동일 필드.
 * [ledgerOk]=이 시도 금액이 **원장에 이미 기록됐는가**. 결과 불명 확증 시 기대 금액을 정확히 계산하는 데 쓴다
 * ([expectedRoundAmount] 참조) — 없거나 false면 미기록으로 보수 평가하므로 레거시 PENDING도 안전하다.
 * [owner]=이 PENDING을 만든 계정. 해소 판정은 이 계정의 내역으로만 해야 한다([canSettlePendingAs] 참조).
 */
fun pendingJson(round: Int, epochDay: Long, amount: Int, ledgerOk: Boolean = false, owner: String? = null): String =
    org.json.JSONObject().put("round", round).put("epochDay", epochDay).put("amount", amount)
        .put("ledgerOk", ledgerOk).apply { if (owner != null) put("owner", owner) }.toString()

/** PENDING JSON의 원장 반영 마커 — 없거나 손상이면 false(미기록으로 보수 평가, fail-closed). */
fun parsePendingLedgerOk(json: String?): Boolean {
    if (json.isNullOrBlank()) return false
    return runCatching { org.json.JSONObject(json) }.getOrNull()?.optBoolean("ledgerOk", false) ?: false
}

/** PENDING JSON의 소유 계정 — 없거나 손상이면 null(레거시 기록). */
fun parsePendingOwner(json: String?): String? {
    if (json.isNullOrBlank()) return null
    val o = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return null
    return o.optString("owner").takeIf { it.isNotBlank() }
}

/**
 * 이 PENDING을 [currentUserId] 계정의 내역으로 해소해도 되는가(순수).
 *
 * PENDING은 계정 무관 단일 슬롯이라 계정 A의 미결이 남은 채 B로 전환될 수 있다. 그 상태로 B의 내역·원장을
 * 써서 확증하면 A의 시도를 B의 티켓이 증명하는 꼴이 되고, 회차 가드가 `setLastPurchase(round, B)`로
 * 스탬프되면서 [accountScopedRound]가 A 복귀 시 가드를 무효로 판정한다 → A가 같은 회차를 재구매(이중결제).
 *
 * 레거시(owner 없는) PENDING은 **해소하지 않는다** — 회차 가드의 owner=null 백필과는 방향이 반대다.
 * 그쪽은 "못 막으면 재구매"라 신뢰가 안전 측이지만, 여기서는 "잘못 풀면 재구매"라 불신이 안전 측이다.
 * 미해소 PENDING은 그 회차를 봉쇄할 뿐 돈을 잃지 않는다.
 */
fun canSettlePendingAs(pendingOwner: String?, currentUserId: String?): Boolean =
    pendingOwner != null && currentUserId != null && pendingOwner == currentUserId

/**
 * 결과 불명 확증에 쓸 "이 회차에 청구된 것으로 계산한 총액"(순수).
 *
 * [roundSpend]=원장에 기록된 이 회차 지출, [pendingAmount]=미결 시도 금액,
 * [pendingInLedger]=그 시도가 이미 [roundSpend]에 포함됐는가.
 *
 * 포함됐으면 [roundSpend]가 곧 총액이고, 아니면 더해야 한다. `max()`로 뭉개면 안 된다 —
 * "첫 구매 5,000 성공(원장 기록) + 추가 1,000 결과 불명(원장 기록 실패)"에서 max는 5,000을 내놓아
 * 첫 구매 티켓 5장만으로 추가 구매가 오확정되고, 이 변경이 막으려던 이중결제 창이 그대로 열린다.
 */
fun expectedRoundAmount(roundSpend: Int, pendingAmount: Int, pendingInLedger: Boolean): Int =
    if (pendingInLedger) roundSpend else roundSpend + pendingAmount

/** PENDING JSON → SpendEntry(없거나 손상·round 필드 없음이면 null). */
fun parsePending(json: String?): SpendEntry? {
    if (json.isNullOrBlank()) return null
    val o = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return null
    if (!o.has("round")) return null
    // 음수 amount/epochDay는 손상 PENDING — BudgetGuard.check의 pToday/pRound에 음수로 기여해 예산 검사를
    // 완화(money 가드 fail-open)하므로 거절한다(parseLedger의 amount<0 스킵과 대칭, fail-closed).
    val amount = o.optInt("amount", -1)
    val epochDay = o.optLong("epochDay", -1)
    if (amount < 0 || epochDay < 0) return null
    return SpendEntry(o.optInt("round"), epochDay, amount)
}

/**
 * 서버 구매 내역이 이 회차에 "청구된 것으로 계산한 금액"([expectedAmount])을 **전부** 설명하는가(순수).
 *
 * 결과 불명(서버 응답 미확인) 상황의 유일한 확증 수단 — 앱이 결제 성립을 스스로 판정하지 못하면
 * 사용자에게 "구매 결과 확인 필요"를 떠넘기고 그 회차 재구매를 봉쇄하는 것 말고 할 수 있는 게 없다.
 *
 * 티켓 **존재**만으로 판정하면 안 된다 — "성공한 첫 구매 + 결과 불명 추가 구매"에서 첫 구매 티켓이 추가
 * 구매를 증명해 이중결제 창이 열린다. `서버 금액 ≥ 기대 금액`이어야 우리가 청구로 계산한 결제가 전부
 * 서버에 존재한다 = 미확인 결제 없음.
 *
 * fail-closed: 세션 만료·조회 실패는 [HistoryService720]가 빈 목록으로 돌려주므로 serverAmount=0 → false.
 * 부분 성공으로 티켓이 모자란 경우도 false — 미확정 게임이 남아 PENDING을 유지해야 한다.
 *
 * **호출부 계약**: true라고 곧바로 clearPendingPurchase 하면 안 된다. PENDING은 "커밋 실패 시 백업 가드"
 * 역할도 겸하므로(결제 성공 + setLastPurchase/recordSpend 실패 → PENDING만 남는 상태), 해제 전에
 * `setLastPurchase`·`recordSpend`를 **재커밋**하고 둘 다 성공했을 때만 해제해야 한다(instantPurchase의
 * `committed && ledgerOk` 불변식과 동일). 해제는 진행 중 구매와 경합하지 않도록 [PurchaseLock] 안에서.
 *
 * 알려진 한계(수용): 이 판정은 **금액 커버리지**이지 인과 증명이 아니다. 티켓이 이번 시도로 생겼음을
 * 확인할 식별자가 없다(결과 불명이라 주문번호를 못 읽었고, 원장 응답도 주문번호를 싣지 않는다).
 * 따라서 같은 계정이 **앱 밖 채널**(동행복권 웹·다른 기기)로 같은 회차를 사면 serverAmount가 부풀어,
 * 실제로는 실패한 앱 시도가 확증될 수 있다 — "앱이 이 계정의 유일한 구매 경로"라는 가정 위에 선 설계다.
 * (내역 조회는 로그인 계정 단위라 *다른 계정*의 티켓이 섞이는 경로는 없다.) 결제 전 티켓 스냅샷을 남겨
 * 증분만 보는 방식이 정답이지만 매 구매에 조회 왕복이 붙어 수용하지 않았다. 오확정 방향은 "실패를 성공으로"
 * 이며 이중결제 방향은 아니다 — 회차 가드가 서고 PENDING이 풀릴 뿐이다.
 */
fun isRoundCoveredByHistory(round: Int, expectedAmount: Int, tickets: List<Ticket720>): Boolean {
    if (expectedAmount <= 0) return false
    val serverAmount = tickets.count { it.round == round } * 1000   // 720은 1게임=1,000원(세트 5게임=5,000원)
    return serverAmount > 0 && serverAmount >= expectedAmount
}

/** 예산 한도 초과로 결제에 진입하지 못한 경우 — 재시도 유도 금지. 이번 시도 금액과 한도 값만 담고 표시는 UI가 리소스로 매핑. */
class BudgetExceededException(val attempt: Int, val daily: Int, val weekly: Int) : Exception("budget exceeded")

/** 저장할 다음 설정(순수). revision은 단조 증가하고, [setCount]가 null이면 [current]의 세트 수를 유지한다. */
fun nextSavedConfig(current: NumberConfig720, slots: List<Slot720>, fallback: FallbackPolicy, setMode: Boolean, setCount: Int?): NumberConfig720 =
    NumberConfig720(slots, fallback, NumberConfig720.CURRENT_SCHEMA, current.revision + 1, setMode, setCount ?: current.setCount)
