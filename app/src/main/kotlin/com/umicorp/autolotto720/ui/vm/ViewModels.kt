package com.umicorp.autolotto720.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.umicorp.autolotto720.AppContainer
import com.umicorp.autolotto720.BudgetExceededException
import com.umicorp.autolotto720.data.AutoRunRecord
import com.umicorp.autolotto720.data.FallbackPolicy
import com.umicorp.autolotto720.data.Ledger
import com.umicorp.autolotto720.data.LedgerSummary
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.Slot720
import com.umicorp.autolotto720.data.Ticket720
import com.umicorp.autolotto720.data.WinningNumbers720
import com.umicorp.autolotto720.data.summarize
import com.umicorp.autolotto720.dhlottery.PurchaseResult720
import com.umicorp.autolotto720.dhlottery.Round720
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import kotlin.coroutines.cancellation.CancellationException

/**
 * 화면별 ViewModel (원본 Riverpod 화면 상태 포트, Task11~14에서 연금복권720+로 전환).
 *
 * 공유 반응형 상태(로그인·잔액·자동구매설정·언어·잔액알림)는 [AppContainer]가 단일 출처로 들고
 * 있고(원본 전역 프로바이더와 1:1), ViewModel은 그 StateFlow를 그대로 재노출 + 화면-로컬 상태와
 * 액션만 갖는다. suspend 서비스 호출은 전부 viewModelScope에서 수행한다.
 *
 * UI는 단위테스트 불가 → 검증은 컴파일 + assembleDebug. 실제 화면 배선은 Slice 5b.
 */

/** 홈: 카운트다운(목요일 19:05 추첨) + 지난 회차 720 당첨번호 + 잔액/자동구매 상태(공유). */
class HomeViewModel(private val container: AppContainer) : ViewModel() {
    val isLoggedIn = container.isLoggedIn
    val autoLoginFailed = container.autoLoginFailed
    val hydrationFailed = container.hydrationFailed
    val balance = container.balance

    /** amber 클라우드 아이콘 탭 — 설정 하이드레이션·자동 로그인 수동 재시도(공용 복구 경로). */
    fun retryConnect() {
        viewModelScope.launch {
            container.ensureHydrated()
            container.autoLogin()
        }
    }
    val autoEnabled = container.autoEnabled
    val autoPurchaseDay = container.autoPurchaseDay
    val autoPurchaseHour = container.autoPurchaseHour
    val autoPurchaseMinute = container.autoPurchaseMinute
    val balanceAlertEnabled = container.balanceAlertEnabled
    val balanceAlertThreshold = container.balanceAlertThreshold

    fun lastAutoRun(): AutoRunRecord? = container.store.getLastAutoRun()

    /** 지금 판매 중(=다가오는 추첨)인 회차. 카운트다운 헤더용. */
    val currentRound: Int get() = Round720.getUpcomingDrawRound()

    private val _winning = MutableStateFlow<WinningNumbers720?>(null)
    val winning: StateFlow<WinningNumbers720?> = _winning.asStateFlow()
    private val _loadingNumbers = MutableStateFlow(false)
    val loadingNumbers: StateFlow<Boolean> = _loadingNumbers.asStateFlow()

    init { fetchWinningNumbers() }

    /**
     * 최신 완료 회차(현재-추첨) 당첨번호 조회. 추첨(목 19:05) 직후엔 아직 결과가 게시되지 않아
     * null이 올 수 있어 그 경우 직전 회차로 폴백 — 홈 카드가 비지 않게 한다(R2 codex#12).
     * 둘 다 실패하면 기존 값을 유지(원본 debugPrint 후 무시와 동일).
     */
    fun fetchWinningNumbers() {
        viewModelScope.launch {
            _loadingNumbers.value = true
            val latest = Round720.getLatestCompletedRound()
            val result = runCatching { container.resultService720.getWinningNumbers(latest) }.getOrNull()
                ?: runCatching { container.resultService720.getWinningNumbers(latest - 1) }.getOrNull()
            result?.let { _winning.value = it }
            _loadingNumbers.value = false
        }
    }

    /** 당겨서 새로고침: 당첨번호 + 잔액 + 구매 회차 가드(워커가 백그라운드에서 갱신했을 수 있음 — 설계 명시, F8). */
    fun refreshAll() {
        fetchWinningNumbers()
        viewModelScope.launch { container.refreshBalance() }
        viewModelScope.launch { container.refreshLastPurchasedRound() }
    }
}

/**
 * "번호" 탭(수동 게임 설정, 설계 §3~§10): 5슬롯 sealed 상태 + 폴백정책 설정을 저장한다.
 * **설정 저장은 예약 자동구매를 무장하지 않는다**(저장 ≠ 구매 — 설계 §9).
 *
 * 즉시 구매([instantState] 상태머신)는 이와 별개로, 사용자가 CTA를 눌러 확인 다이얼로그까지 통과했을
 * 때만 실결제를 개시한다(645 docs/DESIGN-instant-purchase.md 포트 — 자동 재시도 없음, 판매시간·회차
 * 게이트는 탭·확정 두 시점에서 재검증, 최종 판정은 [AppContainer.instantPurchase]의 구매 Mutex 안).
 */
class PurchaseSetupViewModel(private val container: AppContainer) : ViewModel() {
    val autoEnabled = container.autoEnabled
    val config = container.numberConfig

    /** 하이드레이션 성공 전 저장 차단용 — 로드 실패 상태의 빈 슬롯이 실데이터를 덮어쓰는 유실 방지. */
    val hydrated = container.hydrated

    fun setAutoEnabled(v: Boolean) { viewModelScope.launch { container.setAutoEnabled(v) } }

    /** committed 5슬롯+폴백정책+세트모드 저장(revision 단조 증가). 구매는 활성화하지 않는다. */
    fun saveConfig(slots: List<Slot720>, fallback: FallbackPolicy, setMode: Boolean) {
        viewModelScope.launch { container.saveNumberConfig(slots, fallback, setMode) }
    }

    /**
     * 세트 토글 전용 — commit 완료를 대기하고 성공 여부를 반환한다(호출자가 성공 시에만 `saved`를 켠다).
     * 컨테이너의 [AppContainer.saveNumberConfig]가 configMutex로 저장 순서를 직렬화하므로, 빠른 토글에도
     * 디스크가 마지막 토글 상태로 확정된다. 미저장 상태에선 CTA 첫 구매 가드가 결제를 막아 화면≠디스크로 인한 오결제를 차단.
     */
    suspend fun saveConfigAwait(slots: List<Slot720>, fallback: FallbackPolicy, setMode: Boolean, setCount: Int): Boolean =
        container.saveNumberConfig(slots, fallback, setMode, setCount)

    val dailyBudget = container.dailyBudget
    val weeklyBudget = container.weeklyBudget

    // === 즉시 구매 (저장 버튼 아래 CTA — 645 docs/DESIGN-instant-purchase.md의 720 포트) ===

    val isLoggedIn = container.isLoggedIn
    val lastPurchasedRound = container.lastPurchasedRound

    /** 지금 판매 중(=다가오는 추첨)인 회차. CTA 모드(첫/추가) 분기용. */
    val currentRound: Int get() = Round720.getUpcomingDrawRound()

    /**
     * 즉시 구매 다이얼로그 상태머신.
     * Idle → (탭) ConfirmingFirst | PickingExtra | NeedsSetup | SaleClosed
     *      → (확정) InProgress → Success | AlreadyPurchased | SaleClosed | RoundChanged | Error
     *      → (닫기) Idle
     * ConfirmingFirst는 탭 시점 저장 설정 스냅샷을 담아 확인창 표시 내용 = 실제 구매 내용을 보장.
     */
    sealed interface InstantState {
        data object Idle : InstantState
        data object NeedsSetup : InstantState         // 저장된 게임 0개 — 설정·저장 안내(스낵바)
        data class ConfirmingFirst(val round: Int, val config: NumberConfig720) : InstantState {
            val games: Int get() = config.gameCount
        }
        /** [setMode]=저장 설정이 세트 모드면 추가도 모든조 세트(1세트), 아니면 완전자동 게임수 선택. [setCount]=저장한 세트 수. */
        data class PickingExtra(val round: Int, val setMode: Boolean, val setCount: Int) : InstantState
        /** [sets]가 2 이상이면 지금 [set]번째 세트를 사는 중이다. 세트 시작 전·슬롯 모드는 0. */
        data class InProgress(val set: Int = 0, val sets: Int = 0) : InstantState
        data object AlreadyPurchased : InstantState   // 첫 구매 확정 직전 워커 선점
        data object SaleClosed : InstantState         // 탭·확정 시점 판매시간 재검증 실패
        data object RoundChanged : InstantState       // 확정 회차 ≠ 실제 회차 — 구매 없이 취소
        /** 예산 한도 초과 — 이번 시도 금액과 한도 값만 담고 문구는 컴포저블이 인앱 언어로 해석(재시도 유도 아님). */
        data class BudgetExceeded(val attempt: Int, val daily: Int, val weekly: Int) : InstantState
        /** [guardSaved]=false: 결제 성공했으나 로컬 회차 가드 저장 실패 — 예약 자동구매 중단됨(경고 병기). [setMode]=세트 단위 결과 창. */
        data class Success(val result: PurchaseResult720, val guardSaved: Boolean = true, val setMode: Boolean = false) : InstantState
        data class Error(val message: String?, val unknown: Boolean) : InstantState
    }

    private val _instantState = MutableStateFlow<InstantState>(InstantState.Idle)
    val instantState: StateFlow<InstantState> = _instantState.asStateFlow()

    /**
     * 지금(KST)이 판매시간인지 — CTA 표시용. 확정 시점에도 재검증한다.
     * 720 규칙: 목 17:00~23:59 구매 금지(현 회차는 목 17:00 마감, 다음 회차는 금 00:00 개시) —
     * [SettingsViewModel.isValidPurchaseTime]→[Round720.isScheduleBlocked] 단일 판정 재사용(645 토/일 규칙 아님).
     */
    fun isSaleOpenNow(): Boolean {
        val now = ZonedDateTime.now(Round720.KST)
        return SettingsViewModel.isValidPurchaseTime(now.dayOfWeek.value, now.hour, now.minute)
    }

    /** 탭 판정 코루틴 핸들 — 이중 탭으로 판정 코루틴이 둘 뜨는 것 자체를 차단. */
    private var tapJob: Job? = null

    /** CTA 탭: 게이트 재검증 후 모드 분기(첫 구매/추가/설정 유도). 저장된 설정 기준. */
    fun onInstantTap() {
        if (_instantState.value != InstantState.Idle || tapJob?.isActive == true) return
        tapJob = viewModelScope.launch {
            if (!isSaleOpenNow()) {                                 // 표시가 stale했던 경우 — 사유 표시
                advanceFromIdle(InstantState.SaleClosed)
                return@launch
            }
            runCatching { container.refreshLastPurchasedRound() }
                .onFailure { if (it is CancellationException) throw it }
            val round = Round720.getUpcomingDrawRound()
            if (container.lastPurchasedRound.value >= round) {
                val saved = container.numberConfig.value
                advanceFromIdle(InstantState.PickingExtra(round, saved.setMode, saved.setCount))
                return@launch
            }
            val saved = container.numberConfig.value
            advanceFromIdle(
                if (saved.gameCount == 0) InstantState.NeedsSetup
                else InstantState.ConfirmingFirst(round, saved),
            )
        }
    }

    /**
     * Idle일 때만 상태 전이. 빠른 이중 탭으로 코루틴이 둘 뜨면 늦게 복귀한 쪽이 진행 중
     * 상태(InProgress 등)를 다이얼로그 단계로 되돌려 재확정(=이중 결제) 여지를 만들 수 있어,
     * 상태 기록 직전에 선점 여부를 재확인한다(viewModelScope=Main 단일 스레드라 원자적).
     */
    private fun advanceFromIdle(next: InstantState) {
        if (_instantState.value == InstantState.Idle) _instantState.value = next
    }

    /** 첫 구매 확정 — 탭 시점 저장 설정 스냅샷 그대로 실행. 최종 회차·가드 재판정은 컨테이너 Mutex 안. */
    fun confirmFirst() {
        val s = _instantState.value as? InstantState.ConfirmingFirst ?: return
        launchPurchase(setMode = s.config.setMode) { onSetStart ->
            container.instantPurchase(extra = false, expectedRound = s.round, autoGames = 0, config = s.config, onSetStart = onSetStart)
        }
    }

    /** 추가 구매 확정 — 완전자동(조·번호 자동) [games]게임. 가드로 막지 않음(서버 한도 위임), 회차만 대조. */
    fun confirmExtra(games: Int) {
        val s = _instantState.value as? InstantState.PickingExtra ?: return
        launchPurchase(setMode = false) {
            container.instantPurchase(extra = true, expectedRound = s.round, autoGames = games, config = null, extraSet = false)
        }
    }

    /** 추가 구매 확정 — 모든조 세트(5조 동일 새 자동번호 1매씩, ₩5,000). 저장 세트 모드일 때만 노출. */
    fun confirmExtraSet() {
        val s = _instantState.value as? InstantState.PickingExtra ?: return
        launchPurchase(setMode = true) { onSetStart ->
            container.instantPurchase(extra = true, expectedRound = s.round, autoGames = 0, config = null, extraSet = true, onSetStart = onSetStart)
        }
    }

    fun dismissInstant() {
        if (_instantState.value is InstantState.InProgress) return  // 진행 중 닫기 금지
        _instantState.value = InstantState.Idle
    }

    private fun launchPurchase(setMode: Boolean, block: suspend (onSetStart: (Int, Int) -> Unit) -> PurchaseResult720?) {
        if (_instantState.value is InstantState.InProgress) return  // 중복 확정 no-op
        if (!isSaleOpenNow()) {                                     // 확정 시점 판매시간 재검증
            _instantState.value = InstantState.SaleClosed
            return
        }
        _instantState.value = InstantState.InProgress()
        val onSetStart = { set: Int, sets: Int ->
            _instantState.update { if (it is InstantState.InProgress) InstantState.InProgress(set, sets) else it }
        }
        viewModelScope.launch {
            _instantState.value = try {
                val r = block(onSetStart)
                if (r == null) InstantState.AlreadyPurchased else InstantState.Success(r, setMode = setMode)
            } catch (e: AppContainer.PurchaseRecordFailedException) {
                InstantState.Success(e.result, guardSaved = false, setMode = setMode)   // 결제 성공·로컬 가드 저장 실패(예약 자동구매 중단)
            } catch (e: AppContainer.SaleClosedException) {
                InstantState.SaleClosed                              // 락 대기 중 판매 종료
            } catch (e: AppContainer.RoundChangedException) {
                InstantState.RoundChanged                            // 구매 요청 없이 취소됨
            } catch (e: AppContainer.PurchaseResultUnknownException) {
                InstantState.Error(message = null, unknown = true)
            } catch (e: BudgetExceededException) {
                // 값만 상태로 넘기고 문구는 컴포저블이 stringResource로 해석 — 인앱 언어 오버라이드 반영.
                InstantState.BudgetExceeded(e.attempt, e.daily, e.weekly)
            } catch (e: Exception) {
                if (e is CancellationException) throw e              // 취소는 Error로 오분류하지 않고 전파(F1)
                InstantState.Error(message = e.message, unknown = false)
            }
        }
    }
}

/**
 * 기록(Task13): 로그인 상태면 dhlottery에서 720 구매내역(티켓 단위)을 라이브 조회(로컬 DB 없음).
 * [com.umicorp.autolotto720.dhlottery.Feature720.PURCHASE_ENABLED]=false인 동안은
 * [AppContainer.historyService720]가 항상 빈 목록을 반환 — 화면은 빈 상태로 "준비 중"을 알린다.
 *
 * 조회는 3개월 창 단위(동행복권 1회 조회 한도) — 첫 로드는 최근 3개월, "더 보기"가 이전 3개월
 * 창을 이어 붙여 최대 4창(서버 보관 한도 1년)까지 내려간다. 새로고침은 첫 창부터 리셋.
 */
class HistoryViewModel(private val container: AppContainer) : ViewModel() {
    val isLoggedIn = container.isLoggedIn  // 빈 화면 문구 분기용(원본 isLoggedInProvider watch)
    private val _tickets = MutableStateFlow<List<Ticket720>>(emptyList())
    val tickets: StateFlow<List<Ticket720>> = _tickets.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()
    private val _loadingMore = MutableStateFlow(false)
    val loadingMore: StateFlow<Boolean> = _loadingMore.asStateFlow()
    private val _canLoadMore = MutableStateFlow(false)
    val canLoadMore: StateFlow<Boolean> = _canLoadMore.asStateFlow()
    /**
     * 조회 실패 여부. 메시지(String?)가 아니라 Boolean인 이유: 예외의 message가 null이면
     * 실패가 통째로 사라져 화면이 "기록 없음"으로 위장됐다(실제 사용자 리포트).
     */
    private val _loadFailed = MutableStateFlow(false)
    val loadFailed: StateFlow<Boolean> = _loadFailed.asStateFlow()

    /** 회차 → 당첨번호(헤더 미니볼용). 추첨완료 회차만 채워진다 — 없으면 헤더 볼 생략. */
    private val _winningNumbers = MutableStateFlow<Map<Int, WinningNumbers720>>(emptyMap())
    val winningNumbers: StateFlow<Map<Int, WinningNumbers720>> = _winningNumbers.asStateFlow()

    /** 다음 "더 보기" 창의 끝 날짜 다음 날(= 마지막으로 로드한 창의 시작일). */
    private var oldestStart: LocalDate = LocalDate.now()
    private var windowsLoaded = 0

    /** 현재 목록의 주인 계정 — 계정 전환 시 이전 계정 내역 잔존 방지(645 crosscheck 포트). */
    private var shownUser: String? = null

    /** 진행 중 조회 — 로그아웃·계정 전환 시 취소해 이전 계정 응답의 늦은 반영을 막는다(crosscheck R1 F4). */
    private var loadJob: Job? = null

    private val _ledger = MutableStateFlow(LedgerUi())
    val ledger: StateFlow<LedgerUi> = _ledger.asStateFlow()
    private var ledgerJob: Job? = null

    init {
        // 로그인 전이 관찰: 재로그인 시 자동 복구(빈 목록), 로그아웃·계정 전환 시 목록 초기화.
        viewModelScope.launch {
            combine(container.isLoggedIn, container.loggedInUserId) { logged, user -> logged to user }
                .collect { (logged, user) ->
                    when {
                        !logged -> {
                            shownUser = null
                            // 목록이 비어 있어도 무조건 — 첫 로드 in-flight 취소가 목적(crosscheck R2 G4).
                            resetList()
                            resetLedger()
                        }
                        // 로그인 직후 userId 발행 전 중간 방출 — 계정 미확정이라 로드하지 않는다
                        // (userId 방출이 곧 뒤따라 아래 분기로 로드된다). 이중 로드 방지(crosscheck R1 F4).
                        user == null -> Unit
                        user != shownUser -> {
                            shownUser = user
                            resetList()
                            resetLedger()
                            loadHistory()
                        }
                        _tickets.value.isEmpty() && !_loading.value -> loadHistory()
                    }
                }
        }
    }

    private fun resetList() {
        // winningNumbers 맵은 계정 무관(공개 데이터)이라 유지 — 회차가 겹치면 재사용된다.
        loadJob?.cancel()
        _tickets.value = emptyList()
        _canLoadMore.value = false
        _loadFailed.value = false   // 이전 계정의 오류 표시 잔존 방지(crosscheck R2)
        oldestStart = LocalDate.now()
        windowsLoaded = 0
    }

    private fun resetLedger() {
        ledgerJob?.cancel()
        _ledger.value = LedgerUi()
    }

    /**
     * 누적 요약: 저장된 원장을 먼저 보이고, 동기화·프리필 진행에 따라 갱신한다. 이미 도는 중이면 건너뛴다.
     * [force]가 아니면(탭 재진입·앱 복귀) 최근 동기화가 있을 때 저장본만 보인다 — 원장은 추첨 뒤에만 바뀐다.
     */
    fun syncLedger(force: Boolean = false) {
        val user = container.loggedInUserId.value ?: return
        if (!container.isLoggedIn.value || ledgerJob?.isActive == true) return
        ledgerJob = viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { container.ledgerStore.load(user) }
            _ledger.update { it.withLedger(saved) }
            val fresh = saved.syncedAt?.isAfter(OffsetDateTime.now().minusMinutes(LEDGER_FRESH_MINUTES)) == true
            if (!force && fresh && saved.prefill?.done == true) return@launch
            try {
                val done = container.syncLedger(user) { l -> _ledger.update { it.withLedger(l) } }
                _ledger.update { it.withLedger(done).copy(failed = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _ledger.update { it.copy(failed = true, prefilling = false) }
            }
        }
    }

    /** 첫 3개월 창 로드(새로고침 겸용 — 더 보기로 쌓인 이전 창은 버리고 리셋). */
    fun loadHistory() {
        if (!container.isLoggedIn.value) return
        syncLedger(force = true)
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _loading.value = true
            _loadFailed.value = false
            try {
                val end = LocalDate.now()
                val start = end.minusMonths(WINDOW_MONTHS)
                // 조회 **시작 전**에 계정을 고정한다 — 조회 도중 전환되면 loaded는 이전 계정 것인데
                // shownUser는 새 계정이 되어, 해소 측 소유자 대조가 통과해 버린다(귀속 오염).
                val owner = shownUser
                val loaded = container.historyService720.fetchPurchases(start, end)
                    .sortedByDescending { it.round }
                _tickets.value = loaded
                // 결과 불명 PENDING을 이 조회 결과로 해소 — "내역 탭에서 확인 후 다시 시도" 안내가 실제로 성립하게 한다.
                // loadJob 밖 별도 코루틴: 구매 진행 중이면 PurchaseLock 대기가 길어져 내역 스피너를 잡아둔다.
                // 실패는 무시(다음 로드가 재시도) — 내역 표시가 목적인 화면을 해소 실패로 막지 않는다.
                // owner를 함께 넘긴다 — 해소는 락을 잡은 뒤 실행되므로 그 사이 계정이 바뀌면 이전 계정의
                // 티켓으로 현재 계정 PENDING을 풀 수 있다(오확정). 컨테이너가 락 안에서 일치를 재확인한다.
                viewModelScope.launch {
                    runCatching { container.reconcilePendingPurchase(loaded, owner) }
                        .onFailure { if (it is CancellationException) throw it }
                }
                oldestStart = start
                windowsLoaded = 1
                _canLoadMore.value = true
                fetchWinningNumbers()
            } catch (e: CancellationException) {
                throw e   // 계정 전환 취소가 오류 문구로 표시되지 않게(crosscheck R1 F4)
            } catch (e: Exception) {
                // HistoryService720이 연결 실패만 던진다(정상 응답 속 개별 스킵은 삼킨다) — 화면은 연결 안내를 띄운다.
                // 이전 목록도 비운다: 남겨두면 새로고침 실패가 "오래된 목록 = 최신"으로 보여
                // 원 리포트("오늘 구매했는데 기록에 없다")가 그대로 재현된다.
                _tickets.value = emptyList()
                _loadFailed.value = true
                _canLoadMore.value = false
            } finally {
                // 취소된 구 Job의 늦은 finally가 새 로드의 스피너를 끄지 않게(crosscheck R3 H3).
                if (isActive) _loading.value = false
            }
        }
    }

    /** 이전 3개월 창 추가 로드. 실패는 조용히 무시 — 버튼이 남아 재시도 가능. */
    fun loadMore() {
        if (_loading.value || _loadingMore.value || !_canLoadMore.value) return
        loadJob = viewModelScope.launch {
            _loadingMore.value = true
            try {
                val end = oldestStart.minusDays(1)
                val start = end.minusMonths(WINDOW_MONTHS)
                val more = container.historyService720.fetchPurchases(start, end)
                _tickets.value = (_tickets.value + more).sortedByDescending { it.round }
                oldestStart = start
                windowsLoaded++
                if (windowsLoaded >= MAX_WINDOWS) _canLoadMore.value = false
                fetchWinningNumbers()
            } catch (_: Exception) {
            } finally {
                // 취소된 구 Job의 늦은 finally 가드 — loadHistory와 대칭(crosscheck R3 H3).
                if (isActive) _loadingMore.value = false
            }
        }
    }

    /**
     * 추첨완료 회차의 당첨번호를 보충(회차 수와 무관하게 HTTP 1회) — 헤더 미니볼용.
     * 부가 UI라 별도 코루틴으로 분리 — 이 조회가 느려도 loading/loadingMore 해제를 붙잡지 않는다
     * (crosscheck R1 F1). [ResultService720.getWinningNumbersMap]은 던지지 않으므로 실패는
     * 조용히 헤더 볼만 생략되고, 빠진 회차는 다음 호출의 need에 남아 자기치유된다.
     */
    private fun fetchWinningNumbers() {
        viewModelScope.launch {
            val need = _tickets.value.filter { it.checked }.mapTo(mutableSetOf()) { it.round } - _winningNumbers.value.keys
            if (need.isEmpty()) return@launch
            val fetched = container.resultService720.getWinningNumbersMap(need)
            // update: 동시 fetch(로드 직후 더 보기 등)의 read-modify-write 유실 방지(crosscheck R1 F2).
            if (fetched.isNotEmpty()) _winningNumbers.update { it + fetched }
        }
    }

    private companion object {
        const val WINDOW_MONTHS = 3L  // 동행복권 1회 조회 한도
        const val MAX_WINDOWS = 4     // 4×3개월 = 서버 보관 한도 1년
    }
}

private const val LEDGER_FRESH_MINUTES = 10L

/** 내역 탭 누적 요약 카드 상태. */
data class LedgerUi(
    val summary: LedgerSummary? = null,
    val prefilling: Boolean = false,
    val prefillReached: LocalDate? = null,
    val failed: Boolean = false,
    val syncedAt: OffsetDateTime? = null,
)

private fun LedgerUi.withLedger(l: Ledger) = copy(
    summary = summarize(l.rows),
    prefilling = l.prefill?.done != true,
    prefillReached = l.prefill?.nextEnd,
    syncedAt = l.syncedAt,
)

/** 설정: 로그인/로그아웃·잔액·자동구매 설정·언어·잔액알림·초기화. */
class SettingsViewModel(private val container: AppContainer) : ViewModel() {
    val isLoggedIn = container.isLoggedIn
    val balance = container.balance
    val autoEnabled = container.autoEnabled
    val autoGames = container.autoGames
    val autoPurchaseDay = container.autoPurchaseDay
    val autoPurchaseHour = container.autoPurchaseHour
    val autoPurchaseMinute = container.autoPurchaseMinute
    val balanceAlertEnabled = container.balanceAlertEnabled
    val balanceAlertThreshold = container.balanceAlertThreshold
    val dailyBudget = container.dailyBudget
    val weeklyBudget = container.weeklyBudget
    val numberConfig = container.numberConfig
    val language = container.language
    val loggedInUserId = container.loggedInUserId
    val supportDot = container.supportDot

    suspend fun prepareSupportBoard(): String = container.prepareSupportBoard()

    /** 로그인 진행/결과 (스낵바·다이얼로그용). 원본 INVALID_CREDENTIALS 분기 유지. */
    sealed interface LoginState {
        data object Idle : LoginState
        data object InProgress : LoginState
        /** [chargeWiped] = 다른 계정이라 자동 충전 비밀번호·기록을 지웠다(`chargeSnackAccountChanged` 안내). */
        data class Success(val chargeWiped: Boolean = false) : LoginState
        data object InvalidCredentials : LoginState
        data object Error : LoginState
    }

    private val _loginState = MutableStateFlow<LoginState>(LoginState.Idle)
    val loginState: StateFlow<LoginState> = _loginState.asStateFlow()

    fun login(id: String, pw: String) {
        val u = id.trim()
        val p = pw.trim()
        if (u.isEmpty() || p.isEmpty()) return
        viewModelScope.launch {
            _loginState.value = LoginState.InProgress
            _loginState.value = try {
                LoginState.Success(chargeWiped = container.login(u, p))
            } catch (e: Exception) {
                if ((e.message ?: "").contains("INVALID_CREDENTIALS")) LoginState.InvalidCredentials
                else LoginState.Error
            }
        }
    }

    /** 스낵바 표시 후 상태 소비. */
    fun consumeLoginState() { _loginState.value = LoginState.Idle }

    /** @return true = 자동 충전 데이터를 지웠다(`chargeSnackLogout` 안내). */
    suspend fun logout(): Boolean = container.logout()
    fun refreshBalance() { viewModelScope.launch { container.refreshBalance() } }

    /** [DEBUG 전용] 감독 하 단발 1매 실구매 → 결과 문자열 콜백(스낵바 표시용). */
    fun debugTestPurchase(onResult: (String) -> Unit) {
        viewModelScope.launch { onResult(container.debugPurchaseOne()) }
    }

    /** [DEBUG 전용] 자동구매 회차 멱등 가드 리셋 → 예약 워커 재구매 테스트용. */
    fun debugResetRound(onResult: (String) -> Unit) {
        onResult(container.debugResetPurchasedRound())
    }

    fun setAutoEnabled(v: Boolean) { viewModelScope.launch { container.setAutoEnabled(v) } }

    /** 요일 변경. 저장된 시:분과 조합한 후보가 구매 불가 시간이면 false 반환(원본 검증 스낵바). */
    fun setPurchaseDay(day: Int): Boolean {
        if (!isValidPurchaseTime(day, autoPurchaseHour.value, autoPurchaseMinute.value)) return false
        viewModelScope.launch { container.setAutoPurchaseDay(day) }
        return true
    }

    /** 시간 변경. 저장된 요일과 조합한 후보가 구매 불가 시간이면 false 반환. */
    fun setPurchaseTime(hour: Int, minute: Int): Boolean {
        if (!isValidPurchaseTime(autoPurchaseDay.value, hour, minute)) return false
        viewModelScope.launch { container.setAutoPurchaseTime(hour, minute) }
        return true
    }

    fun setLanguage(lang: String) { viewModelScope.launch { container.setLanguage(lang) } }
    fun setBalanceAlertEnabled(v: Boolean) { viewModelScope.launch { container.setBalanceAlertEnabled(v) } }
    fun setBalanceAlertThreshold(v: Int) { viewModelScope.launch { container.setBalanceAlertThreshold(v) } }
    fun setDailyBudget(v: Int) { viewModelScope.launch { container.setDailyBudget(v) } }
    fun setWeeklyBudget(v: Int) { viewModelScope.launch { container.setWeeklyBudget(v) } }
    fun resetAll() { viewModelScope.launch { container.resetAll() } }

    // === 예치금 자동 충전(실험) ===

    val charge = container.charge

    fun refreshCharge() { viewModelScope.launch { container.refreshCharge() } }

    suspend fun checkChargeLink(): AppContainer.ChargeLink = container.checkChargeLink()

    suspend fun enableCharge(pin: CharArray, amount: Int) = consumePin(pin) { container.enableCharge(it, amount) }

    fun disableCharge() { viewModelScope.launch { container.disableCharge() } }

    suspend fun changeChargePin(pin: CharArray) = consumePin(pin) { container.changeChargePin(it) }

    fun setChargeAmount(amount: Int) { viewModelScope.launch { container.setChargeAmount(amount) } }

    suspend fun resumeCharge(newPin: CharArray?, reconsent: Boolean) {
        if (newPin == null) container.resumeCharge(null, reconsent) else consumePin(newPin) { container.resumeCharge(it, reconsent) }
    }

    suspend fun reconsentCharge() = container.reconsentCharge()

    suspend fun clearChargeHistory() = container.clearChargeHistory()

    private suspend fun consumePin(pin: CharArray, save: suspend (String) -> Unit) {
        try {
            save(String(pin))
        } finally {
            pin.fill('\u0000')
        }
    }

    companion object {
        /**
         * 구매 가능 시간 (연금복권720+ 규칙). "지금"이 아니라 저장하려는 후보 스케줄(요일,시,분)을 검증한다(R2 N1):
         * 목 17:00~금 00:00(목 17:00~23:59)은 설정 불가 — 현 회차 판매가 목 17:00 마감이라 목요일 저녁을
         * 스케줄 대상으로 두면 그 주 무구매가 되므로 저장을 막는다. 금 00:00부터 다음 회차 판매라 허용.
         * 스케줄 규칙([Round720.isScheduleBlocked])은 워커 런타임 판매마감 가드([Round720.isSalesClosed])와 독립.
         */
        fun isValidPurchaseTime(day: Int, hour: Int, minute: Int): Boolean =
            !Round720.isScheduleBlocked(day, hour, minute)
    }
}
