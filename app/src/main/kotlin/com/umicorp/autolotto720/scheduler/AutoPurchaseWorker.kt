package com.umicorp.autolotto720.scheduler

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.umicorp.autolotto720.PendingWriteFailedException
import com.umicorp.autolotto720.PurchaseFailure
import com.umicorp.autolotto720.R
import com.umicorp.autolotto720.SetResultTitle
import com.umicorp.autolotto720.SetResultView
import com.umicorp.autolotto720.accountScopedRound
import com.umicorp.autolotto720.attemptAmount
import com.umicorp.autolotto720.buySets
import com.umicorp.autolotto720.charge.AutoChargeStep
import com.umicorp.autolotto720.charge.ChargeNotifier
import com.umicorp.autolotto720.classifyPurchaseFailure
import com.umicorp.autolotto720.interruptedSetResult
import com.umicorp.autolotto720.parsePending
import com.umicorp.autolotto720.pendingJson
import com.umicorp.autolotto720.setResultLineText
import com.umicorp.autolotto720.setResultView
import com.umicorp.autolotto720.data.AutoRunRecord
import com.umicorp.autolotto720.data.BudgetGuard
import com.umicorp.autolotto720.data.BudgetOverrun
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.data.SpendEntry
import com.umicorp.autolotto720.dhlottery.AuthService
import com.umicorp.autolotto720.dhlottery.DhlotteryException
import com.umicorp.autolotto720.dhlottery.DhlotterySession
import com.umicorp.autolotto720.dhlottery.Feature720
import com.umicorp.autolotto720.dhlottery.PartialFailure
import com.umicorp.autolotto720.dhlottery.PurchaseService720
import com.umicorp.autolotto720.dhlottery.Round720
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlin.coroutines.cancellation.CancellationException

/**
 * 구매 직렬화 락 — 예약 워커와 즉시 구매(AppContainer)가 같은 앱 프로세스에서 공유.
 * "자격증명 읽기~구매 실행~회차 기록"이 임계구역: 기록 전에 풀면 상대가 이전 회차 값을 읽는다.
 * 잔액 조회·알림은 락 밖.
 */
object PurchaseLock {
    val mutex = Mutex()
}

/**
 * 자동구매 백그라운드 작업 — 연금복권720+ 포트 (원본 `_onAutoPurchaseAlarm`/645 AutoPurchaseWorker 기반).
 *
 * SecureStore에서 자격증명·설정을 직접 읽고(원본 백그라운드 isolate 직접읽기 패턴 유지),
 * 로그인 → 구매 → 성공/실패 알림 → 끝에서 다음 주 알람 자가재등록.
 *
 * 720 온라인 구매는 클라이언트 사이드 AES 계약이 미확보(720-api-contract.md §4)라
 * [Feature720.PURCHASE_ENABLED]=false인 동안은 로그인/구매를 전혀 시도하지 않고 조용히 무동작한다
 * (호출 시 [PurchaseService720.purchase]가 항상 throw하므로 게이트를 그 앞에서 끊는다).
 *
 * 네트워크는 Worker(코루틴, ~10분 한도)에서 수행 — onReceive 10초 제한 회피.
 */
class AutoPurchaseWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val ctx = applicationContext
    // lazy: 생성(Keystore 접근) 실패가 doWork try 안에서 잡혀 재시도로 흡수되게 (645 crosscheck 포트).
    private val store by lazy { SecureStore(ctx) }

    override suspend fun doWork(): Result {
        var result: Result = Result.success()

        // 1) 실제 자동구매 (원본 _onAutoPurchaseAlarm의 try/catch + 메시지 매핑)
        try {
            executeAutoPurchase()
        } catch (e: Exception) {
            if (e is CancellationException) throw e   // 코루틴 취소는 삼키지 않는다 — 오분류/오보 방지(R3).
            val msg = e.message ?: ""
            // [purchase] 실패는 서버가 요청을 이미 처리했을 수 있어 재전송 금지(중복 결제 방지) → 즉시 알림.
            // 그 이전 단계(자격증명·로그인 등)는 일시 오류일 수 있어 재시도하고, 마지막 시도에만 알린다.
            val ambiguous = isAmbiguousFailure(msg)
            if (!ambiguous && runAttemptCount < MAX_ATTEMPTS - 1) {
                result = Result.retry()
            } else {
                val body = failureBody(msg, e.isConnectivityFailure())
                // 알림 표시 실패가 아래 알람 재등록을 막지 않도록 방어 — show가 throw해도 체인은 이어진다(R2 N2).
                runCatching { notifyAndRecord("⚠️ AutoLotto720 오류", body, 99) }
                    .onFailure { if (it is CancellationException) throw it }
            }
        } finally {
            // 2) 다음 주 알람 재등록 (one-shot 체인) — 자동구매 활성 시에만. 멱등이라 재시도 회차에 또 호출돼도 안전.
            try {
                if (store.getAutoEnabled()) AlarmScheduler(ctx).scheduleAutoPurchase()
            } catch (e: Exception) {
                if (e is CancellationException) throw e   // 코루틴 취소는 삼키지 않는다(R2 N4).
                runCatching { Notifications.show(ctx, "⚠️ AutoLotto720 오류", "알람 재등록에 실패했습니다.", 98) }
                    .onFailure { if (it is CancellationException) throw it }
            }
        }

        return result
    }

    private fun recordRun(title: String, body: String) {
        runCatching { store.setLastAutoRun(AutoRunRecord(System.currentTimeMillis(), title, body)) }
    }

    private fun notifyAndRecord(title: String, body: String, id: Int, tab: String? = null) {
        recordRun(title, body)
        Notifications.show(ctx, title, body, id, tab = tab)
    }

    /** 저장된 앱 언어의 문구 컨텍스트. */
    private fun texts(): Context = ChargeNotifier.localized(ctx, store.getLanguage())

    private fun notifySets(view: SetResultView) {
        val c = texts()
        val title = when (view.title) {
            SetResultTitle.DONE -> R.string.notifyAutoPurchaseDoneTitle
            SetResultTitle.PARTIAL -> R.string.notifyPartialTitle
            SetResultTitle.CHECK_NEEDED -> R.string.notifyCheckNeededTitle
        }
        notifyAndRecord(c.getString(title), view.lines.joinToString("\n") { setResultLineText(c, it) }, setNotificationId(view.title), tab = Notifications.TAB_HISTORY)
    }

    private fun budgetBody(c: Context, round: Int, attempt: Int, overrun: BudgetOverrun): String {
        fun won(amount: Int) = Notifications.formatThousands(amount.toLong())
        return when (overrun) {
            is BudgetOverrun.Round -> c.getString(R.string.notifyBudgetRoundBody, round, won(attempt), won(overrun.remaining))
            is BudgetOverrun.Daily -> c.getString(R.string.notifyBudgetDailyBody, round, won(attempt), won(overrun.remaining))
            is BudgetOverrun.Both -> c.getString(R.string.notifyBudgetBothBody, round, won(attempt), won(overrun.daily), won(overrun.round))
        }
    }

    /** 원본 `_executeAutoPurchase` 포트. 실패 시 `[step] 메시지`로 감싸 던진다(doWork의 매핑이 사용). */
    private suspend fun executeAutoPurchase() {
        var step = "init"
        try {
            val session = DhlotterySession()
            val auth = AuthService(session)

            // 자격증명 읽기~회차 기록 = 즉시 구매(AppContainer.instantPurchase)·수동 로그인(계정 전환 커밋)과
            // 공유하는 임계구역(PurchaseLock). Worker 재실행·중복 알람·번호 탭 즉시 구매·로그인 경합에도
            // 같은 회차를 두 번 사거나 기록이 다른 계정으로 어긋나지 않는다. 잔액 조회·알림은 락 밖(아래).
            step = "read_credentials"
            val (result, config) = PurchaseLock.mutex.withLock {
                // 앞선 실행이 충전 결과를 쓰기 전에 끝났으면 무엇보다 먼저 미확인·정지로 바꾼다(기능을 꺼도).
                step = "charge_recover"
                AutoChargeStep.recoverStale(ctx, store)

                step = "read_credentials"
                val cred = store.getCredentials()
                val userId = cred.userId
                val password = cred.password
                val autoEnabled = store.getAutoEnabled()
                // 번호 탭 설정(조/번호)을 단일 출처로 — 슬롯별 자동/반자동/수동을 그대로 산다(매수만이 아님).
                val config = NumberConfig720.fromJson(store.getNumberConfig()) ?: NumberConfig720.empty()
                val now = ZonedDateTime.now(Round720.KST)
                noticeInterruptedSets(store, now, userId, ::notifySets)

                if (!autoEnabled || userId == null || password == null) return
                if (config.gameCount == 0) return

                step = "feature_gate"
                // ponytail: 구매 계약(AES, pension.js) 미확보 — 게이트 켜지기 전까지 조용히 무동작(재시도 없음).
                // Feature720.PURCHASE_ENABLED=true로 뒤집히면 아래 가드부터 정상 작동한다.
                if (!Feature720.PURCHASE_ENABLED) return

                step = "sales_close_guard"
                // round는 이후 모든 경로에 동일 회차로 주입(TOCTOU 제거)
                val (round, pending) = when (val decision = reEntry(
                    now,
                    scopedRound = {
                        step = "round_guard"
                        accountScopedRound(store.getLastPurchasedRound(), store.getLastPurchaseOwner(), userId)
                    },
                    pendingRaw = {
                        step = "pending_guard"
                        store.getPendingPurchase()
                    },
                )) {
                    AutoReEntry.SalesClosed -> {
                        // Doze 지연 등으로 목 17:00 이후 실행돼 스킵 — 침묵 종료 대신 통지한다(R2 N7). 다음 주 알람은 계속 재등록.
                        notifyAndRecord(
                            "⚠️ AutoLotto720 자동구매 건너뜀",
                            "판매 마감 시간(목 17:00) 이후 실행되어 이번 회차 자동구매를 건너뛰었습니다. 구매 시각 설정을 확인해주세요.",
                            3,
                            tab = Notifications.TAB_SETTINGS,
                        )
                        return
                    }
                    AutoReEntry.AlreadyPurchased -> return
                    AutoReEntry.PendingUnresolved -> {
                        notifyAndRecord(
                            texts().getString(R.string.notifyCheckNeededTitle),
                            "직전 자동구매 결과가 확인되지 않았습니다. 구매 내역을 확인해주세요.",
                            2,
                            tab = Notifications.TAB_HISTORY,
                        )
                        return
                    }
                    is AutoReEntry.Proceed -> decision
                }
                val today = LocalDate.now(Round720.KST).toEpochDay()

                step = "budget_guard"
                // 결제 진입 전, 미결 PENDING까지 더해 일/회차 한도 검사(초과 시 미결제·미기록·미커밋).
                val attempt = attemptAmount(config)
                val ledger = BudgetGuard.parseLedger(store.getSpendLedger())
                val overrun = BudgetGuard.overrun(ledger, today, round, attempt, store.getDailyBudget(), store.getWeeklyBudget(), pending)
                if (overrun != null) {
                    val c = texts()
                    notifyAndRecord(c.getString(R.string.notifyBudgetTitle), budgetBody(c, round, attempt, overrun), 2, tab = Notifications.TAB_BUDGET)
                    return
                }

                step = "login"
                auth.login(userId, password)

                // 예치금 자동 충전(실험): 충전이 필요하면 여기서 한 번만 시도한다. false = 이번 회차는 사지 않는다.
                step = "charge"
                if (!AutoChargeStep.chargeIfNeeded(ctx, store, session, auth, userId, round, attempt)) {
                    recordRun(
                        "ℹ️ AutoLotto720 이번 회차 미구매",
                        "예치금 자동 충전 단계에서 멈춰 이번 회차 자동구매를 건너뛰었습니다. 설정의 예치금 자동 충전 › 충전 기록을 확인해주세요.",
                    )
                    return
                }

                if (config.setMode) {
                    step = "purchase"
                    val service = PurchaseService720(auth, session)
                    val r = try {
                        buySets(
                            count = config.setCount,
                            round = round,
                            epochDay = today,
                            owner = userId,
                            store = store,
                            clock = Clock.system(Round720.KST),
                            purchase = { cfg, rd -> service.purchase(cfg, rd) },
                            balance = { auth.getBalance() },
                            writeProgress = true,
                        )
                    } catch (e: Exception) {
                        step = setFailureStep(e)
                        throw e
                    }
                    if (r.recordFailed) {
                        step = "commit"
                        store.setAutoEnabled(false)
                        throw Exception("회차 기록 저장에 실패했습니다.")
                    }
                    return@withLock r to config
                }

                step = "pending_write"
                // connPro 진입 전 선기록 — 결과 불명·프로세스 사망 시 이 회차 재결제 차단. login(무결제) 뒤·purchase(connPro) 앞이라
                // "connPro 진입 전 선기록" 불변식은 유지되고 즉시구매(login 뒤 선기록)와 대칭. login 일시 실패는 PENDING 없이 정상 재시도된다.
                // 쓰기 실패는 무결제라 재시도 가능해야 하므로 별도 step([purchase] 접두 아님 → 비-ambiguous, N12).
                // JSON은 즉시구매와 같은 헬퍼로 — 선기록 시점엔 원장 미반영이므로 ledgerOk=false(기본).
                if (!store.setPendingPurchase(pendingJson(round, today, attempt, owner = userId))) {
                    throw Exception("결제 준비에 실패했습니다.")   // 무결제 — 비-ambiguous라 재시도 가능
                }

                step = "purchase"
                val purchaseService = PurchaseService720(auth, session)
                val r = try {
                    purchaseService.purchase(config, round)   // round 주입(TOCTOU 제거)
                } catch (purchaseError: Exception) {
                    if (purchaseError is CancellationException) {
                        runCatching { store.clearPendingPurchase() }
                        throw purchaseError
                    }
                    when (classifyPurchaseFailure(purchaseError)) {
                        is PurchaseFailure.Rejected -> runCatching { store.clearPendingPurchase() }   // 무결제 확정 — PENDING 해제(clear 예외가 서버 거절 메시지를 prefs 예외로 덮지 않게 방호, 즉시구매와 대칭)
                        is PurchaseFailure.Unknown -> withContext(NonCancellable) {   // 결과 불명 — 가드 커밋 + 전액 원장 + PENDING 유지(즉시구매와 대칭, CE가 보상을 끊지 못하게)
                            // money-path 방호: 원장/가드 commit 예외가 아래 [purchase] 래핑을 이탈하지 않게 runCatching(즉시구매와 대칭).
                            runCatching { store.setLastPurchase(round, userId) }
                            val ledgerOk = runCatching { store.recordSpend(round, today, attempt) }.getOrDefault(false)
                            // 원장 반영 여부를 PENDING에 남긴다 — 이후 즉시구매·내역 탭의 해소가 기대 금액을 정확히
                            // 계산하려면 필요하다(마커가 없으면 미기록으로 보수 평가돼 워커 PENDING이 잘 안 풀린다).
                            if (ledgerOk) runCatching { store.setPendingPurchase(pendingJson(round, today, attempt, ledgerOk = true, owner = userId)) }
                        }
                    }
                    // cause 보존 — 알림 문구가 연결 실패와 서버 거절을 구분하는 근거다.
                    throw Exception(purchaseError.message ?: "$purchaseError", purchaseError)   // [purchase] 래핑 → 비재시도
                }

                // 성공 원장+commit 보상은 취소 불가 구간에서 — CE가 커밋을 끊지 못하게(즉시구매와 대칭, F3).
                withContext(NonCancellable) {
                    // 확정 성공/부분 — 원장에 지출 기록(부분은 시도 전액). PENDING 해제는 아래 commit 성공 후.
                    // money-path 방호: store.recordSpend(commit) 예외가 [commit] 커밋 경로를 이탈하지 않게 runCatching(즉시구매와 대칭).
                    val ledgerOk = runCatching { store.recordSpend(round, today, if (r.partialFailure != null) attempt else r.amount) }.getOrDefault(false)

                    // 성공 즉시 회차+계정 기록(commit) — 이후 재실행은 round_guard가 차단.
                    // ponytail: 서버 처리~기록 사이 찰나에 킬되는 창은 남는다(중복결제 double-charge ceiling,
                    // "autolotto 정책 그대로" 결정으로 수용) — unique work 직렬화 + [purchase] 비재시도 + PENDING 선기록이 방어.
                    // 결제는 성공했으므로 기록 저장 실패는 [purchase]가 아닌 [commit]으로 분류 → "구매 실패" 오보 방지(R2 N6, 비재시도).
                    step = "commit"
                    // 커밋 반환 확인(G2) — false면 디스크 가드 미기록 → 재실행 시 round_guard가 못 막아 중복결제.
                    // 즉시구매와 동일 정책: [commit]로 분류(비재시도·성공 오보 금지) + 예약 자동구매 중단(재구매 차단). PENDING은 백업으로 유지.
                    if (!store.setLastPurchase(round, userId)) {   // (회차, 계정) 원자 커밋 — 부분 기록 방지(F3).
                        store.setAutoEnabled(false)                  // doWork 알람 재등록 게이트도 내려 재실행 차단
                        throw Exception("회차 기록 저장에 실패했습니다.")   // step=commit → [commit] 래핑 → 비재시도
                    }
                    // 원장 저장 실패도 즉시구매(PurchaseRecordFailedException)와 대칭 — "자동 구매 완료"로 단정하지 않는다.
                    // 회차 가드는 이미 커밋돼 재구매는 막히니 결제 성공은 유지하되, [commit] 안내("구매됐으나 기록 저장
                    // 실패 — 내역 확인") + 예약 자동구매 중단(setAutoEnabled=false) + PENDING 유지(원장 미반영 백업).
                    if (!ledgerOk) {
                        store.setAutoEnabled(false)
                        throw Exception("예산 기록 저장에 실패했습니다.")   // step=commit → [commit] 래핑 → 비재시도, PENDING 유지
                    }
                    // 부분 성공이라도 미확정(Unknown) 게임이 있으면 PENDING 유지 — 재진입 이중결제 창을 막는다(즉시구매와 대칭).
                    // partialFailure가 없거나(완전 성공) cause가 Rejected(무결제)일 때만 PENDING 해제 안전.
                    val resolvable = r.partialFailure == null || classifyPurchaseFailure(r.partialFailure!!.cause) is PurchaseFailure.Rejected
                    if (resolvable) store.clearPendingPurchase()   // commit+원장 반영 완료 & 미확정 게임 없음 → PENDING 해제
                }
                r to config
            }

            step = "notify"
            if (config.setMode) {
                withContext(NonCancellable) {
                    notifySets(setResultView(result))
                    runCatching { store.clearSetProgress() }
                }
            } else if (result.tickets.isEmpty()) {
                // 지정번호 점유 + '구매 포기' 정책 → 산 게임 없음. 오류가 아니라 정책상 정상 결과이므로 안내만.
                notifyAndRecord(
                    "ℹ️ AutoLotto720 이번 회차 미구매",
                    "제 ${result.round}회 · 지정한 번호가 이미 판매되어 '구매 포기' 정책에 따라 구매하지 않았습니다.",
                    1,
                    tab = Notifications.TAB_HISTORY,
                )
            } else {
                val ticketLines = result.tickets.joinToString("\n") { "${it.jo}조 ${it.number}" }
                val partialLine = purchaseWarning(config.gameCount - result.tickets.size, result.partialFailure)
                notifyAndRecord(
                    texts().getString(R.string.notifyAutoPurchaseDoneTitle),
                    "제 ${result.round}회 · ${result.tickets.size}게임\n$ticketLines$partialLine",
                    1,
                    tab = Notifications.TAB_HISTORY,
                )
            }

            // 구매 후 잔액 체크 (락 밖, 실패 무시 — 원본 catch (_) {}). 취소는 삼키지 않는다(R3).
            // 조회 실패(null)면 알림 없음 — 0으로 위장하면 허위 "잔액 부족"이 나가고 그날 진짜 알림이 막힌다.
            runCatching {
                auth.getBalance()?.let { BalanceAlert.checkAndNotify(ctx, it) }
            }.onFailure { if (it is CancellationException) throw it }
        } catch (e: Exception) {
            if (e is CancellationException) throw e   // 취소는 [step] 래핑/오분류하지 않고 그대로 전파(R3).
            throw Exception("[$step] ${e.message ?: e}", e)  // cause 보존 — 알림 문구 판정에 쓴다
        }
    }

    companion object {
        internal fun purchaseWarning(unconfirmedGames: Int, failure: PartialFailure?): String {
            if (unconfirmedGames == 0) return ""
            val reason = (failure?.cause as? DhlotteryException)?.message?.let { "\n사유: $it" }.orEmpty()
            if (failure == null || classifyPurchaseFailure(failure.cause) is PurchaseFailure.Rejected) {
                return "\n⚠️ 나머지 ${unconfirmedGames}게임은 구매되지 않았습니다. 내역을 확인해주세요.$reason"
            }
            val skipped = unconfirmedGames - failure.failedGames
            return buildString {
                if (skipped > 0) append("\n⚠️ ${skipped}게임은 구매되지 않았습니다.")
                append("\n⚠️ 나머지 ${failure.failedGames}게임은 결과를 확인하지 못했습니다. 내역을 확인해주세요.")
                append(reason)
            }
        }

        /** 앞선 실행이 남긴 세트 진행 기록을 한 번 알리고 지운다. 다른 회차·계정·손상 기록은 알림 없이 지운다. */
        internal fun noticeInterruptedSets(store: SecureStore, now: ZonedDateTime, userId: String?, notify: (SetResultView) -> Unit) {
            runCatching {
                val raw = store.getSetProgress() ?: return
                interruptedSetResult(raw, store.getPendingPurchase(), Round720.getUpcomingDrawRound(now), userId, now.toLocalDateTime())
                    ?.let { notify(setResultView(it)) }
                store.clearSetProgress()
            }
        }

        /** 세트 결과 알림 ID. 기존 자동구매 성공(1)·결과 확인(2) ID를 그대로 쓴다. */
        internal fun setNotificationId(title: SetResultTitle): Int = if (title == SetResultTitle.CHECK_NEEDED) 2 else 1

        /** 세트 1 예외의 실패 단계 — PENDING 선기록 실패만 무결제라 재시도 단계다. */
        internal fun setFailureStep(e: Exception): String = if (e is PendingWriteFailedException) "pending_write" else "purchase"

        /** 결제 전 재진입 판단: 판매 마감 → 회차 가드(계정 스코프 회차 [scopedRound]) → PENDING 가드. */
        internal fun reEntry(now: ZonedDateTime, scopedRound: () -> Int, pendingRaw: () -> String?): AutoReEntry {
            // 판매마감 가드(R2 N2 — 좁은 창만): 다가오는 회차의 추첨일이 오늘이고 17:00 이후면 스킵.
            // 19:05 추첨 후엔 다가오는 회차가 다음 주로 롤오버되므로(추첨일≠오늘) 이 가드를 통과해 정상 구매된다.
            if (isSalesClosed(now)) return AutoReEntry.SalesClosed
            // 회차 멱등 가드: Worker 재실행(프로세스 킬 후 WorkManager 재스케줄)·중복 알람에도 같은 회차 재구매 방지.
            // 계정 스코프(F4) — 다른 계정 기록이면 이 계정 기준 미구매로 보고 통과(즉시 구매와 동일 판정).
            if (isRoundAlreadyPurchased(now, scopedRound())) return AutoReEntry.AlreadyPurchased
            val round = Round720.getUpcomingDrawRound(now)
            // 직전 자동구매 결과 불명(PENDING 잔존)이면 같은 회차 재구매 금지 — 내역 확인 유도.
            val pending = parsePending(pendingRaw())
            if (pending?.round == round) return AutoReEntry.PendingUnresolved
            return AutoReEntry.Proceed(round, pending)
        }

        /** 총 시도 횟수(최초 1 + 재시도 2). 간격은 SchedulerReceivers의 backoff(15분 선형). */
        private const val MAX_ATTEMPTS = 3

        /**
         * 판매마감 가드: [Round720.isSalesClosed] 단일 판정에 위임(입력 정규화 포함) — VM 입력검증과
         * 로직을 공유해 드리프트를 막는다. 테스트 전용 노출(internal) — Worker 본체는 Context/SecureStore
         * 의존이라 JVM 단위테스트로 직접 인스턴스화할 수 없어(645 레이어도 동일 제약) 위임 판정만 검증한다.
         */
        internal fun isSalesClosed(now: ZonedDateTime): Boolean = Round720.isSalesClosed(now)

        /** 회차 멱등 가드: 이미 다가오는 회차를 구매했으면 true(스킵). 입력을 KST로 정규화. 테스트 전용 노출. */
        internal fun isRoundAlreadyPurchased(now: ZonedDateTime, lastPurchasedRound: Int): Boolean {
            val kstNow = now.withZoneSameInstant(Round720.KST)
            return lastPurchasedRound >= Round720.getUpcomingDrawRound(kstNow)
        }

        /**
         * [purchase]/[commit]/[notify] 실패는 결제가 이미 처리된 뒤라 재시도 금지(중복 결제 방지). 테스트 전용 노출.
         * [commit]은 결제 성공 후 회차 기록 실패라 재시도하면 round_guard가 못 막아 재구매(double-charge) 위험 → 비재시도.
         */
        internal fun isAmbiguousFailure(message: String): Boolean =
            message.startsWith("[purchase]") || message.startsWith("[commit]") || message.startsWith("[notify]")

        /**
         * 실패 알림 본문. [connectivity] = 동행복권에 닿지 못한 실패([isConnectivityFailure]). 테스트 전용 노출.
         *
         * 연결 실패를 "아이디/비밀번호를 확인해주세요"로 통보하면 사용자는 멀쩡한 계정을 의심하며
         * 손을 놓는다(실제 리포트). 그렇다고 "동행복권 장애"라 단정하지도 않는다 — 같은 타임아웃이
         * 사용자 폰이 오프라인일 때도 나므로 확인 가능한 두 가지를 모두 제시한다.
         *
         * [connectivity]는 **`[login]` 단계에만** 적용한다. `[commit]`/`[notify]`는 결제가 이미 성공한
         * 뒤라 연결 실패로 뭉뚱그리면 구매된 사실을 숨기고, `[purchase]`는 접수 여부가 불명이다.
         */
        internal fun failureBody(msg: String, connectivity: Boolean): String = when {
            msg.contains("[login]") && connectivity ->
                "자동 구매 중 동행복권에 연결하지 못했습니다. 네트워크 상태와 동행복권 사이트의 점검 여부를 확인해주세요."
            msg.contains("[login]") -> "로그인에 실패했습니다. 아이디/비밀번호를 확인해주세요."
            // [commit] 실패는 결제 성공 후 회차 기록(setLastPurchasedRound)만 실패 → 구매 완료로 안내(비재시도).
            msg.contains("[commit]") -> "구매는 완료되었으나 기록 저장에 실패했습니다. 앱에서 구매 내역을 확인해주세요."
            // [notify] 실패는 구매가 이미 커밋(setLastPurchasedRound)된 뒤 알림 표시만 실패한 것 → 구매 완료로 안내.
            msg.contains("[notify]") -> "구매는 완료되었으나 알림 표시에 실패했습니다."
            // API 응답 메시지 그대로 전달 (주간구매금액 초과 등)
            msg.contains("구매 실패:") -> msg.replace("[purchase] ", "")
            else -> "자동 구매에 실패했습니다. 앱을 열어 상태를 확인해주세요."
        }
    }
}

sealed interface AutoReEntry {
    data object SalesClosed : AutoReEntry
    data object AlreadyPurchased : AutoReEntry
    data object PendingUnresolved : AutoReEntry
    data class Proceed(val round: Int, val pending: SpendEntry?) : AutoReEntry
}

/**
 * 원인 사슬에 [IOException]이 있으면 "동행복권에 닿지 못한 실패"(타임아웃·연결끊김·5xx·HTML).
 * step 라벨(`[login]` 등)만으로는 서버가 아픈 것과 자격증명이 틀린 것이 구분되지 않는다.
 * ponytail: cause 사이클 방어로 8단계에서 끊는다 — 워커가 무한루프에 빠지느니 오분류가 낫다.
 */
fun Throwable.isConnectivityFailure(): Boolean =
    generateSequence(this) { it.cause }.take(8).any { it is IOException }
