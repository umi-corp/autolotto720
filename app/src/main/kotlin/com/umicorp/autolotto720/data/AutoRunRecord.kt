package com.umicorp.autolotto720.data

import org.json.JSONObject

/** 마지막 예약 자동 구매 실행 결과 — 그 실행이 띄운 알림의 제목·본문과 시각([at], epoch ms). */
data class AutoRunRecord(val at: Long, val title: String, val body: String) {
    fun toJson(): String = JSONObject().put("at", at).put("title", title).put("body", body).toString()

    companion object {
        fun fromJson(json: String?): AutoRunRecord? = runCatching {
            val o = JSONObject(json.orEmpty())
            AutoRunRecord(o.getLong("at"), o.getString("title"), o.getString("body"))
        }.getOrNull()
    }
}
