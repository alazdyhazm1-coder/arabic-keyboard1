package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.keyboard.SpaceDrag
import org.junit.Assert.assertEquals
import org.junit.Test

class SpaceDragTest {

    @Test
    fun belowOneStepGivesNoMovement() {
        assertEquals(0, SpaceDrag.steps(11f, 12f))
        assertEquals(0, SpaceDrag.steps(-11f, 12f))
        assertEquals(0, SpaceDrag.steps(0f, 12f))
    }

    @Test
    fun directionAndTruncationTowardZero() {
        assertEquals(1, SpaceDrag.steps(13f, 12f))
        assertEquals(-1, SpaceDrag.steps(-23f, 12f))
        assertEquals(2, SpaceDrag.steps(24f, 12f))
    }

    @Test
    fun fastDragIsCappedPerEvent() {
        assertEquals(SpaceDrag.MAX_STEPS, SpaceDrag.steps(10_000f, 12f))
        assertEquals(-SpaceDrag.MAX_STEPS, SpaceDrag.steps(-10_000f, 12f))
    }

    @Test
    fun invalidStepSizeGivesNoMovement() {
        assertEquals(0, SpaceDrag.steps(100f, 0f))
    }
}
