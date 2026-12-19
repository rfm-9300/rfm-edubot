package com.rfm.edubot.events

import com.rfm.edubot.dashboard.DashboardModules
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonObject
import org.bson.types.ObjectId

enum class ActorType { USER, OPERATOR, BOT, AGENT, SYSTEM, CLIENT, SUPPLIER }

/**
 * Who caused a change: a dashboard user, a backoffice operator, the customer-facing bot, an agent run, the system,
 * the company's client through a link the company sent them (a change order, a measurement), or a supplier through
 * theirs (the issues assigned to them), by the name they typed. [via] says how a user acted when it wasn't by their own
 * hand: `assistant` when the dashboard's AI assistant did it for them.
 */
data class Actor(
    val type: ActorType,
    val id: String? = null,
    val name: String? = null,
    val runId: String? = null,
    val via: String? = null,
) {
    companion object {
        val SYSTEM = Actor(ActorType.SYSTEM)
        fun bot(channel: String) = Actor(ActorType.BOT, id = channel.lowercase())
        fun agent(agentId: ObjectId, runId: ObjectId, name: String?) = Actor(ActorType.AGENT, agentId.toHexString(), name, runId.toHexString())

        /** [via] for the dashboard's AI assistant acting for the user. */
        const val VIA_ASSISTANT = "assistant"
    }
}

/** The record an event is about. [id] is an ObjectId hex for CRM rows and stored emails, or a provider id (Instagram comment). */
data class SubjectRef(val type: String, val id: String) {
    companion object {
        fun of(type: String, id: ObjectId) = SubjectRef(type, id.toHexString())
    }
}

data class DomainEvent(
    val id: ObjectId = ObjectId(),
    val tenantId: ObjectId,
    val type: String,
    val subject: SubjectRef,
    val related: List<SubjectRef> = emptyList(),
    val payload: JsonObject = JsonObject(emptyMap()),
    val actor: Actor = Actor.SYSTEM,
    /** How many agent runs led to this change; agents stop reacting past [DomainEventTypes.MAX_DEPTH]. */
    val depth: Int = 0,
    val occurredAt: Instant,
)

object SubjectTypes {
    const val CLIENT = "client"
    const val QUOTE = "quote"
    const val INVOICE = "invoice"
    const val PAYMENT = "payment"
    const val SERVICE = "service"
    const val BOOKING = "booking"
    const val CONTACT = "contact"
    const val CONVERSATION = "conversation"
    const val MESSAGE = "message"
    const val INSTAGRAM_COMMENT = "instagram_comment"
    const val EMAIL = "email"
    const val SUPPLIER = "supplier"
    const val EMPLOYEE = "employee"
    const val PROJECT = "project"
    const val SITE_LOG = "site_log"
    const val SITE_ISSUE = "site_issue"
    const val CHANGE_ORDER = "change_order"
    const val MEASUREMENT = "measurement"
    /** Something a person owes a project: its tasks, from the team or from a decision in a meeting. */
    const val PROJECT_TASK = "project_task"
    /** The minutes of a meeting about a project. */
    const val MEETING = "meeting"
    /** An inspection of a project's work: points with results, photos and the issues raised for what was not conform. */
    const val QUALITY_CHECK = "quality_check"
    /** A paper a supplier gave the company (insurance, licence, certificate) and the day it ends. */
    const val SUPPLIER_DOCUMENT = "supplier_document"
    /** A group of things a project buys together: its lines, the suppliers asked for a price, and who won each line. */
    const val PURCHASE_PACKAGE = "purchase_package"
    /** What a project asked a supplier to deliver, with its deliveries and the invoices set against it. */
    const val PURCHASE_ORDER = "purchase_order"
    const val SITE_PHOTO = "site_photo"
    /** A client update the team posted on a project's page. */
    const val REPORT = "report"
    const val CATALOG_ITEM = "catalog_item"
    const val NONE = "none"

    /** Records an agent can run on by hand from their drawer. */
    val runnable = listOf(CLIENT, QUOTE, INVOICE, PAYMENT, BOOKING, CONVERSATION)
}

/** An event type and what a tenant needs for it to happen at all. */
data class EventTypeSpec(val type: String, val subjectType: String, val module: String?, val integration: String? = null)

object DomainEventTypes {
    const val CLIENT_CREATED = "client.created"
    const val CLIENT_UPDATED = "client.updated"
    const val CLIENT_ARCHIVED = "client.archived"
    const val CLIENT_RESTORED = "client.restored"
    const val QUOTE_CREATED = "quote.created"
    const val QUOTE_UPDATED = "quote.updated"
    const val QUOTE_STATUS_CHANGED = "quote.status_changed"
    const val INVOICE_CREATED = "invoice.created"
    const val INVOICE_PAID = "invoice.paid"
    const val PAYMENT_CREATED = "payment.created"
    const val PAYMENT_PAID = "payment.paid"
    const val SERVICE_CREATED = "service.created"
    const val SERVICE_INVOICED = "service.invoiced"
    const val BOOKING_CREATED = "booking.created"
    const val BOOKING_RESCHEDULED = "booking.rescheduled"
    const val BOOKING_STATUS_CHANGED = "booking.status_changed"
    const val CONTACT_CREATED = "contact.created"
    const val MESSAGE_RECEIVED = "message.received"
    const val CONVERSATION_HANDOFF = "conversation.handoff"
    const val INSTAGRAM_COMMENT_RECEIVED = "instagram.comment.received"
    const val EMAIL_RECEIVED = "email.received"
    const val EMAIL_SENT = "email.sent"
    const val PROJECT_CREATED = "project.created"
    const val PROJECT_STATUS_CHANGED = "project.status_changed"
    /** Health is computed, not written: an hourly watch appends these the first time it sees a project turn at risk or delayed. */
    const val PROJECT_AT_RISK = "project.at_risk"
    const val PROJECT_DELAYED = "project.delayed"
    /** The plan's critical path slipped more than two working days past its baseline: the hourly schedule watch appends it. */
    const val PROJECT_CRITICAL_DELAYED = "project.critical_delayed"
    const val TASK_CREATED = "task.created"
    const val TASK_UPDATED = "task.updated"
    const val TASK_COMPLETED = "task.completed"
    const val TASK_REOPENED = "task.reopened"
    const val TASK_DELETED = "task.deleted"
    /** An open task is past its day: the hourly task watch appends it the first time it sees it. */
    const val TASK_OVERDUE = "task.overdue"
    /** An open task is two working days past its day: the direction is told. */
    const val TASK_ESCALATED = "task.escalated"
    const val SUPPLIER_DOCUMENT_ADDED = "supplier_document.added"
    const val SUPPLIER_DOCUMENT_UPDATED = "supplier_document.updated"
    const val SUPPLIER_DOCUMENT_DELETED = "supplier_document.deleted"
    /** A supplier's document ends in 60, 30 or 15 days (`days`, `window`): the daily watch appends it the first time it sees it that close. */
    const val SUPPLIER_DOCUMENT_EXPIRING = "supplier_document.expiring"
    /** A supplier's document ended the day before or earlier (`days` ago): the daily watch appends it once. */
    const val SUPPLIER_DOCUMENT_EXPIRED = "supplier_document.expired"
    const val PURCHASE_PACKAGE_CREATED = "purchase_package.created"
    const val PURCHASE_PACKAGE_UPDATED = "purchase_package.updated"
    const val PURCHASE_PACKAGE_DELETED = "purchase_package.deleted"
    /** Suppliers were asked for a price on a package (`suppliers`: how many). */
    const val PURCHASE_PACKAGE_CONSULTED = "purchase_package.consulted"
    /** A supplier's offer for a package came in, typed by the team or sent from the supplier's link. */
    const val PURCHASE_PACKAGE_OFFER_RECEIVED = "purchase_package.offer_received"
    /** A supplier will not bid on a package, said by the team for them or by the supplier from their link (`via`). */
    const val PURCHASE_PACKAGE_OFFER_DECLINED = "purchase_package.offer_declined"
    /** An award above the company's approval limit waits for an admin. */
    const val PURCHASE_PACKAGE_AWARD_PROPOSED = "purchase_package.award_proposed"
    /** A package was awarded, by an admin's approval or because nobody's approval was needed; its orders are issued. */
    const val PURCHASE_PACKAGE_AWARDED = "purchase_package.awarded"
    const val PURCHASE_PACKAGE_AWARD_REJECTED = "purchase_package.award_rejected"
    /** A package that supplies a plan activity is less than ten days from the day its award is due and has no approved award; told once per due day. */
    const val PURCHASE_PACKAGE_DEADLINE_NEAR = "purchase_package.deadline_near"
    /** The day a package's award was due has passed, or the work it supplies began, with no approved award. */
    const val PURCHASE_PACKAGE_DEADLINE_PASSED = "purchase_package.deadline_passed"
    /** An order was issued to a supplier. */
    const val PURCHASE_ORDER_ISSUED = "purchase_order.issued"
    const val PURCHASE_ORDER_UPDATED = "purchase_order.updated"
    const val PURCHASE_ORDER_DELIVERY_RECORDED = "purchase_order.delivery_recorded"
    /** The last of an order's goods arrived. */
    const val PURCHASE_ORDER_DELIVERED = "purchase_order.delivered"
    /** An open order is still not delivered in full the day after its expected day; told once per expected day by the hourly watch. */
    const val PURCHASE_ORDER_LATE = "purchase_order.late"
    const val PURCHASE_ORDER_INVOICE_ADDED = "purchase_order.invoice_added"
    const val PURCHASE_ORDER_CLOSED = "purchase_order.closed"
    const val PURCHASE_ORDER_CANCELLED = "purchase_order.cancelled"
    const val QUALITY_CHECK_CREATED = "quality_check.created"
    const val QUALITY_CHECK_UPDATED = "quality_check.updated"
    /** A check was signed off: every point answered, each non-conformity followed up, each photo asked for taken. */
    const val QUALITY_CHECK_SIGNED_OFF = "quality_check.signed_off"
    /** A signed-off check was corrected, with the reason (`changed` points, `reason`, `correctedBy`). */
    const val QUALITY_CHECK_CORRECTED = "quality_check.corrected"
    const val QUALITY_CHECK_DELETED = "quality_check.deleted"
    const val MEETING_RECORDED = "meeting.recorded"
    const val MEETING_UPDATED = "meeting.updated"
    const val MEETING_DELETED = "meeting.deleted"
    const val SITE_LOG_CREATED = "site_log.created"
    const val SITE_ISSUE_CREATED = "site_issue.created"
    const val SITE_ISSUE_STATUS_CHANGED = "site_issue.status_changed"
    const val CHANGE_ORDER_SENT = "change_order.sent"
    /** Approved or rejected (`to`), by the team or by the client from the change's link (`via`). */
    const val CHANGE_ORDER_DECIDED = "change_order.decided"
    const val MEASUREMENT_APPROVED = "measurement.approved"
    const val MEASUREMENT_INVOICED = "measurement.invoiced"
    /** A measurement went to its client's link to approve. */
    const val MEASUREMENT_SENT = "measurement.sent"
    /** The client disputed a measurement from its link, with a note; approving it is `measurement.approved` (`via`). */
    const val MEASUREMENT_DISPUTED = "measurement.disputed"

    // History only: no agent listens for these (no spec), so the dispatcher never claims them. They are the
    // activity log's record of who changed, cancelled or deleted what.
    const val CLIENT_DELETED = "client.deleted"
    const val QUOTE_DELETED = "quote.deleted"
    const val INVOICE_CANCELLED = "invoice.cancelled"
    const val INVOICE_DELETED = "invoice.deleted"
    const val INVOICE_INSTALLMENTS_CHANGED = "invoice.installments_changed"
    const val INVOICE_INSTALLMENT_PAID = "invoice.installment_paid"
    const val INVOICE_TAX_CODE_SET = "invoice.tax_code_set"
    const val SERVICE_UPDATED = "service.updated"
    const val SERVICE_DELETED = "service.deleted"
    const val PAYMENT_UPDATED = "payment.updated"
    const val PAYMENT_CANCELLED = "payment.cancelled"
    const val PAYMENT_DELETED = "payment.deleted"
    const val SUPPLIER_CREATED = "supplier.created"
    const val SUPPLIER_UPDATED = "supplier.updated"
    const val SUPPLIER_ARCHIVED = "supplier.archived"
    const val SUPPLIER_RESTORED = "supplier.restored"
    const val SUPPLIER_DELETED = "supplier.deleted"
    /** A supplier's link to the issues assigned to them was turned on, renewed or turned off (`action`). */
    const val SUPPLIER_LINK_CHANGED = "supplier.link_changed"
    const val EMPLOYEE_CREATED = "employee.created"
    const val EMPLOYEE_UPDATED = "employee.updated"
    const val EMPLOYEE_ARCHIVED = "employee.archived"
    const val EMPLOYEE_RESTORED = "employee.restored"
    const val EMPLOYEE_DELETED = "employee.deleted"
    const val CATALOG_ITEM_CREATED = "catalog_item.created"
    const val CATALOG_ITEM_UPDATED = "catalog_item.updated"
    const val CATALOG_ITEM_DELETED = "catalog_item.deleted"
    const val PROJECT_UPDATED = "project.updated"
    const val PROJECT_DELETED = "project.deleted"
    /** The phases were rewritten, or one phase's progress was set (`phase`, `toPct`). */
    const val PROJECT_PHASES_CHANGED = "project.phases_changed"
    /** The plan's activities, progress or calendar changed (`action` says which). */
    const val PROJECT_SCHEDULE_CHANGED = "project.schedule_changed"
    const val PROJECT_BASELINE_SET = "project.baseline_set"
    const val PROJECT_SCHEDULE_IMPORTED = "project.schedule_imported"
    /** The client's page was turned on or off, its link renewed, or its budget shown or hidden (`action`). */
    const val PROJECT_SHARE_CHANGED = "project.share_changed"
    const val PROJECT_RETENTION_INVOICED = "project.retention_invoiced"
    /** A joint snag list's page for the client was turned on or off, or its link renewed (`action`, with the list's `number` and `title`). */
    const val PROJECT_SNAGS_SHARE_CHANGED = "project.snags_share_changed"
    /** A handover was signed on the screen (`handoverNumber`, `kind`, whether critical items were left open on an administrator's say-so, and how many `pendingItems` were agreed). */
    const val PROJECT_HANDOVER_SIGNED = "project.handover_signed"
    const val SITE_LOG_UPDATED = "site_log.updated"
    const val SITE_LOG_DELETED = "site_log.deleted"
    const val SITE_PHOTO_ADDED = "site_photo.added"
    const val SITE_PHOTO_UPDATED = "site_photo.updated"
    const val SITE_PHOTO_DELETED = "site_photo.deleted"
    const val SITE_ISSUE_UPDATED = "site_issue.updated"
    const val SITE_ISSUE_DELETED = "site_issue.deleted"
    const val CHANGE_ORDER_CREATED = "change_order.created"
    const val CHANGE_ORDER_UPDATED = "change_order.updated"
    const val CHANGE_ORDER_DELETED = "change_order.deleted"
    /** Taken back to draft, from sent or decided. */
    const val CHANGE_ORDER_REOPENED = "change_order.reopened"
    const val MEASUREMENT_CREATED = "measurement.created"
    const val MEASUREMENT_UPDATED = "measurement.updated"
    const val MEASUREMENT_REOPENED = "measurement.reopened"
    const val MEASUREMENT_DELETED = "measurement.deleted"
    /** A link for someone outside the company was sent by email (`to`): a change's, a measurement's, the client's project page, a supplier's issues. */
    const val CHANGE_ORDER_LINK_EMAILED = "change_order.link_emailed"
    const val MEASUREMENT_LINK_EMAILED = "measurement.link_emailed"
    const val PROJECT_LINK_EMAILED = "project.link_emailed"
    const val SUPPLIER_LINK_EMAILED = "supplier.link_emailed"
    const val REPORT_POSTED = "report.posted"
    const val REPORT_UPDATED = "report.updated"
    const val REPORT_DELETED = "report.deleted"

    /** Agents react to events at most this many agent steps deep, so two agents can't feed each other forever. */
    const val MAX_DEPTH = 3

    /** Frequent events stored only while some active agent of that company listens for them. */
    val onDemand = setOf(MESSAGE_RECEIVED)

    val specs: List<EventTypeSpec> = listOf(
        EventTypeSpec(CLIENT_CREATED, SubjectTypes.CLIENT, DashboardModules.CLIENTS),
        EventTypeSpec(CLIENT_UPDATED, SubjectTypes.CLIENT, DashboardModules.CLIENTS),
        EventTypeSpec(CLIENT_ARCHIVED, SubjectTypes.CLIENT, DashboardModules.CLIENTS),
        EventTypeSpec(CLIENT_RESTORED, SubjectTypes.CLIENT, DashboardModules.CLIENTS),
        EventTypeSpec(QUOTE_CREATED, SubjectTypes.QUOTE, DashboardModules.QUOTES),
        EventTypeSpec(QUOTE_UPDATED, SubjectTypes.QUOTE, DashboardModules.QUOTES),
        EventTypeSpec(QUOTE_STATUS_CHANGED, SubjectTypes.QUOTE, DashboardModules.QUOTES),
        EventTypeSpec(INVOICE_CREATED, SubjectTypes.INVOICE, DashboardModules.INVOICES),
        EventTypeSpec(INVOICE_PAID, SubjectTypes.INVOICE, DashboardModules.INVOICES),
        EventTypeSpec(PAYMENT_CREATED, SubjectTypes.PAYMENT, DashboardModules.PAYMENTS),
        EventTypeSpec(PAYMENT_PAID, SubjectTypes.PAYMENT, DashboardModules.PAYMENTS),
        EventTypeSpec(SERVICE_CREATED, SubjectTypes.SERVICE, DashboardModules.SERVICES),
        EventTypeSpec(SERVICE_INVOICED, SubjectTypes.SERVICE, DashboardModules.SERVICES),
        EventTypeSpec(BOOKING_CREATED, SubjectTypes.BOOKING, DashboardModules.BOOKINGS),
        EventTypeSpec(BOOKING_RESCHEDULED, SubjectTypes.BOOKING, DashboardModules.BOOKINGS),
        EventTypeSpec(BOOKING_STATUS_CHANGED, SubjectTypes.BOOKING, DashboardModules.BOOKINGS),
        EventTypeSpec(CONTACT_CREATED, SubjectTypes.CONTACT, DashboardModules.CONVERSATIONS),
        EventTypeSpec(MESSAGE_RECEIVED, SubjectTypes.CONVERSATION, DashboardModules.CONVERSATIONS),
        EventTypeSpec(CONVERSATION_HANDOFF, SubjectTypes.CONVERSATION, DashboardModules.CONVERSATIONS),
        EventTypeSpec(INSTAGRAM_COMMENT_RECEIVED, SubjectTypes.INSTAGRAM_COMMENT, DashboardModules.INSTAGRAM),
        EventTypeSpec(EMAIL_RECEIVED, SubjectTypes.EMAIL, null, integration = "gmail_inbox"),
        EventTypeSpec(EMAIL_SENT, SubjectTypes.EMAIL, null, integration = "gmail"),
        EventTypeSpec(PROJECT_CREATED, SubjectTypes.PROJECT, DashboardModules.PROJECTS),
        EventTypeSpec(PROJECT_STATUS_CHANGED, SubjectTypes.PROJECT, DashboardModules.PROJECTS),
        EventTypeSpec(PROJECT_AT_RISK, SubjectTypes.PROJECT, DashboardModules.PROJECTS),
        EventTypeSpec(PROJECT_DELAYED, SubjectTypes.PROJECT, DashboardModules.PROJECTS),
        EventTypeSpec(PROJECT_CRITICAL_DELAYED, SubjectTypes.PROJECT, DashboardModules.PROJECTS),
        EventTypeSpec(TASK_CREATED, SubjectTypes.PROJECT_TASK, DashboardModules.PROJECTS),
        EventTypeSpec(TASK_COMPLETED, SubjectTypes.PROJECT_TASK, DashboardModules.PROJECTS),
        EventTypeSpec(TASK_OVERDUE, SubjectTypes.PROJECT_TASK, DashboardModules.PROJECTS),
        EventTypeSpec(TASK_ESCALATED, SubjectTypes.PROJECT_TASK, DashboardModules.PROJECTS),
        EventTypeSpec(QUALITY_CHECK_SIGNED_OFF, SubjectTypes.QUALITY_CHECK, DashboardModules.PROJECTS),
        EventTypeSpec(QUALITY_CHECK_CORRECTED, SubjectTypes.QUALITY_CHECK, DashboardModules.PROJECTS),
        EventTypeSpec(PURCHASE_PACKAGE_AWARD_PROPOSED, SubjectTypes.PURCHASE_PACKAGE, DashboardModules.PROJECTS),
        EventTypeSpec(PURCHASE_PACKAGE_DEADLINE_NEAR, SubjectTypes.PURCHASE_PACKAGE, DashboardModules.PROJECTS),
        EventTypeSpec(PURCHASE_PACKAGE_DEADLINE_PASSED, SubjectTypes.PURCHASE_PACKAGE, DashboardModules.PROJECTS),
        EventTypeSpec(PURCHASE_ORDER_ISSUED, SubjectTypes.PURCHASE_ORDER, DashboardModules.PROJECTS),
        EventTypeSpec(PURCHASE_ORDER_DELIVERED, SubjectTypes.PURCHASE_ORDER, DashboardModules.PROJECTS),
        EventTypeSpec(PURCHASE_ORDER_LATE, SubjectTypes.PURCHASE_ORDER, DashboardModules.PROJECTS),
        EventTypeSpec(SUPPLIER_DOCUMENT_EXPIRING, SubjectTypes.SUPPLIER_DOCUMENT, DashboardModules.SUPPLIERS),
        EventTypeSpec(SUPPLIER_DOCUMENT_EXPIRED, SubjectTypes.SUPPLIER_DOCUMENT, DashboardModules.SUPPLIERS),
        EventTypeSpec(SITE_LOG_CREATED, SubjectTypes.SITE_LOG, DashboardModules.SITE_DIARY),
        EventTypeSpec(SITE_ISSUE_CREATED, SubjectTypes.SITE_ISSUE, DashboardModules.SITE_ISSUES),
        EventTypeSpec(SITE_ISSUE_STATUS_CHANGED, SubjectTypes.SITE_ISSUE, DashboardModules.SITE_ISSUES),
        EventTypeSpec(CHANGE_ORDER_SENT, SubjectTypes.CHANGE_ORDER, DashboardModules.CHANGE_ORDERS),
        EventTypeSpec(CHANGE_ORDER_DECIDED, SubjectTypes.CHANGE_ORDER, DashboardModules.CHANGE_ORDERS),
        EventTypeSpec(MEASUREMENT_APPROVED, SubjectTypes.MEASUREMENT, DashboardModules.MEASUREMENTS),
        EventTypeSpec(MEASUREMENT_INVOICED, SubjectTypes.MEASUREMENT, DashboardModules.MEASUREMENTS),
        EventTypeSpec(MEASUREMENT_SENT, SubjectTypes.MEASUREMENT, DashboardModules.MEASUREMENTS),
        EventTypeSpec(MEASUREMENT_DISPUTED, SubjectTypes.MEASUREMENT, DashboardModules.MEASUREMENTS),
    )

    private val byType = specs.associateBy { it.type }

    fun spec(type: String): EventTypeSpec? = byType[type]

    /** Whether agents can react to [type]: only spec'd types are offered to them, so only those are dispatched. */
    fun dispatched(type: String): Boolean = type in byType

    /** What a customer sent in, not something someone did: the activity log leaves these out. */
    val inbound = setOf(MESSAGE_RECEIVED, EMAIL_RECEIVED, INSTAGRAM_COMMENT_RECEIVED)
}
