package com.umicorp.autolotto720.charge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import java.io.IOException

class ChargeSiteParseTest {

    // 2026-11-30 받은 selectSmrtChrgInfo.do 응답(개인정보 자리는 가린 값).
    private val linked = """
        {"resultCode":null,"resultMessage":null,"data":{
          "vBankInfo":{"virtualAccountUse":"Y","maintenaceUseYn":"N","configKey":"VC"},
          "easyChargeUser":{"userNm":"x","kbankAccount":"1001234567890","drwAccountUseYn":"Y","easyChargeUse":"Y",
            "easyChargeMsg":"현재 간편충전 처리가 일시적으로 지연되고 있습니다.","accountAuthCnt":5,"eventUse":"N",
            "maintenaceUseYn":"N","maintenaceMsg":"매일 23:55분 부터","configKey":"EC"},
          "dlyMndpChrgNmtm":4}}
    """.trimIndent()

    @Test
    fun `a linked usable account reads as linked with today's count`() {
        assertEquals(EasyChargeInfo(linked = true, usable = true, maintenance = false, todayCount = 4), parseEasyChargeInfo(linked))
    }

    @Test
    fun `no k bank account reads as not linked`() {
        assertFalse(parseEasyChargeInfo(linked.replace("\"1001234567890\"", "\"\"")).linked)
        assertFalse(parseEasyChargeInfo("""{"data":{"easyChargeUser":null,"dlyMndpChrgNmtm":0}}""").linked)
    }

    @Test
    fun `maintenance and a stopped easy charge are reported`() {
        val info = parseEasyChargeInfo(linked.replace("\"easyChargeUse\":\"Y\"", "\"easyChargeUse\":\"N\"").replace("\"maintenaceUseYn\":\"N\",\"maintenaceMsg\"", "\"maintenaceUseYn\":\"Y\",\"maintenaceMsg\""))

        assertFalse(info.usable)
        assertTrue(info.maintenance)
    }

    @Test(expected = IOException::class)
    fun `an html page instead of json is a connection failure`() {
        parseEasyChargeInfo("<!DOCTYPE html><html>login</html>")
    }

    private fun row(json: String) = JSONObject(json)
    private val pension = row("""{"ltGdsCd":"LP72","ltGdsNm":"연금복권720+","prchsQty":1,"gmInfo":"1:123456, 3:654321"}""")
    private val lotto = row("""{"ltGdsCd":"LO40","ltGdsNm":"로또6/45","prchsQty":5}""")

    @Test
    fun `today's purchases add pension tickets and lotto games at 1,000 won each`() {
        assertEquals(0, purchasedAmount(emptyList()))
        assertEquals(2_000, purchasedAmount(listOf(pension)))
        assertEquals(7_000, purchasedAmount(listOf(pension, lotto)))
    }

    @Test
    fun `a product the app cannot price makes the total unknown`() {
        assertNull(purchasedAmount(listOf(pension, row("""{"ltGdsCd":"SP10","ltGdsNm":"스피또1000","prchsQty":3}"""))))
        assertNull(purchasedAmount(listOf(row("""{"ltGdsCd":"LO40","ltGdsNm":"로또6/45"}"""))))
        assertNull(purchasedAmount(listOf(row("""{"ltGdsCd":"LP72","gmInfo":""}"""))))
    }

    @Test
    fun `today's remaining charge amount is read from the rendered text`() {
        assertEquals(130_000, parseAvailableAmount("※ 오늘 충전 가능 금액 : 130,000"))
        assertEquals(150_000, parseAvailableAmount("※ 오늘 충전 가능 금액 : 150,000원"))
        assertEquals(0, parseAvailableAmount("※ 오늘 충전 가능 금액 : 0"))
        assertNull(parseAvailableAmount("※ 오늘 충전 가능 금액 : "))
        assertNull(parseAvailableAmount(""))
    }
}
