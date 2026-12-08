package top.supergeoff.dictee

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Le travail périodique de récupération n'existe que pendant une attente ouverte, et au plus 2 h après la dernière. */
class FetchScheduleTest {
    private val hour = 3_600_000L
    private fun wait(name: String, at: Long) = AssistantRequest(name, Assistant.CLAUDE, at)

    @Test fun noWaitMeansNoWork() = assertFalse(FetchSchedule.active(emptyList(), 10 * hour))

    @Test fun aRecentWaitKeepsTheWorkAlive() = assertTrue(FetchSchedule.active(listOf(wait("a", 9 * hour)), 10 * hour))

    @Test fun theWorkStopsTwoHoursAfterTheLastWait() {
        val waits = listOf(wait("a", 1 * hour), wait("b", 5 * hour))
        assertTrue(FetchSchedule.active(waits, 5 * hour + 2 * hour - 1))
        assertFalse(FetchSchedule.active(waits, 5 * hour + 2 * hour))
    }

    @Test fun theLastWaitCountsNotTheFirst() {
        assertTrue(FetchSchedule.active(listOf(wait("a", 0), wait("b", 4 * hour)), 5 * hour))
    }

    @Test fun theIntervalIsTheWorkManagerMinimum() = assertEquals(15L, FetchSchedule.INTERVAL_MINUTES)
}
