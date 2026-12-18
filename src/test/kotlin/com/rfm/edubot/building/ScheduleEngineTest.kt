package com.rfm.edubot.building

import com.rfm.edubot.building.model.Activity
import com.rfm.edubot.building.model.ActivityBaseline
import com.rfm.edubot.building.model.ActivityLink
import com.rfm.edubot.building.model.DependencyType
import com.rfm.edubot.building.model.ProjectSchedule
import com.rfm.edubot.building.model.WorkCalendar
import com.rfm.edubot.building.model.ZoneProgress
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import org.bson.types.ObjectId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 2026-10-05 is a Monday: a five-day week from it runs Mon 5, Tue 6, Wed 7, Thu 8, Fri 9, then Mon 12.
 */
class ScheduleEngineTest {
    private val epoch = Instant.fromEpochMilliseconds(0)
    private val monday = LocalDate.parse("2026-10-05")
    private val longBefore = LocalDate.parse("2026-09-01")

    private fun day(value: String) = LocalDate.parse(value)

    private fun activity(
        code: String,
        days: Int = 1,
        vararg links: ActivityLink,
        snet: String? = null,
        progress: Int = 0,
        actualStart: String? = null,
        actualFinish: String? = null,
        baseline: Pair<String, String>? = null,
        lead: Int? = null,
        zones: List<ZoneProgress> = emptyList(),
    ) = Activity(
        id = "id-$code", code = code, name = "Atividade $code", durationDays = days, links = links.toList(),
        startNoEarlierThan = snet?.let(::day), progressPct = progress, zones = zones,
        actualStart = actualStart?.let(::day), actualFinish = actualFinish?.let(::day),
        leadDays = lead, baseline = baseline?.let { ActivityBaseline(day(it.first), day(it.second)) },
    )

    private fun after(code: String, type: DependencyType = DependencyType.FS, lag: Int = 0) = ActivityLink("id-$code", type, lag)

    private fun schedule(vararg activities: Activity, calendar: WorkCalendar = WorkCalendar(), start: LocalDate = monday) = ProjectSchedule(
        tenantId = ObjectId(), projectId = ObjectId(), start = start, calendar = calendar, activities = activities.toList(), createdAt = epoch, updatedAt = epoch,
    )

    private fun plan(schedule: ProjectSchedule, today: LocalDate = longBefore, forecast: Boolean = false): ComputedSchedule {
        val result = ScheduleEngine.compute(schedule, today, forecast)
        assertIs<ScheduleResult.Ok>(result)
        return result.schedule
    }

    private fun ComputedSchedule.of(code: String) = activities.first { it.activity.code == code }

    private fun ScheduledActivity.span() = "${start}..${finish}"

    @Test
    fun `a chain follows each activity and skips the weekend`() {
        val p = plan(schedule(activity("A", 3), activity("B", 2, after("A")), activity("C", 1, after("B"))))
        assertEquals("2026-10-05..2026-10-07", p.of("A").span())
        assertEquals("2026-10-08..2026-10-09", p.of("B").span())
        assertEquals("2026-10-12..2026-10-12", p.of("C").span())
        assertEquals(day("2026-10-12"), p.finish)
        assertEquals(day("2026-10-05"), p.start)
        assertEquals(listOf("id-A", "id-B", "id-C"), p.criticalPath, "a single chain is all critical")
    }

    @Test
    fun `an activity longer than the week runs over the weekend`() {
        val p = plan(schedule(activity("A", 6)))
        assertEquals("2026-10-05..2026-10-12", p.of("A").span())
    }

    @Test
    fun `a holiday is not a working day`() {
        val calendar = WorkCalendar(holidays = setOf(day("2026-10-07")))
        val p = plan(schedule(activity("A", 3), calendar = calendar))
        assertEquals("2026-10-05..2026-10-08", p.of("A").span())
    }

    @Test
    fun `a six day week and a company that works on saturdays`() {
        val calendar = WorkCalendar(workDays = WorkCalendar.DEFAULT_WORK_DAYS + DayOfWeek.SATURDAY)
        val p = plan(schedule(activity("A", 6), calendar = calendar))
        assertEquals("2026-10-05..2026-10-10", p.of("A").span())
    }

    @Test
    fun `the shorter of two paths has float and the longer one is critical`() {
        val p = plan(schedule(activity("A", 2), activity("B", 4), activity("C", 1, after("A"), after("B"))))
        assertEquals("2026-10-09..2026-10-09", p.of("C").span(), "C waits for the longer of its two predecessors")
        assertEquals(2, p.of("A").floatDays)
        assertEquals(0, p.of("B").floatDays)
        assertEquals(0, p.of("C").floatDays)
        assertFalse(p.of("A").critical)
        assertEquals(listOf("id-B", "id-C"), p.criticalPath)
        assertEquals(day("2026-10-08"), p.of("A").lateFinish, "A can end as late as the Thursday and C still starts on Friday")
    }

    @Test
    fun `a lag delays the start by working days`() {
        val p = plan(schedule(activity("A", 1), activity("B", 1, after("A", lag = 2))))
        assertEquals("2026-10-08..2026-10-08", p.of("B").span())
    }

    @Test
    fun `a negative lag lets a successor overlap`() {
        val p = plan(schedule(activity("A", 4), activity("B", 2, after("A", lag = -2))))
        assertEquals("2026-10-07..2026-10-08", p.of("B").span())
    }

    @Test
    fun `start to start with a lag`() {
        val p = plan(schedule(activity("A", 5), activity("B", 3, after("A", DependencyType.SS, 2))))
        assertEquals("2026-10-07..2026-10-09", p.of("B").span())
    }

    @Test
    fun `finish to finish makes the successor end with its predecessor`() {
        val p = plan(schedule(activity("A", 5), activity("B", 2, after("A", DependencyType.FF))))
        assertEquals("2026-10-08..2026-10-09", p.of("B").span())
    }

    @Test
    fun `start to finish`() {
        val p = plan(schedule(activity("A", 3), activity("B", 2, after("A", DependencyType.SF, 2))))
        assertEquals("2026-10-06..2026-10-07", p.of("B").span())
    }

    @Test
    fun `a milestone falls on the day the work before it ends and the next work starts the day after`() {
        val p = plan(schedule(activity("A", 2), activity("M", 0, after("A")), activity("B", 1, after("M"))))
        assertEquals("2026-10-06..2026-10-06", p.of("M").span())
        assertEquals("2026-10-07..2026-10-07", p.of("B").span())
        assertEquals(0, p.of("M").activity.durationDays)
    }

    @Test
    fun `an activity does not start before its no earlier than day`() {
        val p = plan(schedule(activity("A", 1, snet = "2026-10-12")))
        assertEquals("2026-10-12..2026-10-12", p.of("A").span())
        assertEquals(day("2026-10-12"), p.start)
    }

    @Test
    fun `a no earlier than day on a weekend moves to the next working day`() {
        val p = plan(schedule(activity("A", 1, snet = "2026-10-10")))
        assertEquals("2026-10-12..2026-10-12", p.of("A").span())
    }

    @Test
    fun `links that loop are refused with the activities of the loop`() {
        val a = activity("A", 1, after("C"))
        val b = activity("B", 1, after("A"))
        val c = activity("C", 1, after("B"))
        val result = ScheduleEngine.compute(schedule(a, b, c, activity("D")), longBefore, false)
        assertIs<ScheduleResult.Cycle>(result)
        assertEquals(setOf("A", "B", "C"), result.codes.toSet())
    }

    @Test
    fun `an activity that follows itself is a loop`() {
        val result = ScheduleEngine.compute(schedule(activity("A", 1, after("A"))), longBefore, false)
        assertIs<ScheduleResult.Cycle>(result)
        assertEquals(listOf("A"), result.codes)
    }

    @Test
    fun `an empty plan has no dates`() {
        val p = plan(schedule())
        assertNull(p.start)
        assertNull(p.finish)
        assertTrue(p.criticalPath.isEmpty())
    }

    @Test
    fun `an activity in progress finishes after the days it has left counted from today`() {
        // A takes 4 days, started on Monday and is half done on Wednesday: two days are left, Wednesday and Thursday.
        val p = plan(
            schedule(activity("A", 4, progress = 50, actualStart = "2026-10-05"), activity("B", 2, after("A")), activity("C", 1)),
            today = day("2026-10-07"), forecast = true,
        )
        assertEquals("2026-10-05..2026-10-08", p.of("A").span())
        assertEquals(ActivityState.IN_PROGRESS, p.of("A").state)
        assertEquals(2, p.of("A").remainingDays)
        assertEquals("2026-10-09..2026-10-12", p.of("B").span())
        assertEquals("2026-10-07..2026-10-07", p.of("C").span(), "work that hasn't started can't start in the past")
        assertEquals(day("2026-10-12"), p.finish)
    }

    @Test
    fun `work reported ahead of what it follows still waits for it`() {
        // B is half done on its first day, but A, which it follows, hasn't started: A runs Monday to Wednesday, so what
        // is left of B (two of its four days) is Thursday and Friday, and neither of them has float to lose.
        val p = plan(
            schedule(activity("A", 3), activity("B", 4, after("A"), progress = 50, actualStart = "2026-10-05")),
            today = monday, forecast = true,
        )
        assertEquals("2026-10-05..2026-10-07", p.of("A").span())
        assertEquals("2026-10-05..2026-10-09", p.of("B").span(), "it keeps the start it had, and ends after A and the days it has left")
        assertEquals(2, p.of("B").remainingDays)
        assertEquals(0, p.of("A").floatDays, "A is not behind: B just can't use the time it was reported in")
        assertTrue(p.of("A").critical)
        assertTrue(p.of("B").critical)
        assertEquals(day("2026-10-09"), p.finish)
    }

    @Test
    fun `a milestone reported partly done keeps its day and a span of zero`() {
        val p = plan(
            schedule(activity("A", 3), activity("M", 0, after("A"), progress = 40, actualStart = "2026-10-05"), activity("B", 1, after("M"))),
            today = monday, forecast = true,
        )
        assertEquals("2026-10-05..2026-10-05", p.of("M").span(), "a milestone is a day, so it keeps the one it was reported on")
        assertEquals("2026-10-06..2026-10-06", p.of("B").span(), "and what follows it follows that day")
        assertTrue(p.of("M").floatDays!! >= 0, "its span is zero, so it can't have been squeezed below none")
    }

    @Test
    fun `while the project is only planned nothing is pushed to today`() {
        val p = plan(schedule(activity("A", 1)), today = day("2026-10-14"), forecast = false)
        assertEquals("2026-10-05..2026-10-05", p.of("A").span())
    }

    @Test
    fun `a finished activity keeps the days it really took and its successor follows them`() {
        val p = plan(
            schedule(activity("A", 4, progress = 100, actualStart = "2026-10-05", actualFinish = "2026-10-06"), activity("B", 1, after("A"))),
            today = day("2026-10-09"), forecast = true,
        )
        assertEquals(ActivityState.DONE, p.of("A").state)
        assertEquals("2026-10-05..2026-10-06", p.of("A").span())
        assertNull(p.of("A").floatDays)
        assertFalse(p.of("A").critical)
        assertEquals("2026-10-09..2026-10-09", p.of("B").span(), "B hasn't started, so it can't be placed before today")
    }

    @Test
    fun `the baseline is compared with and not planned from`() {
        val p = plan(
            schedule(activity("A", 2, baseline = "2026-10-05" to "2026-10-06"), activity("B", 1, after("A"), baseline = "2026-10-07" to "2026-10-07")),
            today = day("2026-10-08"), forecast = true,
        )
        assertEquals("2026-10-08..2026-10-09", p.of("A").span())
        assertEquals(3, p.of("A").startVarianceDays)
        assertEquals(3, p.of("A").finishVarianceDays)
        assertEquals("2026-10-12..2026-10-12", p.of("B").span())
        assertEquals(3, p.of("B").finishVarianceDays)
        assertEquals(day("2026-10-07"), p.baselineFinish)
        assertEquals(3, p.finishVarianceDays, "the project ends three working days after its baseline")
    }

    @Test
    fun `without a baseline there is no variance`() {
        val p = plan(schedule(activity("A", 2)))
        assertNull(p.of("A").finishVarianceDays)
        assertNull(p.finishVarianceDays)
        assertNull(p.baselineFinish)
    }

    @Test
    fun `a purchase is due its lead time before the latest start`() {
        val p = plan(schedule(activity("A", 3), activity("B", 2, after("A"), lead = 10)))
        // B is critical, so it must start on Thursday 8 October; ten calendar days before is 28 September.
        assertEquals(day("2026-10-08"), p.of("B").lateStart)
        assertEquals(day("2026-09-28"), p.of("B").awardBy)
        assertNull(p.of("A").awardBy)
    }

    @Test
    fun `progress by zone is their average and weighs the plan by days`() {
        val zoned = activity("A", 3, zones = listOf(ZoneProgress("Piso 0", 100), ZoneProgress("Piso 1", 50)))
        assertEquals(75, ScheduleEngine.progressOf(zoned))
        val p = plan(schedule(zoned, activity("B", 1, after("A"))))
        assertEquals(75, p.of("A").progressPct)
        // 3 days at 75% and 1 day at 0%.
        assertEquals(56.25, p.progressPct, 0.001)
    }

    @Test
    fun `a predecessor of work held back by a no earlier than day has float`() {
        // B can't start before the 12th, so A (2 days from the 5th) can end as late as Friday the 9th: 3 days of float.
        val p = plan(schedule(activity("A", 2), activity("B", 1, after("A"), snet = "2026-10-12")))
        assertEquals(day("2026-10-12"), p.finish)
        assertEquals(0, p.of("B").floatDays)
        assertEquals(3, p.of("A").floatDays)
        assertEquals(day("2026-10-09"), p.of("A").lateFinish)
        assertEquals(listOf("id-B"), p.criticalPath)
    }

    @Test
    fun `the plan before its start and baselines before the anchor are counted`() {
        val p = plan(schedule(activity("A", 1, baseline = "2026-10-01" to "2026-10-02")), today = day("2026-10-14"), forecast = true)
        // Planned Thursday 1st and Friday 2nd (before the anchor on Monday the 5th); it now starts on Wednesday the 14th.
        assertEquals("2026-10-14..2026-10-14", p.of("A").span())
        assertEquals(8, p.of("A").finishVarianceDays, "Friday the 2nd to Wednesday the 14th is eight working days")
    }
}
