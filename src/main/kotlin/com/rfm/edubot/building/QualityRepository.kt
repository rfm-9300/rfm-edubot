package com.rfm.edubot.building

import com.mongodb.client.model.Accumulators
import com.mongodb.client.model.Aggregates
import com.mongodb.client.model.Filters
import com.rfm.edubot.building.model.CheckCorrection
import com.rfm.edubot.building.model.CheckItem
import com.rfm.edubot.building.model.CheckResult
import com.rfm.edubot.building.model.CheckStatus
import com.rfm.edubot.building.model.ItemChange
import com.rfm.edubot.building.model.QualityCheck
import com.rfm.edubot.building.model.QualityKind
import com.rfm.edubot.building.model.QualityTemplate
import com.rfm.edubot.building.model.TemplateItem
import com.rfm.edubot.crm.SequenceRepository
import com.rfm.edubot.crm.getInstant
import com.rfm.edubot.crm.toDate
import com.rfm.edubot.crm.toInstantValue
import com.rfm.edubot.persistence.MongoModule
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.datetime.LocalDate
import org.bson.Document
import org.bson.conversions.Bson
import org.bson.types.ObjectId

/** The company's quality templates: lists of points to inspect, by name. */
class QualityTemplateRepository(mongo: MongoModule, private val tenantId: ObjectId) {
    private val collection = mongo.database.getCollection<Document>(COLLECTION)

    suspend fun list(): List<QualityTemplate> =
        collection.find(Filters.eq("tenantId", tenantId)).sort(Document("name", 1)).limit(MAX_LIST).toList().map { it.toTemplate() }

    suspend fun findById(id: ObjectId): QualityTemplate? = collection.find(scoped(Filters.eq("_id", id))).firstOrNull()?.toTemplate()

    suspend fun byIds(ids: Collection<ObjectId>): Map<ObjectId, QualityTemplate> {
        if (ids.isEmpty()) return emptyMap()
        return collection.find(scoped(Filters.`in`("_id", ids.distinct()))).toList().map { it.toTemplate() }.associateBy { it.id }
    }

    suspend fun count(): Long = collection.countDocuments(Filters.eq("tenantId", tenantId))

    suspend fun insert(template: QualityTemplate) {
        collection.insertOne(template.toDocument())
    }

    suspend fun replace(template: QualityTemplate): QualityTemplate? =
        template.takeIf { collection.replaceOne(scoped(Filters.eq("_id", template.id)), template.toDocument()).matchedCount > 0 }

    suspend fun delete(id: ObjectId): Boolean = collection.deleteOne(scoped(Filters.eq("_id", id))).deletedCount > 0

    private fun scoped(filter: Bson): Bson = Filters.and(Filters.eq("tenantId", tenantId), filter)

    companion object {
        const val COLLECTION = "building.quality_templates"
        const val MAX_LIST = 500
    }
}

/** The quality checks of a company's projects, numbered per company (`FV-001`). */
class QualityCheckRepository(mongo: MongoModule, private val tenantId: ObjectId) {
    private val collection = mongo.database.getCollection<Document>(COLLECTION)
    private val sequences = SequenceRepository(mongo, tenantId)

    suspend fun nextNumber(): String = "FV-${sequences.next("quality_check_number").toString().padStart(3, '0')}"

    /** Newest day first. */
    suspend fun forProject(projectId: ObjectId): List<QualityCheck> =
        collection.find(scoped(Filters.eq("projectId", projectId))).sort(Document("date", -1).append("createdAt", -1)).limit(MAX_LIST).toList().map { it.toCheck() }

    suspend fun findById(id: ObjectId): QualityCheck? = collection.find(scoped(Filters.eq("_id", id))).firstOrNull()?.toCheck()

    suspend fun byIds(ids: Collection<ObjectId>): Map<ObjectId, QualityCheck> {
        if (ids.isEmpty()) return emptyMap()
        return collection.find(scoped(Filters.`in`("_id", ids.distinct()))).toList().map { it.toCheck() }.associateBy { it.id }
    }

    suspend fun count(projectId: ObjectId): Long = collection.countDocuments(scoped(Filters.eq("projectId", projectId)))

    /** How many checks not signed off yet each of [projectIds] has, for its tab; a project with none is left out. */
    suspend fun openCounts(projectIds: Collection<ObjectId>): Map<ObjectId, Int> {
        if (projectIds.isEmpty()) return emptyMap()
        val match = scoped(Filters.and(Filters.`in`("projectId", projectIds.distinct()), Filters.eq("status", CheckStatus.OPEN.name)))
        return collection.aggregate(listOf(Aggregates.match(match), Aggregates.group("\$projectId", Accumulators.sum("n", 1)))).toList()
            .associate { (it.get("_id", ObjectId::class.java)) to (it.get("n") as Number).toInt() }
    }

    suspend fun insert(check: QualityCheck) {
        collection.insertOne(check.toDocument())
    }

    /** Stores [next] only while the stored check is still the one [expected] was read from. */
    suspend fun replace(expected: QualityCheck, next: QualityCheck): QualityCheck? {
        val guard = Filters.and(Filters.eq("_id", expected.id), Filters.eq("updatedAt", expected.updatedAt.toDate()))
        return next.takeIf { collection.replaceOne(scoped(guard), next.toDocument()).matchedCount > 0 }
    }

    /** Deletes an open check only: one that was signed off between the read and this stays. */
    suspend fun deleteOpen(id: ObjectId): Boolean =
        collection.deleteOne(scoped(Filters.and(Filters.eq("_id", id), Filters.eq("status", CheckStatus.OPEN.name)))).deletedCount > 0

    suspend fun deleteForProject(projectId: ObjectId) {
        collection.deleteMany(scoped(Filters.eq("projectId", projectId)))
    }

    private fun scoped(filter: Bson): Bson = Filters.and(Filters.eq("tenantId", tenantId), filter)

    companion object {
        const val COLLECTION = "building.quality_checks"
        const val MAX_LIST = 2000
    }
}

private fun Document.day(field: String): LocalDate? = getString(field)?.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

private fun Document.docs(field: String): List<Document> = getList(field, Document::class.java).orEmpty()

private fun Document.objectId(field: String): ObjectId? = get(field, ObjectId::class.java)

private inline fun <reified E : Enum<E>> enumOr(value: String?, default: E): E =
    value?.let { raw -> enumValues<E>().firstOrNull { it.name == raw } } ?: default

private fun QualityTemplate.toDocument(): Document = Document("_id", id)
    .append("tenantId", tenantId)
    .append("name", name)
    .append("kind", kind.name)
    .append("description", description)
    .append("items", items.map { Document("id", it.id).append("text", it.text).append("requirePhoto", it.requirePhoto) })
    .append("createdBy", createdBy)
    .append("createdAt", createdAt.toDate())
    .append("updatedAt", updatedAt.toDate())

private fun Document.toTemplate() = QualityTemplate(
    id = getObjectId("_id"),
    tenantId = getObjectId("tenantId"),
    name = getString("name").orEmpty(),
    kind = enumOr(getString("kind"), QualityKind.CHECKLIST),
    description = getString("description"),
    items = docs("items").map { TemplateItem(it.getString("id").orEmpty(), it.getString("text").orEmpty(), it.getBoolean("requirePhoto") ?: false) },
    createdBy = getString("createdBy").orEmpty(),
    createdAt = getInstant("createdAt"),
    updatedAt = getInstant("updatedAt"),
)

private fun QualityCheck.toDocument(): Document = Document("_id", id)
    .append("tenantId", tenantId)
    .append("projectId", projectId)
    .append("number", number)
    .append("title", title)
    .append("kind", kind.name)
    .append("templateId", templateId)
    .append("location", location)
    .append("phaseId", phaseId)
    .append("date", date.toString())
    .append("inspectorId", inspectorId)
    .append(
        "items",
        items.map {
            Document("id", it.id).append("text", it.text).append("requirePhoto", it.requirePhoto).append("result", it.result.name)
                .append("note", it.note).append("issueId", it.issueId)
        },
    )
    .append("notes", notes)
    .append("status", status.name)
    .append("signedOffAt", signedOffAt?.toDate())
    .append("signedOffBy", signedOffBy)
    .append(
        "corrections",
        corrections.map { c ->
            Document("at", c.at.toDate()).append("by", c.by).append("reason", c.reason)
                .append("changes", c.changes.map { Document("itemId", it.itemId).append("text", it.text).append("from", it.from.name).append("to", it.to.name) })
        },
    )
    .append("createdBy", createdBy)
    .append("createdAt", createdAt.toDate())
    .append("updatedAt", updatedAt.toDate())

private fun Document.toCheck() = QualityCheck(
    id = getObjectId("_id"),
    tenantId = getObjectId("tenantId"),
    projectId = getObjectId("projectId"),
    number = getString("number").orEmpty(),
    title = getString("title").orEmpty(),
    kind = enumOr(getString("kind"), QualityKind.CHECKLIST),
    templateId = objectId("templateId"),
    location = getString("location"),
    phaseId = getString("phaseId"),
    date = day("date") ?: LocalDate.parse("1970-01-01"),
    inspectorId = objectId("inspectorId"),
    items = docs("items").map {
        CheckItem(
            id = it.getString("id").orEmpty(),
            text = it.getString("text").orEmpty(),
            requirePhoto = it.getBoolean("requirePhoto") ?: false,
            result = enumOr(it.getString("result"), CheckResult.PENDING),
            note = it.getString("note"),
            issueId = it.objectId("issueId"),
        )
    },
    notes = getString("notes"),
    status = enumOr(getString("status"), CheckStatus.OPEN),
    signedOffAt = getDate("signedOffAt")?.toInstantValue(),
    signedOffBy = getString("signedOffBy"),
    corrections = docs("corrections").map { c ->
        CheckCorrection(
            at = c.getInstant("at"),
            by = c.getString("by").orEmpty(),
            reason = c.getString("reason").orEmpty(),
            changes = c.docs("changes").map {
                ItemChange(
                    itemId = it.getString("itemId").orEmpty(),
                    text = it.getString("text").orEmpty(),
                    from = enumOr(it.getString("from"), CheckResult.PENDING),
                    to = enumOr(it.getString("to"), CheckResult.PENDING),
                )
            },
        )
    },
    createdBy = getString("createdBy").orEmpty(),
    createdAt = getInstant("createdAt"),
    updatedAt = getInstant("updatedAt"),
)
