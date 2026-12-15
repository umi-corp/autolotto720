package com.umicorp.autolotto720

import com.umicorp.autolotto720.data.FallbackPolicy
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.Slot720
import org.junit.Assert.assertEquals
import org.junit.Test

/** 번호 탭 저장은 넘긴 슬롯·모드·세트 수를 그대로 쓰고 revision만 올린다. */
class SaveNumberConfigTest {

    private val saved = NumberConfig720.empty().copy(setMode = true, setCount = 4, revision = 9)
    private val slots = listOf(Slot720.FullAuto) + List(4) { Slot720.Unset }

    @Test fun `a save writes the given slots and bumps the revision`() {
        val next = nextSavedConfig(saved, slots, FallbackPolicy.GIVE_UP, setMode = true, setCount = 4)
        assertEquals(4, next.setCount)
        assertEquals(10L, next.revision)
        assertEquals(slots, next.slots)
    }

    @Test fun `undo restoring earlier slots keeps the set count across a reload`() {
        val undone = nextSavedConfig(saved, List(5) { Slot720.Unset }, FallbackPolicy.REASSIGN_ALL, setMode = true, setCount = 4)
        assertEquals(4, NumberConfig720.fromJson(undone.toJson())!!.setCount)
    }

    @Test fun `an explicit set count replaces the saved one`() {
        assertEquals(2, nextSavedConfig(saved, slots, FallbackPolicy.GIVE_UP, setMode = true, setCount = 2).setCount)
    }
}
