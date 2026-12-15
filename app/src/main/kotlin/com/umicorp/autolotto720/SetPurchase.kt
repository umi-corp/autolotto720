package com.umicorp.autolotto720

import com.umicorp.autolotto720.data.NumberConfig720
import org.json.JSONArray
import org.json.JSONObject

/** 모든조 세트 1개(5개 조 × 1,000원). */
const val SET_PRICE = 5000

/**
 * 예약 구매 진행 기록 — [sets]세트 중 [done]세트를 확정했고 그 번호가 [numbers]다.
 * 재실행 알림 전용이다. 구매 판단은 이 기록을 읽지 않는다.
 */
data class SetProgress(val round: Int, val owner: String, val sets: Int, val done: Int, val numbers: List<String>) {
    init {
        require(round > 0 && owner.isNotBlank() && sets in 2..NumberConfig720.MAX_SET_COUNT && done in 1..sets)
        require(numbers.size == done && numbers.all { it.matches(SIX_DIGITS) })
    }

    fun toJson(): String = JSONObject().put("round", round).put("owner", owner).put("sets", sets)
        .put("done", done).put("numbers", JSONArray(numbers)).toString()
}

/** 필드 하나라도 없거나 타입·범위가 틀리면 null — 호출부는 기록을 통째로 버린다. */
fun parseSetProgress(json: String?): SetProgress? = runCatching {
    val o = JSONObject(json!!)
    val numbers = o.get("numbers") as JSONArray
    SetProgress(
        round = o.get("round") as Int,
        owner = o.get("owner") as String,
        sets = o.get("sets") as Int,
        done = o.get("done") as Int,
        numbers = List(numbers.length()) { numbers.get(it) as String },
    )
}.getOrNull()

private val SIX_DIGITS = Regex("\\d{6}")
