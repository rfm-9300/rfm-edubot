package com.rfm.edubot.building

import com.mongodb.client.model.Filters
import com.rfm.edubot.building.model.DocumentFile
import com.rfm.edubot.building.model.DossierCategory
import com.rfm.edubot.building.model.DossierItem
import com.rfm.edubot.crm.getInstant
import com.rfm.edubot.crm.toDate
import com.rfm.edubot.persistence.MongoModule
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.datetime.LocalDate
import org.bson.Document
import org.bson.conversions.Bson
import org.bson.types.ObjectId

/** The papers each project's final dossier must hold. */
class DossierRepository(mongo: MongoModule, private val tenantId: ObjectId) {
    private val collection = mongo.database.getCollection<Document>(COLLECTION)

    /** In the dossier's order: by kind of paper, then as they were added. */
    suspend fun forProject(projectId: ObjectId): List<DossierItem> =
        collection.find(scoped(Filters.eq("projectId", projectId))).sort(Document("createdAt", 1)).limit(MAX_LIST).toList().map { it.toItem() }
            .sortedBy { it.category.ordinal }

    suspend fun findById(id: ObjectId): DossierItem? = collection.find(scoped(Filters.eq("_id", id))).firstOrNull()?.toItem()

    suspend fun count(projectId: ObjectId): Long = collection.countDocuments(scoped(Filters.eq("projectId", projectId)))

    suspend fun insert(item: DossierItem) {
        collection.insertOne(item.toDocument())
    }

    /** Stores [next] over [expected]: only while nobody changed it in between. */
    suspend fun replace(expected: DossierItem, next: DossierItem): DossierItem? {
        val guard = Filters.and(Filters.eq("_id", expected.id), Filters.eq("updatedAt", expected.updatedAt.toDate()))
        return next.takeIf { collection.replaceOne(scoped(guard), next.toDocument()).matchedCount > 0 }
    }

    /** The item that was deleted, so its file can go too. */
    suspend fun delete(id: ObjectId): DossierItem? = collection.findOneAndDelete(scoped(Filters.eq("_id", id)))?.toItem()

    suspend fun deleteForProject(projectId: ObjectId) {
        collection.deleteMany(scoped(Filters.eq("projectId", projectId)))
    }

    private fun scoped(filter: Bson): Bson = Filters.and(Filters.eq("tenantId", tenantId), filter)

    companion object {
        const val COLLECTION = "building.dossier_items"
        const val MAX_LIST = 500
    }
}

private fun Document.day(field: String): LocalDate? = getString(field)?.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

private fun DossierItem.toDocument(): Document = Document("_id", id)
    .append("tenantId", tenantId)
    .append("projectId", projectId)
    .append("title", title)
    .append("category", category.name)
    .append("required", required)
    .append("supplierId", supplierId)
    .append("receivedOn", receivedOn?.toString())
    .append("file", file?.let { Document("path", it.path).append("name", it.name).append("contentType", it.contentType).append("bytes", it.bytes) })
    .append("notes", notes)
    .append("createdBy", createdBy)
    .append("createdAt", createdAt.toDate())
    .append("updatedAt", updatedAt.toDate())

private fun Document.toItem() = DossierItem(
    id = getObjectId("_id"),
    tenantId = getObjectId("tenantId"),
    projectId = getObjectId("projectId"),
    title = getString("title").orEmpty(),
    category = getString("category")?.let { raw -> DossierCategory.entries.firstOrNull { it.name == raw } } ?: DossierCategory.OTHER,
    required = getBoolean("required", true),
    supplierId = getObjectId("supplierId"),
    receivedOn = day("receivedOn"),
    file = get("file", Document::class.java)?.let {
        DocumentFile(it.getString("path").orEmpty(), it.getString("name").orEmpty(), it.getString("contentType").orEmpty(), (it.get("bytes") as? Number)?.toLong() ?: 0L)
    },
    notes = getString("notes"),
    createdBy = getString("createdBy").orEmpty(),
    createdAt = getInstant("createdAt"),
    updatedAt = getInstant("updatedAt"),
)
