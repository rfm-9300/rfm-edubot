package com.rfm.edubot.building

import com.rfm.edubot.building.model.Activity
import com.rfm.edubot.building.model.ChangeOrder
import com.rfm.edubot.building.model.ChangeOrderStatus
import com.rfm.edubot.building.model.DecidedVia
import com.rfm.edubot.building.model.Meeting
import com.rfm.edubot.building.model.IssueStatus
import com.rfm.edubot.building.model.Measurement
import com.rfm.edubot.building.model.OfferVia
import com.rfm.edubot.building.model.CheckResult
import com.rfm.edubot.building.model.Project
import com.rfm.edubot.building.model.PurchaseOrder
import com.rfm.edubot.building.model.PurchasePackage
import com.rfm.edubot.building.model.ProjectReport
import com.rfm.edubot.building.model.QualityCheck
import com.rfm.edubot.building.model.ProjectTask
import com.rfm.edubot.building.model.ProjectStatus
import com.rfm.edubot.building.model.SiteIssue
import com.rfm.edubot.building.model.SiteLogEntry
import com.rfm.edubot.building.model.SitePhoto
import com.rfm.edubot.building.model.SupplierDocument
import com.rfm.edubot.building.model.Handover
import com.rfm.edubot.building.model.Walkthrough
import com.rfm.edubot.crm.model.Invoice
import com.rfm.edubot.crm.model.Supplier
import com.rfm.edubot.events.DomainEventLog
import com.rfm.edubot.events.DomainEventTypes
import com.rfm.edubot.events.SubjectRef
import com.rfm.edubot.events.SubjectTypes
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.bson.types.ObjectId

/**
 * The domain events Building appends after its writes, best effort like the CRM's: agents react to the ones with a
 * spec, all of them are the activity log, and naming the project and its client as related records puts them on
 * those records' history.
 */
class BuildingEvents(private val log: DomainEventLog, private val tenantId: ObjectId) {
    suspend fun projectCreated(project: Project) =
        append(DomainEventTypes.PROJECT_CREATED, SubjectRef.of(SubjectTypes.PROJECT, project.id), project, project(project))

    suspend fun projectStatusChanged(project: Project, from: ProjectStatus) =
        append(DomainEventTypes.PROJECT_STATUS_CHANGED, SubjectRef.of(SubjectTypes.PROJECT, project.id), project, project(project) { put("from", from.name); put("to", project.status.name) })

    /** Appends `project.at_risk` or `project.delayed` when [to] is one of those; any other move is no event. Whether it appended. */
    suspend fun projectFellBehind(project: Project, from: ProjectHealth, to: ProjectHealth): Boolean {
        val type = when (to) {
            ProjectHealth.AT_RISK -> DomainEventTypes.PROJECT_AT_RISK
            ProjectHealth.DELAYED -> DomainEventTypes.PROJECT_DELAYED
            else -> return false
        }
        append(type, SubjectRef.of(SubjectTypes.PROJECT, project.id), project, project(project) { put("from", from.name); put("to", to.name) })
        return true
    }

    suspend fun projectUpdated(project: Project) =
        append(DomainEventTypes.PROJECT_UPDATED, SubjectRef.of(SubjectTypes.PROJECT, project.id), project, project(project))

    suspend fun projectDeleted(project: Project) =
        append(DomainEventTypes.PROJECT_DELETED, SubjectRef.of(SubjectTypes.PROJECT, project.id), project, project(project))

    /** The phases rewritten, or [phase]'s progress set to [toPct]. */
    suspend fun projectPhasesChanged(project: Project, phase: String? = null, toPct: Int? = null) =
        append(
            DomainEventTypes.PROJECT_PHASES_CHANGED, SubjectRef.of(SubjectTypes.PROJECT, project.id), project,
            project(project) {
                put("phases", project.phases.size)
                phase?.let { put("phase", it) }
                toPct?.let { put("toPct", it) }
            },
        )

    /** A write to the plan: [action] is one of [ScheduleActions]; fixing the baseline and importing a plan have their own events. */
    suspend fun scheduleChanged(project: Project, action: String, extra: JsonObjectBuilder.() -> Unit = {}) {
        val type = when (action) {
            ScheduleActions.BASELINE_SET -> DomainEventTypes.PROJECT_BASELINE_SET
            ScheduleActions.IMPORTED -> DomainEventTypes.PROJECT_SCHEDULE_IMPORTED
            else -> DomainEventTypes.PROJECT_SCHEDULE_CHANGED
        }
        append(type, SubjectRef.of(SubjectTypes.PROJECT, project.id), project, project(project) { put("action", action); extra() })
    }

    /** The critical activities of the plan ([codes]) are more than [days] working days later than the baseline planned. */
    suspend fun criticalDelayed(project: Project, days: Int, codes: List<String>) =
        append(
            DomainEventTypes.PROJECT_CRITICAL_DELAYED, SubjectRef.of(SubjectTypes.PROJECT, project.id), project,
            project(project) { put("days", days); put("activities", codes.take(MAX_LISTED).joinToString(", ")) },
        )

    suspend fun taskCreated(task: ProjectTask, project: Project) =
        append(DomainEventTypes.TASK_CREATED, SubjectRef.of(SubjectTypes.PROJECT_TASK, task.id), project, task(task, project), taskRefs(task))

    suspend fun taskUpdated(task: ProjectTask, project: Project) =
        append(DomainEventTypes.TASK_UPDATED, SubjectRef.of(SubjectTypes.PROJECT_TASK, task.id), project, task(task, project), taskRefs(task))

    suspend fun taskCompleted(task: ProjectTask, project: Project) =
        append(DomainEventTypes.TASK_COMPLETED, SubjectRef.of(SubjectTypes.PROJECT_TASK, task.id), project, task(task, project), taskRefs(task))

    suspend fun taskReopened(task: ProjectTask, project: Project) =
        append(DomainEventTypes.TASK_REOPENED, SubjectRef.of(SubjectTypes.PROJECT_TASK, task.id), project, task(task, project), taskRefs(task))

    suspend fun taskDeleted(task: ProjectTask, project: Project) =
        append(DomainEventTypes.TASK_DELETED, SubjectRef.of(SubjectTypes.PROJECT_TASK, task.id), project, task(task, project), taskRefs(task))

    /** An open task is [days] working days past its day, [escalated] once the direction is to be told. */
    suspend fun taskLate(task: ProjectTask, project: Project, days: Int, escalated: Boolean) =
        append(
            if (escalated) DomainEventTypes.TASK_ESCALATED else DomainEventTypes.TASK_OVERDUE,
            SubjectRef.of(SubjectTypes.PROJECT_TASK, task.id), project, task(task, project) { put("days", days) }, taskRefs(task),
        )

    suspend fun supplierDocumentAdded(document: SupplierDocument, supplier: Supplier) =
        appendForSupplier(DomainEventTypes.SUPPLIER_DOCUMENT_ADDED, document, supplier, supplierDocument(document, supplier))

    suspend fun supplierDocumentUpdated(document: SupplierDocument, supplier: Supplier) =
        appendForSupplier(DomainEventTypes.SUPPLIER_DOCUMENT_UPDATED, document, supplier, supplierDocument(document, supplier))

    suspend fun supplierDocumentDeleted(document: SupplierDocument, supplier: Supplier) =
        appendForSupplier(DomainEventTypes.SUPPLIER_DOCUMENT_DELETED, document, supplier, supplierDocument(document, supplier))

    /** [document] ends in [days] days; [window] is the line it crossed (60, 30 or 15). */
    suspend fun supplierDocumentExpiring(document: SupplierDocument, supplier: Supplier, window: Int, days: Int) =
        appendForSupplier(
            DomainEventTypes.SUPPLIER_DOCUMENT_EXPIRING, document, supplier,
            supplierDocument(document, supplier) { put("window", window); put("days", days) },
        )

    /** [document] ended [days] days ago. */
    suspend fun supplierDocumentExpired(document: SupplierDocument, supplier: Supplier, days: Int) =
        appendForSupplier(DomainEventTypes.SUPPLIER_DOCUMENT_EXPIRED, document, supplier, supplierDocument(document, supplier) { put("days", days) })

    suspend fun qualityCheckCreated(check: QualityCheck, project: Project) =
        append(DomainEventTypes.QUALITY_CHECK_CREATED, SubjectRef.of(SubjectTypes.QUALITY_CHECK, check.id), project, qualityCheck(check, project), qualityRefs(check))

    suspend fun qualityCheckUpdated(check: QualityCheck, project: Project) =
        append(DomainEventTypes.QUALITY_CHECK_UPDATED, SubjectRef.of(SubjectTypes.QUALITY_CHECK, check.id), project, qualityCheck(check, project), qualityRefs(check))

    /** The check was signed off: with what it found, so an agent can tell the people who answer for it. */
    suspend fun qualityCheckSignedOff(check: QualityCheck, project: Project) =
        append(
            DomainEventTypes.QUALITY_CHECK_SIGNED_OFF, SubjectRef.of(SubjectTypes.QUALITY_CHECK, check.id), project,
            qualityCheck(check, project) { check.signedOffBy?.let { put("signedOffBy", it) } }, qualityRefs(check),
        )

    /** A signed-off check was corrected: [changed] points, and the reason it was given. */
    suspend fun qualityCheckCorrected(check: QualityCheck, project: Project, changed: Int) =
        append(
            DomainEventTypes.QUALITY_CHECK_CORRECTED, SubjectRef.of(SubjectTypes.QUALITY_CHECK, check.id), project,
            qualityCheck(check, project) {
                put("changed", changed)
                check.corrections.lastOrNull()?.let { put("reason", it.reason); put("correctedBy", it.by) }
            },
            qualityRefs(check),
        )

    suspend fun qualityCheckDeleted(check: QualityCheck, project: Project) =
        append(DomainEventTypes.QUALITY_CHECK_DELETED, SubjectRef.of(SubjectTypes.QUALITY_CHECK, check.id), project, qualityCheck(check, project), qualityRefs(check))

    // ── Purchasing ──

    suspend fun packageCreated(pack: PurchasePackage, project: Project) =
        append(DomainEventTypes.PURCHASE_PACKAGE_CREATED, SubjectRef.of(SubjectTypes.PURCHASE_PACKAGE, pack.id), project, purchasePackage(pack, project))

    suspend fun packageUpdated(pack: PurchasePackage, project: Project) =
        append(DomainEventTypes.PURCHASE_PACKAGE_UPDATED, SubjectRef.of(SubjectTypes.PURCHASE_PACKAGE, pack.id), project, purchasePackage(pack, project))

    suspend fun packageDeleted(pack: PurchasePackage, project: Project) =
        append(DomainEventTypes.PURCHASE_PACKAGE_DELETED, SubjectRef.of(SubjectTypes.PURCHASE_PACKAGE, pack.id), project, purchasePackage(pack, project))

    /** [suppliers] suppliers were asked for a price. */
    suspend fun packageConsulted(pack: PurchasePackage, project: Project, suppliers: List<Supplier>) =
        append(
            DomainEventTypes.PURCHASE_PACKAGE_CONSULTED, SubjectRef.of(SubjectTypes.PURCHASE_PACKAGE, pack.id), project,
            purchasePackage(pack, project) { put("suppliers", suppliers.size) }, suppliers.map { SubjectRef.of(SubjectTypes.SUPPLIER, it.id) },
        )

    suspend fun offerReceived(pack: PurchasePackage, project: Project, supplier: Supplier, totalCents: Long, complete: Boolean, via: OfferVia = OfferVia.TEAM) =
        append(
            DomainEventTypes.PURCHASE_PACKAGE_OFFER_RECEIVED, SubjectRef.of(SubjectTypes.PURCHASE_PACKAGE, pack.id), project,
            purchasePackage(pack, project) { put("supplierName", supplier.name); put("offerCents", totalCents); put("complete", complete); put("via", via.name) },
            listOf(SubjectRef.of(SubjectTypes.SUPPLIER, supplier.id)),
        )

    suspend fun offerDeclined(pack: PurchasePackage, project: Project, supplier: Supplier, via: OfferVia = OfferVia.TEAM) =
        append(
            DomainEventTypes.PURCHASE_PACKAGE_OFFER_DECLINED, SubjectRef.of(SubjectTypes.PURCHASE_PACKAGE, pack.id), project,
            purchasePackage(pack, project) { put("supplierName", supplier.name); put("via", via.name) },
            listOf(SubjectRef.of(SubjectTypes.SUPPLIER, supplier.id)),
        )

    suspend fun awardProposed(pack: PurchasePackage, project: Project, totalCents: Long, by: String) =
        append(
            DomainEventTypes.PURCHASE_PACKAGE_AWARD_PROPOSED, SubjectRef.of(SubjectTypes.PURCHASE_PACKAGE, pack.id), project,
            purchasePackage(pack, project) { put("awardCents", totalCents); put("proposedBy", by) },
        )

    suspend fun packageAwarded(pack: PurchasePackage, project: Project, totalCents: Long, orders: List<PurchaseOrder>, suppliers: List<Supplier>) =
        append(
            DomainEventTypes.PURCHASE_PACKAGE_AWARDED, SubjectRef.of(SubjectTypes.PURCHASE_PACKAGE, pack.id), project,
            purchasePackage(pack, project) { put("awardCents", totalCents); put("orders", orders.size) },
            suppliers.map { SubjectRef.of(SubjectTypes.SUPPLIER, it.id) },
        )

    suspend fun awardRejected(pack: PurchasePackage, project: Project, reason: String?) =
        append(
            DomainEventTypes.PURCHASE_PACKAGE_AWARD_REJECTED, SubjectRef.of(SubjectTypes.PURCHASE_PACKAGE, pack.id), project,
            purchasePackage(pack, project) { reason?.let { put("reason", it) } },
        )

    /** A package that supplies [activity] of the plan is close to the day its award is due, or past it, with no award approved. */
    internal suspend fun awardDeadline(pack: PurchasePackage, project: Project, activity: Activity, deadline: AwardDeadline) =
        append(
            if (deadline.timing == AwardTiming.OVERDUE) DomainEventTypes.PURCHASE_PACKAGE_DEADLINE_PASSED else DomainEventTypes.PURCHASE_PACKAGE_DEADLINE_NEAR,
            SubjectRef.of(SubjectTypes.PURCHASE_PACKAGE, pack.id), project,
            purchasePackage(pack, project) {
                put("activityCode", activity.code)
                put("activityName", activity.name)
                deadline.awardBy?.let { put("awardBy", it.toString()) }
                deadline.daysLeft?.let { put("daysLeft", it) }
            },
        )

    suspend fun orderIssued(order: PurchaseOrder, pack: PurchasePackage, project: Project, supplier: Supplier) =
        append(DomainEventTypes.PURCHASE_ORDER_ISSUED, SubjectRef.of(SubjectTypes.PURCHASE_ORDER, order.id), project, purchaseOrder(order, pack, project, supplier), orderRefs(order, pack, supplier))

    suspend fun orderUpdated(order: PurchaseOrder, pack: PurchasePackage, project: Project, supplier: Supplier) =
        append(DomainEventTypes.PURCHASE_ORDER_UPDATED, SubjectRef.of(SubjectTypes.PURCHASE_ORDER, order.id), project, purchaseOrder(order, pack, project, supplier), orderRefs(order, pack, supplier))

    suspend fun deliveryRecorded(order: PurchaseOrder, pack: PurchasePackage, project: Project, supplier: Supplier) =
        append(DomainEventTypes.PURCHASE_ORDER_DELIVERY_RECORDED, SubjectRef.of(SubjectTypes.PURCHASE_ORDER, order.id), project, purchaseOrder(order, pack, project, supplier), orderRefs(order, pack, supplier))

    /** The last of the goods arrived. */
    suspend fun orderDelivered(order: PurchaseOrder, pack: PurchasePackage, project: Project, supplier: Supplier) =
        append(DomainEventTypes.PURCHASE_ORDER_DELIVERED, SubjectRef.of(SubjectTypes.PURCHASE_ORDER, order.id), project, purchaseOrder(order, pack, project, supplier), orderRefs(order, pack, supplier))

    /** The order is still not delivered in full [daysLate] days after the day it was expected on. */
    suspend fun orderLate(order: PurchaseOrder, pack: PurchasePackage, project: Project, supplier: Supplier, daysLate: Int) =
        append(
            DomainEventTypes.PURCHASE_ORDER_LATE, SubjectRef.of(SubjectTypes.PURCHASE_ORDER, order.id), project,
            purchaseOrder(order, pack, project, supplier) { put("daysLate", daysLate) }, orderRefs(order, pack, supplier),
        )

    suspend fun invoiceAdded(order: PurchaseOrder, pack: PurchasePackage, project: Project, supplier: Supplier) =
        append(DomainEventTypes.PURCHASE_ORDER_INVOICE_ADDED, SubjectRef.of(SubjectTypes.PURCHASE_ORDER, order.id), project, purchaseOrder(order, pack, project, supplier), orderRefs(order, pack, supplier))

    suspend fun orderClosed(order: PurchaseOrder, pack: PurchasePackage, project: Project, supplier: Supplier) =
        append(DomainEventTypes.PURCHASE_ORDER_CLOSED, SubjectRef.of(SubjectTypes.PURCHASE_ORDER, order.id), project, purchaseOrder(order, pack, project, supplier), orderRefs(order, pack, supplier))

    suspend fun orderCancelled(order: PurchaseOrder, pack: PurchasePackage, project: Project, supplier: Supplier) =
        append(DomainEventTypes.PURCHASE_ORDER_CANCELLED, SubjectRef.of(SubjectTypes.PURCHASE_ORDER, order.id), project, purchaseOrder(order, pack, project, supplier), orderRefs(order, pack, supplier))

    suspend fun meetingRecorded(meeting: Meeting, project: Project) =
        append(DomainEventTypes.MEETING_RECORDED, SubjectRef.of(SubjectTypes.MEETING, meeting.id), project, meeting(meeting, project))

    suspend fun meetingUpdated(meeting: Meeting, project: Project) =
        append(DomainEventTypes.MEETING_UPDATED, SubjectRef.of(SubjectTypes.MEETING, meeting.id), project, meeting(meeting, project))

    suspend fun meetingDeleted(meeting: Meeting, project: Project) =
        append(DomainEventTypes.MEETING_DELETED, SubjectRef.of(SubjectTypes.MEETING, meeting.id), project, meeting(meeting, project))

    /** [action] is one of [ShareActions]. */
    suspend fun projectShareChanged(project: Project, action: String) =
        append(DomainEventTypes.PROJECT_SHARE_CHANGED, SubjectRef.of(SubjectTypes.PROJECT, project.id), project, project(project) { put("action", action) })

    /** A joint snag list's page for the client: [action] is one of [ShareActions] (`on`, `rotated`, `off`). */
    suspend fun walkthroughShareChanged(project: Project, walkthrough: Walkthrough, action: String) =
        append(
            DomainEventTypes.PROJECT_SNAGS_SHARE_CHANGED, SubjectRef.of(SubjectTypes.PROJECT, project.id), project,
            project(project) { put("action", action); put("walkthroughNumber", walkthrough.number); put("walkthroughTitle", walkthrough.title) },
        )

    /** A handover was signed on the screen: which one, whether critical items were left open by an administrator's decision, and how many pending items the client agreed to. */
    suspend fun handoverSigned(project: Project, handover: Handover) =
        append(
            DomainEventTypes.PROJECT_HANDOVER_SIGNED, SubjectRef.of(SubjectTypes.PROJECT, project.id), project,
            project(project) {
                put("handoverNumber", handover.number)
                put("kind", handover.kind.name)
                put("override", handover.signature?.override != null)
                put("pendingItems", handover.signature?.openTotal ?: 0)
            },
        )

    /** The client's project page was sent by email to [to]. */
    suspend fun projectLinkEmailed(project: Project, to: String) =
        append(DomainEventTypes.PROJECT_LINK_EMAILED, SubjectRef.of(SubjectTypes.PROJECT, project.id), project, project(project) { put("to", to) })

    suspend fun retentionInvoiced(project: Project, invoice: Invoice, amountCents: Long) =
        append(
            DomainEventTypes.PROJECT_RETENTION_INVOICED, SubjectRef.of(SubjectTypes.PROJECT, project.id), project,
            project(project) { put("invoiceId", invoice.id.toHexString()); put("invoiceNumber", invoice.number); put("amountCents", amountCents) },
            extra = listOf(SubjectRef.of(SubjectTypes.INVOICE, invoice.id)),
        )

    suspend fun siteLogCreated(entry: SiteLogEntry, project: Project) =
        append(DomainEventTypes.SITE_LOG_CREATED, SubjectRef.of(SubjectTypes.SITE_LOG, entry.id), project, siteLog(entry, project))

    suspend fun siteLogUpdated(entry: SiteLogEntry, project: Project) =
        append(DomainEventTypes.SITE_LOG_UPDATED, SubjectRef.of(SubjectTypes.SITE_LOG, entry.id), project, siteLog(entry, project))

    suspend fun siteLogDeleted(entry: SiteLogEntry, project: Project) =
        append(DomainEventTypes.SITE_LOG_DELETED, SubjectRef.of(SubjectTypes.SITE_LOG, entry.id), project, siteLog(entry, project))

    suspend fun photoAdded(photo: SitePhoto, project: Project) =
        append(DomainEventTypes.SITE_PHOTO_ADDED, SubjectRef.of(SubjectTypes.SITE_PHOTO, photo.id), project, photo(photo, project), photoRefs(photo))

    suspend fun photoUpdated(photo: SitePhoto, project: Project) =
        append(DomainEventTypes.SITE_PHOTO_UPDATED, SubjectRef.of(SubjectTypes.SITE_PHOTO, photo.id), project, photo(photo, project), photoRefs(photo))

    suspend fun photoDeleted(photo: SitePhoto, project: Project) =
        append(DomainEventTypes.SITE_PHOTO_DELETED, SubjectRef.of(SubjectTypes.SITE_PHOTO, photo.id), project, photo(photo, project), photoRefs(photo))

    suspend fun issueCreated(issue: SiteIssue, project: Project) =
        append(DomainEventTypes.SITE_ISSUE_CREATED, SubjectRef.of(SubjectTypes.SITE_ISSUE, issue.id), project, issue(issue, project))

    /** [via] is [DecidedVia.SUPPLIER_LINK] when the assigned supplier moved it from their link. */
    suspend fun issueStatusChanged(issue: SiteIssue, from: IssueStatus, project: Project, via: DecidedVia = DecidedVia.TEAM) =
        append(
            DomainEventTypes.SITE_ISSUE_STATUS_CHANGED, SubjectRef.of(SubjectTypes.SITE_ISSUE, issue.id), project,
            issue(issue, project) { put("from", from.name); put("to", issue.status.name); put("via", via.name) },
            extra = listOfNotNull(issue.supplierId?.let { SubjectRef.of(SubjectTypes.SUPPLIER, it) }),
        )

    suspend fun issueUpdated(issue: SiteIssue, project: Project) =
        append(DomainEventTypes.SITE_ISSUE_UPDATED, SubjectRef.of(SubjectTypes.SITE_ISSUE, issue.id), project, issue(issue, project))

    suspend fun issueDeleted(issue: SiteIssue, project: Project) =
        append(DomainEventTypes.SITE_ISSUE_DELETED, SubjectRef.of(SubjectTypes.SITE_ISSUE, issue.id), project, issue(issue, project))

    /** A supplier's link to their issues: [action] is one of [ShareActions] (`on`, `rotated`, `off`). */
    suspend fun supplierLinkChanged(supplierId: ObjectId, supplierName: String, action: String) =
        log.append(
            tenantId, DomainEventTypes.SUPPLIER_LINK_CHANGED, SubjectRef.of(SubjectTypes.SUPPLIER, supplierId),
            buildJsonObject { put("name", supplierName); put("action", action) },
        )

    /** A supplier's link to their issues was sent by email to [to]. */
    suspend fun supplierLinkEmailed(supplierId: ObjectId, supplierName: String, to: String) =
        log.append(
            tenantId, DomainEventTypes.SUPPLIER_LINK_EMAILED, SubjectRef.of(SubjectTypes.SUPPLIER, supplierId),
            buildJsonObject { put("name", supplierName); put("to", to) },
        )

    /** A sent change's approval link was emailed to [to]. */
    suspend fun changeLinkEmailed(change: ChangeOrder, project: Project, to: String) =
        append(DomainEventTypes.CHANGE_ORDER_LINK_EMAILED, SubjectRef.of(SubjectTypes.CHANGE_ORDER, change.id), project, change(change, project) { put("to", to) })

    suspend fun changeCreated(change: ChangeOrder, project: Project) =
        append(DomainEventTypes.CHANGE_ORDER_CREATED, SubjectRef.of(SubjectTypes.CHANGE_ORDER, change.id), project, change(change, project))

    suspend fun changeUpdated(change: ChangeOrder, project: Project) =
        append(DomainEventTypes.CHANGE_ORDER_UPDATED, SubjectRef.of(SubjectTypes.CHANGE_ORDER, change.id), project, change(change, project))

    suspend fun changeDeleted(change: ChangeOrder, project: Project) =
        append(DomainEventTypes.CHANGE_ORDER_DELETED, SubjectRef.of(SubjectTypes.CHANGE_ORDER, change.id), project, change(change, project))

    suspend fun changeReopened(change: ChangeOrder, project: Project, from: ChangeOrderStatus) =
        append(
            DomainEventTypes.CHANGE_ORDER_REOPENED, SubjectRef.of(SubjectTypes.CHANGE_ORDER, change.id), project,
            change(change, project) { put("from", from.name) },
        )

    suspend fun changeSent(change: ChangeOrder, project: Project) =
        append(DomainEventTypes.CHANGE_ORDER_SENT, SubjectRef.of(SubjectTypes.CHANGE_ORDER, change.id), project, change(change, project))

    suspend fun changeDecided(change: ChangeOrder, project: Project, via: DecidedVia) =
        append(
            DomainEventTypes.CHANGE_ORDER_DECIDED, SubjectRef.of(SubjectTypes.CHANGE_ORDER, change.id), project,
            change(change, project) {
                put("to", change.status.name)
                put("via", via.name)
                change.decidedBy?.let { put("decidedBy", it) }
            },
        )

    suspend fun measurementApproved(measurement: Measurement, project: Project) =
        append(
            DomainEventTypes.MEASUREMENT_APPROVED, SubjectRef.of(SubjectTypes.MEASUREMENT, measurement.id), project,
            measurement(measurement, project) {
                put("via", (measurement.approvedVia ?: DecidedVia.TEAM).name)
                measurement.approvedBy?.let { put("decidedBy", it) }
            },
        )

    suspend fun measurementCreated(measurement: Measurement, project: Project) =
        append(DomainEventTypes.MEASUREMENT_CREATED, SubjectRef.of(SubjectTypes.MEASUREMENT, measurement.id), project, measurement(measurement, project))

    suspend fun measurementUpdated(measurement: Measurement, project: Project) =
        append(DomainEventTypes.MEASUREMENT_UPDATED, SubjectRef.of(SubjectTypes.MEASUREMENT, measurement.id), project, measurement(measurement, project))

    suspend fun measurementReopened(measurement: Measurement, project: Project) =
        append(DomainEventTypes.MEASUREMENT_REOPENED, SubjectRef.of(SubjectTypes.MEASUREMENT, measurement.id), project, measurement(measurement, project))

    /** A measurement's approval link was emailed to [to]. */
    suspend fun measurementLinkEmailed(measurement: Measurement, project: Project, to: String) =
        append(DomainEventTypes.MEASUREMENT_LINK_EMAILED, SubjectRef.of(SubjectTypes.MEASUREMENT, measurement.id), project, measurement(measurement, project) { put("to", to) })

    suspend fun measurementDeleted(measurement: Measurement, project: Project) =
        append(DomainEventTypes.MEASUREMENT_DELETED, SubjectRef.of(SubjectTypes.MEASUREMENT, measurement.id), project, measurement(measurement, project))

    suspend fun measurementSent(measurement: Measurement, project: Project) =
        append(DomainEventTypes.MEASUREMENT_SENT, SubjectRef.of(SubjectTypes.MEASUREMENT, measurement.id), project, measurement(measurement, project))

    /** The client said no from the link: who, and what they wrote. */
    suspend fun measurementDisputed(measurement: Measurement, project: Project) =
        append(
            DomainEventTypes.MEASUREMENT_DISPUTED, SubjectRef.of(SubjectTypes.MEASUREMENT, measurement.id), project,
            measurement(measurement, project) {
                put("via", DecidedVia.CLIENT_LINK.name)
                measurement.dispute?.let { put("decidedBy", it.name); put("note", it.note) }
            },
        )

    suspend fun reportPosted(report: ProjectReport, project: Project) =
        append(DomainEventTypes.REPORT_POSTED, SubjectRef.of(SubjectTypes.REPORT, report.id), project, report(report, project))

    suspend fun reportUpdated(report: ProjectReport, project: Project) =
        append(DomainEventTypes.REPORT_UPDATED, SubjectRef.of(SubjectTypes.REPORT, report.id), project, report(report, project))

    suspend fun reportDeleted(report: ProjectReport, project: Project) =
        append(DomainEventTypes.REPORT_DELETED, SubjectRef.of(SubjectTypes.REPORT, report.id), project, report(report, project))

    suspend fun measurementInvoiced(measurement: Measurement, project: Project, invoice: Invoice) =
        append(
            DomainEventTypes.MEASUREMENT_INVOICED, SubjectRef.of(SubjectTypes.MEASUREMENT, measurement.id), project,
            measurement(measurement, project) { put("invoiceId", invoice.id.toHexString()); put("invoiceNumber", invoice.number) },
            extra = listOf(SubjectRef.of(SubjectTypes.INVOICE, invoice.id)),
        )

    /** A supplier's document is no project's: it is in the supplier's history. */
    private suspend fun appendForSupplier(type: String, document: SupplierDocument, supplier: Supplier, payload: JsonObject) {
        log.append(tenantId, type, SubjectRef.of(SubjectTypes.SUPPLIER_DOCUMENT, document.id), payload, listOf(SubjectRef.of(SubjectTypes.SUPPLIER, supplier.id)))
    }

    private fun supplierDocument(document: SupplierDocument, supplier: Supplier, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("supplierId", supplier.id.toHexString())
        put("supplierNumber", supplier.number)
        put("supplierName", supplier.name)
        put("title", document.title)
        put("kind", document.kind.name)
        document.expiresOn?.let { put("expiresOn", it.toString()) }
        extra()
    }

    private suspend fun append(type: String, subject: SubjectRef, project: Project, payload: JsonObject, extra: List<SubjectRef> = emptyList()) {
        val related = listOfNotNull(
            SubjectRef.of(SubjectTypes.PROJECT, project.id),
            project.clientId?.let { SubjectRef.of(SubjectTypes.CLIENT, it) },
        ) + extra
        log.append(tenantId, type, subject, payload, related)
    }

    private fun siteLog(entry: SiteLogEntry, project: Project) = buildJsonObject {
        projectFacts(project)
        put("day", entry.day.toString())
        entry.workers?.let { put("workers", it) }
        put("shared", entry.shared)
        put("phasesMoved", entry.progress.size)
    }

    private fun photo(photo: SitePhoto, project: Project) = buildJsonObject {
        projectFacts(project)
        put("day", photo.day.toString())
        photo.caption?.let { put("caption", it) }
        put("shared", photo.shared)
    }

    /** A photo of a diary day or an issue is in that record's history too. */
    private fun photoRefs(photo: SitePhoto) = listOfNotNull(
        photo.logId?.let { SubjectRef.of(SubjectTypes.SITE_LOG, it) },
        photo.issueId?.let { SubjectRef.of(SubjectTypes.SITE_ISSUE, it) },
    )

    private fun report(report: ProjectReport, project: Project) = buildJsonObject {
        projectFacts(project)
        put("from", report.from.toString())
        put("to", report.to.toString())
    }

    private fun project(project: Project, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        projectFacts(project)
        put("number", project.number)
        put("name", project.name)
        put("status", project.status.name)
        put("contractCents", project.contractCents)
        extra()
    }

    private fun issue(issue: SiteIssue, project: Project, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        projectFacts(project)
        put("number", issue.number)
        put("title", issue.title)
        put("kind", issue.kind.name)
        put("priority", issue.priority.name)
        put("status", issue.status.name)
        issue.dueDate?.let { put("dueDate", it.toString()) }
        if (issue.critical) put("critical", true)
        extra()
    }

    private fun change(change: ChangeOrder, project: Project, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        projectFacts(project)
        put("number", change.number)
        put("title", change.title)
        put("kind", change.kind.name)
        put("totalCents", change.signedCents)
        put("daysImpact", change.daysImpact)
        put("status", change.status.name)
        extra()
    }

    private fun measurement(measurement: Measurement, project: Project, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        projectFacts(project)
        put("number", measurement.number)
        put("periodEnd", measurement.periodEnd.toString())
        put("netCents", measurement.netCents)
        put("retentionCents", measurement.retentionCents)
        put("status", measurement.status.name)
        extra()
    }

    private fun task(task: ProjectTask, project: Project, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        projectFacts(project)
        put("number", task.number)
        put("title", task.title)
        put("priority", task.priority.name)
        put("status", task.status.name)
        task.dueDate?.let { put("dueDate", it.toString()) }
        extra()
    }

    /** A task is in its owner's history and in the history of the meeting it came out of. */
    private fun taskRefs(task: ProjectTask) = listOfNotNull(
        task.ownerId?.let { SubjectRef.of(SubjectTypes.EMPLOYEE, it) },
        task.meetingId?.let { SubjectRef.of(SubjectTypes.MEETING, it) },
    )

    private fun purchasePackage(pack: PurchasePackage, project: Project, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        projectFacts(project)
        put("number", pack.number)
        put("name", pack.name)
        put("kind", pack.kind.name)
        put("items", pack.items.size)
        put("budgetCents", pack.budgetCents)
        pack.needBy?.let { put("needBy", it.toString()) }
        extra()
    }

    private fun purchaseOrder(order: PurchaseOrder, pack: PurchasePackage, project: Project, supplier: Supplier, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        projectFacts(project)
        put("number", order.number)
        put("packageNumber", pack.number)
        put("packageName", pack.name)
        put("supplierId", supplier.id.toHexString())
        put("supplierName", supplier.name)
        put("totalCents", order.totalCents)
        put("deliveredCents", order.deliveredCents)
        put("invoicedCents", order.invoicedCents)
        put("state", ProcurementRules.state(order))
        order.expectedOn?.let { put("expectedOn", it.toString()) }
        extra()
    }

    /** An order is in its supplier's history and its package's. */
    private fun orderRefs(order: PurchaseOrder, pack: PurchasePackage, supplier: Supplier) =
        listOf(SubjectRef.of(SubjectTypes.SUPPLIER, supplier.id), SubjectRef.of(SubjectTypes.PURCHASE_PACKAGE, pack.id))

    private fun qualityCheck(check: QualityCheck, project: Project, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        projectFacts(project)
        put("number", check.number)
        put("title", check.title)
        put("kind", check.kind.name)
        put("status", check.status.name)
        put("day", check.date.toString())
        check.location?.let { put("location", it) }
        put("items", check.items.size)
        put("conform", check.count(CheckResult.CONFORM))
        put("nonConform", check.count(CheckResult.NON_CONFORM))
        extra()
    }

    /** A check is in its inspector's history. */
    private fun qualityRefs(check: QualityCheck) = listOfNotNull(check.inspectorId?.let { SubjectRef.of(SubjectTypes.EMPLOYEE, it) })

    private fun meeting(meeting: Meeting, project: Project) = buildJsonObject {
        projectFacts(project)
        put("number", meeting.number)
        put("title", meeting.title)
        put("day", meeting.date.toString())
        put("attendees", meeting.attendees.size)
        put("decisions", meeting.decisions.size)
    }

    private fun JsonObjectBuilder.projectFacts(project: Project) {
        put("projectId", project.id.toHexString())
        put("projectNumber", project.number)
        put("projectName", project.name)
        project.clientId?.let { put("clientId", it.toHexString()) }
    }
}

private const val MAX_LISTED = 10

/** What happened to a link a record gives someone outside the company. */
object ShareActions {
    const val ON = "on"
    const val OFF = "off"
    const val ROTATED = "rotated"
    const val BUDGET_SHOWN = "budget_shown"
    const val BUDGET_HIDDEN = "budget_hidden"
}
