package com.polya.app

import com.polya.app.data.*
import org.junit.Assert.*
import org.junit.Test

class ReadingGoalTest {
    @Test
    fun minutes() {
        val goal = ReadingGoal(GoalMode.MINUTES, 10)
        assertFalse(goal.achieved(599, 10000))
        assertTrue(goal.achieved(600, 0))
    }

    @Test
    fun pages() {
        val goal = ReadingGoal(GoalMode.PAGES, 3)
        assertFalse(goal.achieved(9999, 749))
        assertTrue(goal.achieved(0, 750))
        assertEquals(3, readingUnits("Три   простых слова."))
    }
}
