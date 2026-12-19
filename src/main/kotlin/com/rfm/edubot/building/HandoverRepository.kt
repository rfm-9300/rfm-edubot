package com.rfm.edubot.building

import com.mongodb.client.model.Filters
import com.rfm.edubot.building.model.CriticalOverride
import com.rfm.edubot.building.model.Handover
import com.rfm.edubot.building.model.HandoverKind
import com.rfm.edubot.building.model.HandoverOpenItem
import com.rfm.edubot.building.model.HandoverSignature
import com.rfm.edubot.building.model.IssuePriority
import com.rfm.edubot.building.model.IssueStatus
import com.rfm.edubot.building.model.LinkProof
import com.rfm.edubot.building.model.SignatureImage
import com.rfm.edubot.crm.SequenceRepository
import com.rfm.edubot.crm.getInstant
import com.rfm.edubot.crm.toDate
import com.rfm.edubot.persistence.MongoModule
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.datetime.LocalDate
import org.bson.Document
import org.bson.conversions.Bson
import org.bson.types.Binary
import org.bson.types.ObjectId

/** The handovers of a company's projects, numbered per company (`AR-001`). A signed one is never replaced or deleted. */
class HandoverRepository(mongo: MongoModule, private val tenantId: ObjectId) {
    private val collection = mongo.database.getCollection<Document>(COLLECTION)
    private val sequences = SequenceRepository(mongo, tenantId)

    suspend fun nextNumber(): String = "AR-${sequences.next("handover_number").toString().padStart(3, '0')}"

    /** Newest handover first. */
    suspend fun forProject(projectId: ObjectId): List<Handover> =
        collection.find(scoped(Filters.eq("projectId", projectId))).sort(Document("date", -1).append("createdAt", -1)).limit(MAX_LIST).toList().map { it.toHandover() }

    suspend fun findById(id: ObjectId): Handover? = collection.find(scoped(Filters.eq("_id", id))).firstOrNull()?.toHandover()

    suspend fun insert(handover: Handover) {
        collection.insertOne(handover.toDocument())
    }

    /** Stores [next] over the draft that was [expected]'s: only while it is still a draft and nobody changed it in between. */
    suspend fun replace(expected: Handover, next: Handover): Handover? {
        val guard = Filters.and(Filters.eq("_id", expected.id), Filters.eq("updatedAt", expected.updatedAt.toDate()), Filters.eq("signature", null))
        return next.takeIf { collection.replaceOne(scoped(guard), next.toDocument()).matchedCount > 0 }
    }

    /** Stores the signed [next] over the draft [expected]: once only, so two people signing at once end with one signature. */
    suspend fun sign(expected: Handover, next: Handover): Handover? = replace(expected, next)

    /** Deletes a draft; a signed handover stays. */
    suspend fun deleteDraft(id: ObjectId): Boolean =
        collection.deleteOne(scoped(Filters.and(Filters.eq("_id", id), Filters.eq("signature", null)))).deletedCount > 0

    suspend fun hasSigned(projectId: ObjectId): Boolean =
        collection.countDocuments(scoped(Filters.and(Filters.eq("projectId", projectId), Filters.ne("signature", null)))) > 0

    suspend fun count(projectId: ObjectId): Long = collection.countDocuments(scoped(Filters.eq("projectId", projectId)))

    suspend fun deleteForProject(projectId: ObjectId) {
        collection.deleteMany(scoped(Filters.eq("projectId", projectId)))
    }

    private fun scoped(filter: Bson): Bson = Filters.and(Filters.eq("tenantId", tenantId), filter)

    companion object {
        const val COLLECTION = "building.handovers"
        const val MAX_LIST = 200
    }
}

private fun Document.day(field: String): LocalDate? = getString(field)?.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

/** A stored picture comes back as [Binary] or as a plain byte array, whichever the driver's codec gives. */
private fun Document.bytes(field: String): ByteArray? = when (val value = get(field)) {
    is Binary -> value.data
    is ByteArray -> value
    else -> null
}

private fun Document.strings(field: String): List<String> = getList(field, String::class.java).orEmpty()

private fun Handover.toDocument(): Document = Document("_id", id)
    .append("tenantId", tenantId)
    .append("projectId", projectId)
    .append("number", number)
    .append("kind", kind.name)
    .append("date", date.toString())
    .append("clientRepName", clientRepName)
    .append("clientRepRole", clientRepRole)
    .append("companyRepName", companyRepName)
    .append("reservations", reservations)
    .append("delivered", delivered)
    .append("warrantyMonths", warrantyMonths)
    .append("notes", notes)
    .append("signature", signature?.toDocument())
    .append("createdBy", createdBy)
    .append("createdAt", createdAt.toDate())
    .append("updatedAt", updatedAt.toDate())

private fun HandoverSignature.toDocument(): Document = Document("at", at.toDate())
    .append("clientName", clientName)
    .append("clientImage", Binary(clientImage.png))
    .append("companyName", companyName)
    .append("companyImage", companyImage?.let { Binary(it.png) })
    .append("by", by)
    .append("proof", proof?.let { Document("ip", it.ip).append("userAgent", it.userAgent) })
    .append("openItems", openItems.map { it.toDocument() })
    .append("openTotal", openTotal)
    .append("override", override?.let { Document("by", it.by).append("reason", it.reason).append("count", it.count) })

private fun HandoverOpenItem.toDocument(): Document = Document("number", number)
    .append("title", title)
    .append("location", location)
    .append("priority", priority.name)
    .append("critical", critical)
    .append("dueDate", dueDate?.toString())
    .append("status", status.name)

private fun Document.toHandover() = Handover(
    id = getObjectId("_id"),
    tenantId = getObjectId("tenantId"),
    projectId = getObjectId("projectId"),
    number = getString("number").orEmpty(),
    kind = getString("kind")?.let { raw -> HandoverKind.entries.firstOrNull { it.name == raw } } ?: HandoverKind.PROVISIONAL,
    date = day("date") ?: LocalDate(1970, 1, 1),
    clientRepName = getString("clientRepName"),
    clientRepRole = getString("clientRepRole"),
    companyRepName = getString("companyRepName"),
    reservations = strings("reservations"),
    delivered = strings("delivered"),
    warrantyMonths = (get("warrantyMonths") as? Number)?.toInt(),
    notes = getString("notes"),
    signature = get("signature", Document::class.java)?.toSignature(),
    createdBy = getString("createdBy").orEmpty(),
    createdAt = getInstant("createdAt"),
    updatedAt = getInstant("updatedAt"),
)

private fun Document.toSignature(): HandoverSignature? {
    val client = bytes("clientImage") ?: return null
    return HandoverSignature(
        at = getInstant("at"),
        clientName = getString("clientName").orEmpty(),
        clientImage = SignatureImage(client),
        companyName = getString("companyName").orEmpty(),
        companyImage = bytes("companyImage")?.let(::SignatureImage),
        by = getString("by").orEmpty(),
        proof = get("proof", Document::class.java)?.let { LinkProof(it.getString("ip"), it.getString("userAgent")) },
        openItems = getList("openItems", Document::class.java).orEmpty().map { it.toOpenItem() },
        openTotal = (get("openTotal") as? Number)?.toInt() ?: 0,
        override = get("override", Document::class.java)?.let {
            CriticalOverride(it.getString("by").orEmpty(), it.getString("reason").orEmpty(), (it.get("count") as? Number)?.toInt() ?: 0)
        },
    )
}

private fun Document.toOpenItem() = HandoverOpenItem(
    number = getString("number").orEmpty(),
    title = getString("title").orEmpty(),
    location = getString("location"),
    priority = getString("priority")?.let { raw -> IssuePriority.entries.firstOrNull { it.name == raw } } ?: IssuePriority.MEDIUM,
    critical = getBoolean("critical", false),
    dueDate = day("dueDate"),
    status = getString("status")?.let { raw -> IssueStatus.entries.firstOrNull { it.name == raw } } ?: IssueStatus.OPEN,
)
