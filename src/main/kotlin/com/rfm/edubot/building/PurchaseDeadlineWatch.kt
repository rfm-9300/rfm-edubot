package com.rfm.edubot.building

import com.rfm.edubot.building.model.ProjectStatus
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
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.bson.types.ObjectId
import kotlin.math.abs
import kotlin.time.Duration.Companion.hours

/**
 * A purchase runs out of time with the plan, not with a write: when the floor slips, so does the day the partitions have
 * to be awarded by. Every hour this looks at the packages of the projects being planned or built that supply a plan
 * activity and have no approved award, works out the day each has to be awarded by from the plan as it stands today
 * ([ProcurementRules.awardDeadline]) and, when one is fewer than [ProcurementRules.AWARD_WARNING_DAYS] days away, appends
 * `purchase_package.deadline_near` and tells the company's admins, who are the ones who approve an award. When the day
 * passes, or the work begins with nothing awarded, it says so once more (`.deadline_passed`). What was told is kept on the
 * package with the day it was due (`deadlineAlert`), so each step is said once however often the watch looks; the plan
 * moving that day starts it over, since the situation is new.
 */
class PurchaseDeadlineWatch(private val mongo: MongoModule, private val tenants: TenantRepository, private val clock: () -> Instant = SystemClock::now) {
    suspend fun check() {
        tenants.findAll()
            .filter { tenant ->
                val modules = DashboardModules.effectiveFor(tenant)
                tenant.status == TenantStatus.ACTIVE && DashboardModules.PROJECTS in modules && DashboardModules.SUPPLIERS in modules
            }
            .forEach { check(it) }
    }

    /** How many packages of [tenant] it told the team about. */
    suspend fun check(tenant: Tenant): Int {
        val records = BuildingRecords(mongo, tenant.id)
        val today = clock().toLocalDateTime(TimeZone.of(TenantTimeZones.normalize(tenant.timezone))).date
        val projects = records.projects.list(listOf(ProjectStatus.PLANNING, ProjectStatus.ACTIVE)).associateBy { it.id }
        val waiting = records.purchasePackages.awaitingAward(projects.keys)
        if (waiting.isEmpty()) return 0
        val plans = HashMap<ObjectId, Map<String, ScheduledActivity>>()
        var told = 0
        for (pack in waiting) {
            val project = projects[pack.projectId] ?: continue
            val plan = plans.getOrPut(project.id) { records.plannedActivities(project, today).associateBy { it.activity.id } }
            val activity = plan[pack.activityId] ?: continue
            val deadline = ProcurementRules.awardDeadline(pack, activity, today) ?: continue
            val level = when (deadline.timing) {
                AwardTiming.NEAR -> NEAR
                AwardTiming.OVERDUE -> PASSED
                else -> continue
            }
            if (!records.purchasePackages.markDeadline(pack, deadline.awardBy?.toString() ?: STARTED, level)) continue
            records.events.awardDeadline(pack, project, activity.activity, deadline)
            runCatching {
                records.notifications.notify(
                    tenantId = tenant.id,
                    kind = if (level == PASSED) NotificationKinds.PROCUREMENT_DEADLINE_PASSED else NotificationKinds.PROCUREMENT_DEADLINE_NEAR,
                    audience = NotificationAudience.ADMINS,
                    params = mapOf(
                        "number" to pack.number, "name" to pack.name, "project" to project.number,
                        "activity" to "${activity.activity.code} · ${activity.activity.name}",
                        "days" to (deadline.daysLeft?.let { abs(it) }?.toString() ?: ""), "awardBy" to (deadline.awardBy?.toString() ?: ""),
                    ),
                    link = DashboardModules.PROJECTS,
                    subject = SubjectRef.of(SubjectTypes.PURCHASE_PACKAGE, pack.id),
                )
            }
            told++
        }
        return told
    }

    fun job(lease: SchedulerLease?): PeriodicJob = PeriodicJob("purchase-deadline-watch", INTERVAL, lease) { check() }

    private companion object {
        const val NEAR = 1
        const val PASSED = 2

        /** The `key` of a package whose activity began with nothing awarded: there is no day left to tell it by. */
        const val STARTED = "started"
        val INTERVAL = 1.hours
    }
}
