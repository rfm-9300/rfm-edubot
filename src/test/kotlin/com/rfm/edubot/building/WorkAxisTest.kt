package com.rfm.edubot.building

import com.rfm.edubot.building.model.WorkCalendar
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 2026-10-05 is a Monday. */
class WorkAxisTest {
    private fun day(value: String) = LocalDate.parse(value)

    private val monday = day("2026-10-05")

    @Test
    fun `working days are numbered from the anchor and skip the weekend`() {
        val axis = WorkAxis(WorkCalendar(), monday)
        assertEquals(day("2026-10-05"), axis.date(0))
        assertEquals(day("2026-10-09"), axis.date(4))
        assertEquals(day("2026-10-12"), axis.date(5))
        assertEquals(day("2026-10-02"), axis.date(-1), "the Friday before the anchor")
        assertEquals(day("2026-10-01"), axis.date(-2))
        assertEquals(day("2026-09-28"), axis.date(-5))
    }

    @Test
    fun `an anchor on a weekend starts on the next working day`() {
        val axis = WorkAxis(WorkCalendar(), day("2026-10-10"))
        assertEquals(day("2026-10-12"), axis.date(0))
        assertEquals(day("2026-10-09"), axis.date(-1))
    }

    @Test
    fun `a date that is not a working day reads as the next or the previous one`() {
        val axis = WorkAxis(WorkCalendar(), monday)
        assertEquals(5, axis.onOrAfter(day("2026-10-10")))
        assertEquals(5, axis.onOrAfter(day("2026-10-11")))
        assertEquals(4, axis.onOrBefore(day("2026-10-10")))
        assertEquals(4, axis.onOrBefore(day("2026-10-11")))
        assertEquals(5, axis.onOrBefore(day("2026-10-12")))
        assertEquals(0, axis.onOrAfter(monday))
    }

    @Test
    fun `dates before the anchor are counted backwards`() {
        val axis = WorkAxis(WorkCalendar(), monday)
        assertEquals(-1, axis.onOrAfter(day("2026-10-02")))
        assertEquals(-2, axis.onOrAfter(day("2026-10-01")))
        assertEquals(0, axis.onOrAfter(day("2026-10-03")), "a Saturday before the anchor reads as the Monday after it, the anchor itself")
        assertEquals(-1, axis.onOrBefore(day("2026-10-03")), "and as the Friday before it")
    }

    @Test
    fun `holidays have no number`() {
        val axis = WorkAxis(WorkCalendar(holidays = setOf(day("2026-10-07"), day("2026-10-08"))), monday)
        assertEquals(day("2026-10-09"), axis.date(2))
        assertEquals(2, axis.onOrAfter(day("2026-10-07")))
        assertEquals(1, axis.onOrBefore(day("2026-10-08")))
        assertFalse(axis.isWorkingDay(day("2026-10-07")))
        assertTrue(axis.isWorkingDay(day("2026-10-09")))
    }

    @Test
    fun `a working saturday counts`() {
        val axis = WorkAxis(WorkCalendar(workDays = WorkCalendar.DEFAULT_WORK_DAYS + DayOfWeek.SATURDAY), monday)
        assertEquals(day("2026-10-10"), axis.date(5))
        assertEquals(6, axis.onOrAfter(day("2026-10-11")))
    }

    @Test
    fun `a calendar with no working day is refused`() {
        assertFailsWith<IllegalArgumentException> { WorkAxis(WorkCalendar(workDays = emptySet()), monday) }
    }

    @Test
    fun `it reaches far dates`() {
        val axis = WorkAxis(WorkCalendar(), monday)
        assertEquals(day("2028-02-18"), axis.date(axis.onOrBefore(day("2028-02-18"))))
        assertEquals(day("2024-01-02"), axis.date(axis.onOrAfter(day("2024-01-02"))))
    }
}
