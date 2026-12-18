package com.rfm.edubot.building.model

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import org.bson.types.ObjectId

/**
 * How an activity waits for another: [FS] starts after the predecessor finishes, [SS] after it starts, [FF] finishes
 * after it finishes and [SF] finishes after it starts.
 */
enum class DependencyType { FS, SS, FF, SF }

/** An activity's wait for [predecessorId], with a [lagDays] in working days (negative: it may start that early). */
data class ActivityLink(val predecessorId: String, val type: DependencyType = DependencyType.FS, val lagDays: Int = 0)

/** How far one zone (a floor, a block, a wing) of an activity is. */
data class ZoneProgress(val name: String, val progressPct: Int)

/** The dates an activity was planned to have when the baseline was fixed. */
data class ActivityBaseline(val start: LocalDate, val finish: LocalDate)

/**
 * One piece of work of the schedule. [durationDays] is in working days of the schedule's calendar; zero is a
 * milestone. The dates it will have are computed, never stored: only what was typed and what was done is.
 */
data class Activity(
    val id: String,
    /** What people call it ("3.2"), unique in the schedule; links are typed with it and stored by [id]. */
    val code: String,
    val name: String,
    /** The heading it sits under, when the plan came from a tool that groups its tasks. */
    val group: String? = null,
    /** The project phase whose progress it feeds. */
    val phaseId: String? = null,
    val durationDays: Int = 1,
    val links: List<ActivityLink> = emptyList(),
    /** It can't start before this day, whatever it follows. */
    val startNoEarlierThan: LocalDate? = null,
    val progressPct: Int = 0,
    /** When it is measured by zone, the progress is their average and [progressPct] follows it. */
    val zones: List<ZoneProgress> = emptyList(),
    val actualStart: LocalDate? = null,
    val actualFinish: LocalDate? = null,
    val employeeId: ObjectId? = null,
    val supplierId: ObjectId? = null,
    /** Calendar days a purchase needs before the work: the award is due that long before the latest start. */
    val leadDays: Int? = null,
    val notes: String? = null,
    val baseline: ActivityBaseline? = null,
) {
    val isMilestone: Boolean get() = durationDays == 0
}

/** The days of the week a company works (Monday to Friday unless it says otherwise) and the days off. */
data class WorkCalendar(val workDays: Set<DayOfWeek> = DEFAULT_WORK_DAYS, val holidays: Set<LocalDate> = emptySet()) {
    companion object {
        val DEFAULT_WORK_DAYS: Set<DayOfWeek> = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
    }
}

/**
 * The plan of one project: its activities and the days it works. One per project, replaced as a whole (it holds at
 * most 2 000 activities) over the [version] it was read at, so two people editing don't lose each other's work.
 */
data class ProjectSchedule(
    val id: ObjectId = ObjectId(),
    val tenantId: ObjectId,
    val projectId: ObjectId,
    /** The first day of work: activities that follow nothing start on it. */
    val start: LocalDate,
    val calendar: WorkCalendar = WorkCalendar(),
    val activities: List<Activity> = emptyList(),
    val baselineAt: Instant? = null,
    val baselineBy: String? = null,
    /** The critical activities the watch last announced as late, to tell when that changes. */
    val watchedLate: List<String> = emptyList(),
    val version: Long = 0,
    val createdAt: Instant,
    val updatedAt: Instant,
)
