package com.umicorp.autolotto720

import com.umicorp.autolotto720.data.FallbackPolicy
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.Slot720
import org.junit.Assert.assertEquals
import org.junit.Test

/** 번호 탭 저장 경로(저장 버튼·자동 저장·되돌리기)는 세트 수를 넘기지 않아도 저장된 세트 수를 유지한다. */
class SaveNumberConfigTest {

    private val saved = NumberConfig720.empty().copy(setMode = true, setCount = 4, revision = 9)
    private val slots = listOf(Slot720.FullAuto) + List(4) { Slot720.Unset }

    @Test fun `auto save without a set count keeps the saved set count`() {
        val next = nextSavedConfig(saved, slots, FallbackPolicy.GIVE_UP, setMode = true, setCount = null)
        assertEquals(4, next.setCount)
        assertEquals(10L, next.revision)
        assertEquals(slots, next.slots)
    }

    @Test fun `undo restoring earlier slots keeps the saved set count across a reload`() {
        val undone = nextSavedConfig(saved, List(5) { Slot720.Unset }, FallbackPolicy.REASSIGN_ALL, setMode = true, setCount = null)
        assertEquals(4, NumberConfig720.fromJson(undone.toJson())!!.setCount)
    }

    @Test fun `a save without a mode keeps the saved mode`() {
        assertEquals(true, nextSavedConfig(saved, slots, FallbackPolicy.GIVE_UP, setMode = null, setCount = null).setMode)
    }

    @Test fun `an explicit set count replaces the saved one`() {
        assertEquals(2, nextSavedConfig(saved, slots, FallbackPolicy.GIVE_UP, setMode = true, setCount = 2).setCount)
    }
}
