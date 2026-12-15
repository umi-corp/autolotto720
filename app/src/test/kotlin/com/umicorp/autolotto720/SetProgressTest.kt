package com.umicorp.autolotto720

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SetProgressTest {

    private val valid = SetProgress(round = 325, owner = "umi", sets = 3, done = 2, numbers = listOf("574067", "012345"))

    @Test fun `progress round-trips`() {
        assertEquals(valid, parseSetProgress(valid.toJson()))
    }

    @Test fun `blank or garbage progress is discarded`() {
        assertNull(parseSetProgress(null))
        assertNull(parseSetProgress(""))
        assertNull(parseSetProgress("{not json"))
        assertNull(parseSetProgress("[]"))
    }

    @Test fun `breaking any single field discards the whole record`() {
        val broken: Map<String, (JSONObject) -> Unit> = mapOf(
            "round missing" to { it.remove("round") },
            "round zero" to { it.put("round", 0) },
            "round as text" to { it.put("round", "325") },
            "owner missing" to { it.remove("owner") },
            "owner blank" to { it.put("owner", " ") },
            "owner not text" to { it.put("owner", 7) },
            "sets one" to { it.put("sets", 1) },
            "sets six" to { it.put("sets", 6) },
            "sets fractional" to { it.put("sets", 2.5) },
            "done zero" to { it.put("done", 0) },
            "done above sets" to { it.put("done", 4) },
            "done as text" to { it.put("done", "2") },
            "numbers missing" to { it.remove("numbers") },
            "numbers not a list" to { it.put("numbers", "574067") },
            "numbers shorter than done" to { it.put("numbers", JSONArray(listOf("574067"))) },
            "numbers longer than done" to { it.put("numbers", JSONArray(listOf("574067", "012345", "999999"))) },
            "number with five digits" to { it.put("numbers", JSONArray(listOf("574067", "01234"))) },
            "number not digits" to { it.put("numbers", JSONArray(listOf("574067", "01234a"))) },
            "number as int" to { it.put("numbers", JSONArray(listOf("574067", 123456))) },
        )
        for ((name, breakIt) in broken) {
            val json = JSONObject(valid.toJson()).also(breakIt).toString()
            assertNull(name, parseSetProgress(json))
        }
    }
}
