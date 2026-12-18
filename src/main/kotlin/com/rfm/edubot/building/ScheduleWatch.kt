package com.rfm.edubot.building

import com.rfm.edubot.building.model.ProjectStatus
import com.rfm.edubot.dashboard.DashboardModules
import com.rfm.edubot.persistence.MongoModule
import com.rfm.edubot.shared.SystemClock
import com.rfm.edubot.shared.jobs.PeriodicJob
import com.rfm.edubot.shared.jobs.SchedulerLease
import com.rfm.edubot.tenant.TenantRepository
import com.rfm.edubot.tenant.model.Tenant
import com.rfm.edubot.tenant.model.TenantStatus
import com.rfm.edubot.tenant.model.TenantTimeZones
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.hours

/**
 * The critical path slips with the calendar as much as with writes: an activity nobody started is later every
 * day. Every hour this looks at the plan of each running project that has a baseline, and appends
 * `project.critical_delayed` when critical activities are more than [CRITICAL_DELAY_DAYS] working days behind it
 * that the last look hadn't announced. What was announced is kept on the plan, so a delay is said once, and said
 * again if it clears and comes back.
 */
class ScheduleWatch(private val mongo: MongoModule, private val tenants: TenantRepository, private val clock: () -> Instant = SystemClock::now) {
    suspend fun check() {
        tenants.findAll()
            .filter { it.status == TenantStatus.ACTIVE && DashboardModules.PROJECTS in DashboardModules.effectiveFor(it) }
            .forEach { check(it) }
    }

    /** How many projects of [tenant] it announced as having critical work behind. */
    suspend fun check(tenant: Tenant): Int {
        val records = BuildingRecords(mongo, tenant.id)
        val today = clock().toLocalDateTime(TimeZone.of(TenantTimeZones.normalize(tenant.timezone))).date
        val running = records.projects.list(listOf(ProjectStatus.ACTIVE))
        val schedules = records.schedules.forProjects(running.map { it.id })
        var announced = 0
        for (project in running) {
            val schedule = schedules[project.id]?.takeIf { it.baselineAt != null } ?: continue
            val computed = (ScheduleEngine.compute(schedule, today, forecast = true) as? ScheduleResult.Ok)?.schedule ?: continue
            val late = computed.activities.filter { it.critical && (it.finishVarianceDays ?: 0) > CRITICAL_DELAY_DAYS }
            val ids = late.map { it.activity.id }
            if (ids.toSet() == schedule.watchedLate.toSet()) continue
            records.schedules.setWatchedLate(schedule.id, ids)
            val fresh = late.filter { it.activity.id !in schedule.watchedLate }
            if (fresh.isEmpty()) continue
            records.events.criticalDelayed(project, late.maxOf { it.finishVarianceDays ?: 0 }, fresh.map { it.activity.code })
            announced++
        }
        return announced
    }

    fun job(lease: SchedulerLease?): PeriodicJob = PeriodicJob("building-schedule-watch", INTERVAL, lease) { check() }

    companion object {
        /** More working days than this behind the baseline is worth telling. */
        const val CRITICAL_DELAY_DAYS = 2
        private val INTERVAL = 1.hours
    }
}
