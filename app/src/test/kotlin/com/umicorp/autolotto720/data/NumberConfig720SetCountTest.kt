package com.umicorp.autolotto720.data

import org.junit.Assert.assertEquals
import org.junit.Test

class NumberConfig720SetCountTest {

    private fun setJson(setCount: String?) =
        """{"schemaVersion":2,"revision":4,"fallback":"REASSIGN_ALL","setMode":true,""" +
            (if (setCount == null) "" else """"setCount":$setCount,""") +
            """"slots":[{"type":"unset"},{"type":"unset"},{"type":"unset"},{"type":"unset"},{"type":"unset"}]}"""

    @Test fun `set count round-trips in set mode`() {
        val c = NumberConfig720.empty().copy(setMode = true, setCount = 3)
        assertEquals(3, NumberConfig720.fromJson(c.toJson())!!.setCount)
    }

    @Test fun `missing set count reads as one`() {
        assertEquals(1, NumberConfig720.fromJson(setJson(null))!!.setCount)
    }

    @Test fun `corrupt set count reads as one, never clamped to five`() {
        for (bad in listOf("7", "0", "\"abc\"", "-2", "2.5", "\"3\"", "null", "true")) {
            assertEquals("setCount=$bad", 1, NumberConfig720.fromJson(setJson(bad))!!.setCount)
        }
    }

    @Test fun `every valid set count is kept`() {
        for (n in 1..5) assertEquals(n, NumberConfig720.fromJson(setJson("$n"))!!.setCount)
    }

    @Test fun `schema 1 ignores a stray set count`() {
        val v1 = """{"schemaVersion":1,"revision":1,"fallback":"REASSIGN_ALL","setCount":4,"slots":[]}"""
        assertEquals(1, NumberConfig720.fromJson(v1)!!.setCount)
    }

    @Test fun `slot mode keeps the last set count`() {
        val slotMode = NumberConfig720.empty().copy(setMode = false, setCount = 3)
        val back = NumberConfig720.fromJson(slotMode.toJson())!!
        assertEquals(false, back.setMode)
        assertEquals(3, back.setCount)
    }

    @Test fun `slot mode that never left one set stays schema 1 for older app versions`() {
        val json = NumberConfig720.empty().copy(setMode = false, setCount = 1).toJson()
        assertEquals(1, org.json.JSONObject(json).getInt("schemaVersion"))
    }

    @Test(expected = IllegalArgumentException::class) fun `set count outside 1 to 5 cannot be constructed`() {
        NumberConfig720.empty().copy(setMode = true, setCount = 6)
    }
}
