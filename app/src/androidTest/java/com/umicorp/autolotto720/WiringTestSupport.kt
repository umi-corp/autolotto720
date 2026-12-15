package com.umicorp.autolotto720

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.service.notification.StatusBarNotification
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.umicorp.autolotto720.data.BudgetGuard
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.scheduler.AutoPurchaseWorker
import kotlinx.coroutines.runBlocking

/** 기기 실제 앱 저장소와 따로 쓰는 시험용 저장소. 매번 비운 채로 연다. [failCommit]이 true를 돌려주는 commit은 아무것도 쓰지 않는다. */
fun testStore(context: Context, name: String, failCommit: () -> Boolean = { false }): SecureStore {
    val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE).apply { edit().clear().commit() }
    return SecureStore(context, failingCommits(prefs, failCommit))
}

private fun failingCommits(prefs: SharedPreferences, failCommit: () -> Boolean): SharedPreferences = object : SharedPreferences by prefs {
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val real = prefs.edit()
        override fun putString(key: String?, value: String?) = apply { real.putString(key, value) }
        override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { real.putStringSet(key, values) }
        override fun putInt(key: String?, value: Int) = apply { real.putInt(key, value) }
        override fun putLong(key: String?, value: Long) = apply { real.putLong(key, value) }
        override fun putFloat(key: String?, value: Float) = apply { real.putFloat(key, value) }
        override fun putBoolean(key: String?, value: Boolean) = apply { real.putBoolean(key, value) }
        override fun remove(key: String?) = apply { real.remove(key) }
        override fun clear() = apply { real.clear() }
        override fun commit(): Boolean = !failCommit() && real.commit()
        override fun apply() = real.apply()
    }
}

/** 가짜 계정으로 로그인 정보·예약 구매 켬·모든조 세트 [sets]세트·두 예산 한도를 넣은 [testStore]. */
fun armedStore(
    context: Context,
    name: String,
    sets: Int = 2,
    daily: Int = 10_000,
    perRound: Int = 10_000,
    failCommit: () -> Boolean = { false },
): SecureStore = testStore(context, name, failCommit).apply {
    saveCredentials("fakeuser", "fakepass")
    setAutoEnabled(true)
    setNumberConfig(NumberConfig720.empty().copy(setMode = true, setCount = sets).toJson())
    setDailyBudget(daily)
    setWeeklyBudget(perRound)
}

fun SecureStore.spentInRound(round: Int) = BudgetGuard.spentInRound(BudgetGuard.parseLedger(getSpendLedger()), round)

/** 예약 구매 워커 한 번을 [fake] 서버와 [store]로 돌린다. */
fun runAutoPurchase(context: Context, fake: FakeDhlottery, store: SecureStore): ListenableWorker.Result = runBlocking {
    TestListenableWorkerBuilder<AutoPurchaseWorker>(context)
        .setWorkerFactory(object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                AutoPurchaseWorker(appContext, workerParameters, fake::session) { store }
        })
        .build()
        .doWork()
}

/** [read]가 null이 아닌 값을 돌려줄 때까지 10초 기다린다. */
fun <T> waitFor(what: String, read: () -> T?): T {
    val deadline = System.currentTimeMillis() + 10_000
    while (System.currentTimeMillis() < deadline) {
        read()?.let { return it }
        Thread.sleep(20)
    }
    throw AssertionError("timed out waiting for $what")
}

/** 이 앱이 올린 알림이 나타날 때까지 기다려, 정확히 하나인지 확인하고 돌려준다. */
fun NotificationManager.awaitSingle(): StatusBarNotification =
    waitFor("a posted notification") { activeNotifications.takeIf { it.isNotEmpty() } }.single()

val StatusBarNotification.title get() = notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
val StatusBarNotification.text get() = notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
