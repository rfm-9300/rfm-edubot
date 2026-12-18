package com.rfm.edubot.building

import com.rfm.edubot.building.model.ProjectStatus
import com.rfm.edubot.building.model.WorkCalendar
import com.rfm.edubot.dashboard.DashboardModules
import com.rfm.edubot.events.SubjectRef
import com.rfm.edubot.events.SubjectTypes
import com.rfm.edubot.notifications.NotificationAudience
import com.rfm.edubot.notifications.NotificationKinds
import com.rfm.edubot.persistence.MongoModule
import com.rfm.edubot.shared.SystemClock
import com.rfm.edubot.shared.jobs.PeriodicJob
import com.rfm.edubot.shared.jobs.SchedulerLease
import com.rfm.edubot.tenant.TenantRepository
import com.rfm.edubot.tenant.model.Tenant
import com.rfm.edubot.tenant.model.TenantStatus
import com.rfm.edubot.tenant.model.TenantTimeZones
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.hours

/**
 * A task is late with the calendar, not with a write. Every hour this looks at the open tasks of the projects being
 * planned or built that were due before today: the first look at one appends `task.overdue`, and once it is
 * [ESCALATE_AFTER_DAYS] working days late it appends `task.escalated` and tells the company's admins, who stand for
 * the direction. How far a task was chased is kept on it, so each step is said once; moving its day or reopening it
 * starts over. Working days are the ones of the project's plan (Monday to Friday while it has none).
 */
class TaskWatch(private val mongo: MongoModule, private val tenants: TenantRepository, private val clock: () -> Instant = SystemClock::now) {
    suspend fun check() {
        tenants.findAll()
            .filter { it.status == TenantStatus.ACTIVE && DashboardModules.PROJECTS in DashboardModules.effectiveFor(it) }
            .forEach { check(it) }
    }

    /** How many tasks of [tenant] it announced as late, or as late enough to tell the direction. */
    suspend fun check(tenant: Tenant): Int {
        val records = BuildingRecords(mongo, tenant.id)
        val today = clock().toLocalDateTime(TimeZone.of(TenantTimeZones.normalize(tenant.timezone))).date
        val projects = records.projects.list(listOf(ProjectStatus.PLANNING, ProjectStatus.ACTIVE)).associateBy { it.id }
        val late = records.tasks.overdue(projects.keys, today)
        if (late.isEmpty()) return 0
        val calendars = records.schedules.forProjects(late.map { it.projectId }.distinct()).mapValues { it.value.calendar }
        var announced = 0
        for (task in late) {
            val project = projects[task.projectId] ?: continue
            val due = task.dueDate ?: continue
            val days = workingDaysLate(due, today, calendars[task.projectId] ?: WorkCalendar())
            if (days < 1) continue // past its day, but only over a weekend or a holiday: nobody could have done it yet
            val level = if (days >= ESCALATE_AFTER_DAYS) ESCALATED else OVERDUE
            if (level <= task.chased || !records.tasks.markChased(task, level)) continue
            if (task.chased < OVERDUE) records.events.taskLate(task, project, days, escalated = false)
            if (level == ESCALATED) {
                records.events.taskLate(task, project, days, escalated = true)
                runCatching {
                    records.notifications.notify(
                        tenantId = tenant.id,
                        kind = NotificationKinds.TASK_ESCALATED,
                        audience = NotificationAudience.ADMINS,
                        params = mapOf(
                            "number" to task.number, "title" to task.title, "project" to project.name, "days" to days.toString(),
                            "owner" to task.ownerId?.let { records.employees.findById(it)?.name }.orEmpty(),
                        ),
                        link = DashboardModules.PROJECTS,
                        subject = SubjectRef.of(SubjectTypes.PROJECT_TASK, task.id),
                    )
                }
            }
            announced++
        }
        return announced
    }

    fun job(lease: SchedulerLease?): PeriodicJob = PeriodicJob("building-task-watch", INTERVAL, lease) { check() }

    companion object {
        /** Working days past its day after which a task is the direction's business. */
        const val ESCALATE_AFTER_DAYS = 2
        private const val OVERDUE = 1
        private const val ESCALATED = 2
        private val INTERVAL = 1.hours

        /**
         * The working days of [calendar] that have passed since [due] and up to [today]: a task due Friday is one day
         * late on Monday and two on Tuesday; weekends and holidays don't count. Zero while [today] is not after [due].
         */
        internal fun workingDaysLate(due: LocalDate, today: LocalDate, calendar: WorkCalendar): Int {
            if (today <= due) return 0
            val axis = WorkAxis(calendar, due)
            return axis.onOrBefore(today) - axis.onOrBefore(due)
        }
    }
}
