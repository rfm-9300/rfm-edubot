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
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.hours

/**
 * A delivery is late with the calendar, not with a write. Every hour this looks at the open orders of the projects being
 * planned or built that were expected before today and are not delivered in full ([ProcurementRules.isLate]): the first
 * look at one appends `purchase_order.late` and tells the company's admins. The day it was told about is kept on the
 * order, so it is said once however often the watch looks and even when it was off for days; a new expected day starts
 * it over, since that is a new promise. Calendar days, not working days: goods arrive when the supplier says, and a
 * delivery can be on a Saturday. An order of a project that is on hold, finished or cancelled is left alone, as is one
 * with no expected day (an offer without a lead time promises none), cancelled or closed.
 */
class PurchaseOrderWatch(private val mongo: MongoModule, private val tenants: TenantRepository, private val clock: () -> Instant = SystemClock::now) {
    suspend fun check() {
        tenants.findAll()
            .filter { tenant ->
                val modules = DashboardModules.effectiveFor(tenant)
                tenant.status == TenantStatus.ACTIVE && DashboardModules.PROJECTS in modules && DashboardModules.SUPPLIERS in modules
            }
            .forEach { check(it) }
    }

    /** How many orders of [tenant] it told the team were late. */
    suspend fun check(tenant: Tenant): Int {
        val records = BuildingRecords(mongo, tenant.id)
        val today = clock().toLocalDateTime(TimeZone.of(TenantTimeZones.normalize(tenant.timezone))).date
        val projects = records.projects.list(listOf(ProjectStatus.PLANNING, ProjectStatus.ACTIVE)).associateBy { it.id }
        val late = records.purchaseOrders.expectedBefore(projects.keys, today)
            .filter { ProcurementRules.isLate(it, today) && it.lateAlertedFor != it.expectedOn }
        if (late.isEmpty()) return 0
        val suppliers = records.suppliers.findByIds(late.map { it.supplierId })
        var told = 0
        for (order in late) {
            val project = projects[order.projectId] ?: continue
            val expected = order.expectedOn ?: continue
            val pack = records.purchasePackages.findById(order.packageId) ?: continue
            val supplier = suppliers[order.supplierId] ?: continue
            if (!records.purchaseOrders.markLate(order)) continue
            val days = expected.daysUntil(today)
            records.events.orderLate(order, pack, project, supplier, days)
            runCatching {
                records.notifications.notify(
                    tenantId = tenant.id,
                    kind = NotificationKinds.PROCUREMENT_ORDER_LATE,
                    audience = NotificationAudience.ADMINS,
                    params = mapOf(
                        "number" to order.number, "supplier" to supplier.name, "project" to project.number, "package" to pack.name,
                        "days" to days.toString(), "expectedOn" to expected.toString(),
                    ),
                    link = DashboardModules.PROJECTS,
                    subject = SubjectRef.of(SubjectTypes.PURCHASE_ORDER, order.id),
                )
            }
            told++
        }
        return told
    }

    fun job(lease: SchedulerLease?): PeriodicJob = PeriodicJob("purchase-order-watch", INTERVAL, lease) { check() }

    private companion object {
        val INTERVAL = 1.hours
    }
}
