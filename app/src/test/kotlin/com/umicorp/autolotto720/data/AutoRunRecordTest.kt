package com.umicorp.autolotto720.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoRunRecordTest {
    @Test fun `record round-trips through json`() {
        val record = AutoRunRecord(
            at = 1_765_411_200_000L,
            title = "🎰 AutoLotto720 자동 구매 완료!",
            body = "제 325회 · 1게임\n1조 483010\n⚠️ 나머지 4게임은 구매되지 않았습니다. 내역을 확인해주세요.",
        )
        assertEquals(record, AutoRunRecord.fromJson(record.toJson()))
    }

    @Test fun `missing or corrupt json reads as no record`() {
        assertNull(AutoRunRecord.fromJson(null))
        assertNull(AutoRunRecord.fromJson(""))
        assertNull(AutoRunRecord.fromJson("{"))
        assertNull(AutoRunRecord.fromJson("""{"title":"t","body":"b"}"""))
    }
}
