package com.rfm.edubot.notifications

import com.mongodb.client.model.Filters
import com.mongodb.client.model.Updates
import com.rfm.edubot.events.SubjectRef
import com.rfm.edubot.persistence.MongoModule
import com.rfm.edubot.shared.SystemClock
import kotlinx.coroutines.flow.toList
import kotlinx.datetime.Instant
import org.bson.Document
import org.bson.conversions.Bson
import org.bson.types.ObjectId
import java.util.Date

/** Who sees a notification: one dashboard user, the company's admins, or everyone in the company. */
enum class NotificationAudience { USER, ADMINS, ALL }

/**
 * An in-app notice for dashboard users. The dashboard writes the sentence from [kind] and [params] in the
 * reader's language; [body] only carries text a person or an agent wrote (a team.notify message).
 */
data class Notification(
    val id: ObjectId = ObjectId(),
    val tenantId: ObjectId,
    val audience: NotificationAudience,
    val userId: String? = null,
    val kind: String,
    val params: Map<String, String> = emptyMap(),
    val body: String? = null,
    /** Dashboard view to open, e.g. `agents` or `invoices`. */
    val link: String? = null,
    val subject: SubjectRef? = null,
    /** The item to open inside [link]: `approval:ID`, `run:ID`, `task:ID`, `agent:ID` or `inbox`. */
    val ref: String? = null,
    val readBy: List<String> = emptyList(),
    val createdAt: Instant,
)

object NotificationKinds {
    const val AGENT_APPROVAL = "agent_approval"
    const val AGENT_FAILED = "agent_failed"
    const val AGENT_PAUSED = "agent_paused"
    const val AGENT_TASK = "agent_task"
    const val AGENT_NOTICE = "agent_notice"
    const val INTEGRATION_RECONNECT = "integration_reconnect"
    /** An employee registered a service; its `ref` is `submission:ID`. */
    const val SERVICE_SUBMITTED = "service_submitted"
    /** An employee set up a phone for the time clock (replacing any other); its `ref` is `employee:ID`. */
    const val TIME_DEVICE_ENROLLED = "time_device_enrolled"
    /** An employee forgot to clock out and said when they finished; its `ref` is `shift:ID`. */
    const val TIME_MISSED_CLOCK_OUT = "time_missed_clock_out"
    /** Nobody clocked in for a planned shift; its `ref` is `planned:ID`. */
    const val TIME_NO_SHOW = "time_no_show"
    /** The bot handed a conversation to the team; its subject is the conversation. */
    const val CONVERSATION_HANDOFF = "conversation_handoff"
    /** A chat flow finished asking a customer its questions and passes the answers on; its subject is the conversation. */
    const val CHATBOT_ANSWERS = "chatbot_answers"
    /** A client approved or rejected a change order from its link; its subject is the change. */
    const val CHANGE_ORDER_DECIDED = "change_order_decided"
    /** A client approved or disputed a measurement from its link (`decision`); its subject is the measurement. */
    const val MEASUREMENT_DECIDED = "measurement_decided"
    /** A supplier started or fixed an issue from their link (`to`); its subject is the issue. */
    const val SITE_ISSUE_SUPPLIER = "site_issue_supplier"
    /** A client accepted or reopened an item of a joint snag list from its page (`decision`: `ACCEPTED` or `REOPENED`); its subject is the issue. */
    const val SITE_ISSUE_CLIENT = "site_issue_client"
    /** A project task is two working days past its day and the direction is told; its subject is the task. */
    const val TASK_ESCALATED = "task_escalated"
    /** A supplier's document ends in `days` days (`window` is the line crossed: 60, 30 or 15); its subject is the document. */
    const val SUPPLIER_DOCUMENT_EXPIRING = "supplier_document_expiring"
    /** A supplier's document ended `days` days ago; its subject is the document. */
    const val SUPPLIER_DOCUMENT_EXPIRED = "supplier_document_expired"
    /** An award above the company's approval limit waits for an admin; its subject is the package. */
    const val PROCUREMENT_APPROVAL_NEEDED = "procurement_approval_needed"
    /** A supplier sent an offer from their link (`totalCents`, `complete`); its subject is the package. */
    const val PROCUREMENT_OFFER_RECEIVED = "procurement_offer_received"
    /** A supplier said from their link that they will not bid; its subject is the package. */
    const val PROCUREMENT_OFFER_DECLINED = "procurement_offer_declined"
    /** An open order is still not delivered `days` days after the day it was expected; its subject is the order. */
    const val PROCUREMENT_ORDER_LATE = "procurement_order_late"
    /** A package that supplies a plan activity is `days` days from the day its award is due, with no award approved; its subject is the package. */
    const val PROCUREMENT_DEADLINE_NEAR = "procurement_deadline_near"
    /** The day a package's award was due has passed (`days` ago), or the work began without one; its subject is the package. */
    const val PROCUREMENT_DEADLINE_PASSED = "procurement_deadline_passed"
}

class NotificationRepository(mongo: MongoModule, private val clock: () -> Instant = SystemClock::now) {
    private val collection = mongo.database.getCollection<Document>(COLLECTION)

    suspend fun insert(notification: Notification): Notification {
        collection.insertOne(notification.toDocument())
        return notification
    }

    suspend fun notify(
        tenantId: ObjectId,
        kind: String,
        audience: NotificationAudience = NotificationAudience.ADMINS,
        userId: String? = null,
        params: Map<String, String> = emptyMap(),
        body: String? = null,
        link: String? = null,
        subject: SubjectRef? = null,
        ref: String? = null,
    ): Notification = insert(
        Notification(
            tenantId = tenantId,
            audience = audience,
            userId = userId,
            kind = kind,
            params = params,
            body = body?.take(MAX_BODY),
            link = link,
            subject = subject,
            ref = ref,
            createdAt = clock(),
        ),
    )

    suspend fun listFor(tenantId: ObjectId, reader: String, isAdmin: Boolean, limit: Int = 50): List<Notification> =
        collection.find(visibleTo(tenantId, reader, isAdmin)).sort(Document("createdAt", -1)).limit(limit.coerceIn(1, 200)).toList().map { it.toNotification() }

    suspend fun unreadCount(tenantId: ObjectId, reader: String, isAdmin: Boolean): Long =
        collection.countDocuments(Filters.and(visibleTo(tenantId, reader, isAdmin), Filters.ne("readBy", reader)))

    suspend fun markRead(tenantId: ObjectId, id: ObjectId, reader: String, isAdmin: Boolean): Boolean =
        collection.updateOne(
            Filters.and(visibleTo(tenantId, reader, isAdmin), Filters.eq("_id", id)),
            Updates.addToSet("readBy", reader),
        ).matchedCount > 0

    suspend fun markAllRead(tenantId: ObjectId, reader: String, isAdmin: Boolean): Long =
        collection.updateMany(
            Filters.and(visibleTo(tenantId, reader, isAdmin), Filters.ne("readBy", reader)),
            Updates.addToSet("readBy", reader),
        ).modifiedCount

    private fun visibleTo(tenantId: ObjectId, reader: String, isAdmin: Boolean): Bson {
        val audiences = mutableListOf<Bson>(
            Filters.eq("audience", NotificationAudience.ALL.name),
            Filters.and(Filters.eq("audience", NotificationAudience.USER.name), Filters.eq("userId", reader)),
        )
        if (isAdmin) audiences += Filters.eq("audience", NotificationAudience.ADMINS.name)
        return Filters.and(Filters.eq("tenantId", tenantId), Filters.or(audiences))
    }

    private fun Notification.toDocument() = Document("_id", id)
        .append("tenantId", tenantId)
        .append("audience", audience.name)
        .append("userId", userId)
        .append("kind", kind)
        .append("params", Document(params))
        .append("body", body)
        .append("link", link)
        .append("subject", subject?.let { Document("type", it.type).append("id", it.id) })
        .append("ref", ref)
        .append("readBy", readBy)
        .append("createdAt", Date(createdAt.toEpochMilliseconds()))

    private fun Document.toNotification() = Notification(
        id = getObjectId("_id"),
        tenantId = getObjectId("tenantId"),
        audience = runCatching { NotificationAudience.valueOf(getString("audience")) }.getOrDefault(NotificationAudience.ADMINS),
        userId = getString("userId"),
        kind = getString("kind").orEmpty(),
        params = get("params", Document::class.java)?.entries?.associate { (key, value) -> key to value.toString() }.orEmpty(),
        body = getString("body"),
        link = getString("link"),
        subject = get("subject", Document::class.java)?.let { SubjectRef(it.getString("type").orEmpty(), it.getString("id").orEmpty()) },
        ref = getString("ref"),
        readBy = getList("readBy", String::class.java).orEmpty(),
        createdAt = Instant.fromEpochMilliseconds(getDate("createdAt").time),
    )

    companion object {
        const val COLLECTION = "notifications"
        private const val MAX_BODY = 2000
    }
}
