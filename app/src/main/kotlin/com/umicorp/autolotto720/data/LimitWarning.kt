package com.umicorp.autolotto720.data

/** 회차당 합계가 넘는 예산 한도 — 1일만, 회차만, 둘 다. */
enum class LimitWarning(val daily: Boolean, val round: Boolean) {
    Daily(daily = true, round = false),
    Round(daily = false, round = true),
    Both(daily = true, round = true),
}

/**
 * 회차당 합계를 저장된 예산 한도와 비교한다(남은 한도가 아니라 설정값). 넘는 한도가 없으면 null.
 * [roundLimit]은 회차 예산 한도(저장 키는 weekly).
 */
fun limitWarning(total: Int, dailyLimit: Int, roundLimit: Int): LimitWarning? {
    val daily = total > dailyLimit
    val round = total > roundLimit
    return when {
        daily && round -> LimitWarning.Both
        daily -> LimitWarning.Daily
        round -> LimitWarning.Round
        else -> null
    }
}
