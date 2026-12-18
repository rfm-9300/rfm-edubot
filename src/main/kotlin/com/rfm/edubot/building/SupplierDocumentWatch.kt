package com.rfm.edubot.building

import com.rfm.edubot.building.model.ExpiryAlerts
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
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.hours

/**
 * A supplier's paper runs out with the calendar, not with a write. Every hour this looks at the documents that end within
 * [ExpiryAlerts.STEPS]'s first window (60 days) or already ended: when one has crossed a line it hadn't been told about
 * (60, 30 or 15 days to go, or ended) it appends `supplier_document.expiring` or `.expired` and tells the company's
 * admins. How far a document was told is kept on it, so each line is said once, however often the watch looks and even
 * when it was off for days (it then says the line the document is at, not each one it missed); a new expiry day starts
 * the alerts over from where the document stands. Documents of an archived supplier are left alone until it is restored.
 */
class SupplierDocumentWatch(private val mongo: MongoModule, private val tenants: TenantRepository, private val clock: () -> Instant = SystemClock::now) {
    suspend fun check() {
        tenants.findAll()
            .filter { tenant ->
                val modules = DashboardModules.effectiveFor(tenant)
                tenant.status == TenantStatus.ACTIVE && DashboardModules.SUPPLIERS in modules && DashboardModules.PROJECTS in modules
            }
            .forEach { check(it) }
    }

    /** How many documents of [tenant] it told the team about. */
    suspend fun check(tenant: Tenant): Int {
        val records = BuildingRecords(mongo, tenant.id)
        val today = clock().toLocalDateTime(TimeZone.of(TenantTimeZones.normalize(tenant.timezone))).date
        val due = records.supplierDocuments.dueBy(today.plus(ExpiryAlerts.STEPS.first(), DateTimeUnit.DAY))
        if (due.isEmpty()) return 0
        val suppliers = records.suppliers.findByIds(due.map { it.supplierId })
        var announced = 0
        for (document in due) {
            val supplier = suppliers[document.supplierId]?.takeIf { it.archivedAt == null } ?: continue
            val step = document.step(today)
            val days = document.daysLeft(today) ?: continue
            if (step <= document.alerted || !records.supplierDocuments.markAlerted(document, step)) continue
            val expired = step >= ExpiryAlerts.EXPIRED
            val window = if (expired) 0 else ExpiryAlerts.windowOf(step)
            if (expired) records.events.supplierDocumentExpired(document, supplier, -days) else records.events.supplierDocumentExpiring(document, supplier, window, days)
            runCatching {
                records.notifications.notify(
                    tenantId = tenant.id,
                    kind = if (expired) NotificationKinds.SUPPLIER_DOCUMENT_EXPIRED else NotificationKinds.SUPPLIER_DOCUMENT_EXPIRING,
                    audience = NotificationAudience.ADMINS,
                    params = mapOf(
                        "title" to document.title, "supplier" to supplier.name, "days" to (if (expired) -days else days).toString(),
                        "window" to window.toString(),
                    ),
                    link = DashboardModules.SUPPLIERS,
                    subject = SubjectRef.of(SubjectTypes.SUPPLIER_DOCUMENT, document.id),
                )
            }
            announced++
        }
        return announced
    }

    fun job(lease: SchedulerLease?): PeriodicJob = PeriodicJob("supplier-document-watch", INTERVAL, lease) { check() }

    private companion object {
        val INTERVAL = 1.hours
    }
}
