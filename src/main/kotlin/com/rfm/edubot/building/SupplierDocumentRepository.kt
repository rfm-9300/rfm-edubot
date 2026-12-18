package com.rfm.edubot.building

import com.mongodb.client.model.Filters
import com.mongodb.client.model.Projections
import com.mongodb.client.model.Updates
import com.rfm.edubot.building.model.DocumentFile
import com.rfm.edubot.building.model.ExpiryAlerts
import com.rfm.edubot.building.model.SupplierDocument
import com.rfm.edubot.building.model.SupplierDocumentKind
import com.rfm.edubot.crm.getInstant
import com.rfm.edubot.crm.toDate
import com.rfm.edubot.persistence.MongoModule
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.datetime.LocalDate
import org.bson.Document
import org.bson.conversions.Bson
import org.bson.types.ObjectId

/** The papers suppliers gave a company (insurances, licences, certificates), each with the day it stops being valid. */
class SupplierDocumentRepository(mongo: MongoModule, private val tenantId: ObjectId) {
    private val collection = mongo.database.getCollection<Document>(COLLECTION)

    /** A supplier's documents, the ones that end first on top and the ones that never end last. */
    suspend fun forSupplier(supplierId: ObjectId): List<SupplierDocument> =
        collection.find(scoped(Filters.eq("supplierId", supplierId))).limit(MAX_LIST).toList().map { it.toDocumentRecord() }
            .sortedWith(compareBy<SupplierDocument>({ it.expiresOn == null }, { it.expiresOn }, { it.title.lowercase() }))

    suspend fun findById(id: ObjectId): SupplierDocument? = collection.find(scoped(Filters.eq("_id", id))).firstOrNull()?.toDocumentRecord()

    suspend fun count(supplierId: ObjectId): Long = collection.countDocuments(scoped(Filters.eq("supplierId", supplierId)))

    /** The supplier and expiry day of every document of the company, for the suppliers' list; nothing else is read. */
    suspend fun expiries(): List<Pair<ObjectId, LocalDate?>> =
        collection.find(Filters.eq("tenantId", tenantId)).projection(Projections.include("supplierId", "expiresOn")).limit(MAX_ALL).toList()
            .map { it.getObjectId("supplierId") to it.day("expiresOn") }

    /** The documents that end on [limit] or before and haven't been told as ended: what the watch has to look at. */
    suspend fun dueBy(limit: LocalDate): List<SupplierDocument> {
        val filter = Filters.and(Filters.lte("expiresOn", limit.toString()), Filters.lt("alerted", ExpiryAlerts.EXPIRED))
        return collection.find(scoped(filter)).toList().map { it.toDocumentRecord() }
    }

    suspend fun insert(document: SupplierDocument) {
        collection.insertOne(document.toDocument())
    }

    suspend fun replace(document: SupplierDocument): SupplierDocument? =
        document.takeIf { collection.replaceOne(scoped(Filters.eq("_id", document.id)), document.toDocument()).matchedCount > 0 }

    /**
     * Records that the watch has told [document] up to [step], only if it still ends the day it was read with and has
     * not been told that far, so a renewal made meanwhile isn't overwritten and two looks at once say it once. Whether
     * it was written.
     */
    suspend fun markAlerted(document: SupplierDocument, step: Int): Boolean {
        val guard = Filters.and(
            Filters.eq("_id", document.id), Filters.eq("expiresOn", document.expiresOn?.toString()), Filters.lt("alerted", step),
        )
        return collection.updateOne(scoped(guard), Updates.set("alerted", step)).modifiedCount > 0
    }

    /** The document that was deleted, so its file can go too. */
    suspend fun delete(id: ObjectId): SupplierDocument? =
        collection.findOneAndDelete(scoped(Filters.eq("_id", id)))?.toDocumentRecord()

    private fun scoped(filter: Bson): Bson = Filters.and(Filters.eq("tenantId", tenantId), filter)

    companion object {
        const val COLLECTION = "building.supplier_documents"
        const val MAX_LIST = 500
        const val MAX_ALL = 50_000
        /** Documents one supplier can have. */
        const val MAX_PER_SUPPLIER = 100
    }
}

private fun Document.day(field: String): LocalDate? = getString(field)?.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

private fun SupplierDocument.toDocument(): Document = Document("_id", id)
    .append("tenantId", tenantId)
    .append("supplierId", supplierId)
    .append("kind", kind.name)
    .append("title", title)
    .append("reference", reference)
    .append("issuer", issuer)
    .append("issuedOn", issuedOn?.toString())
    .append("expiresOn", expiresOn?.toString())
    .append("notes", notes)
    .append("file", file?.let { Document("path", it.path).append("name", it.name).append("contentType", it.contentType).append("bytes", it.bytes) })
    .append("alerted", alerted)
    .append("createdBy", createdBy)
    .append("createdAt", createdAt.toDate())
    .append("updatedAt", updatedAt.toDate())

private fun Document.toDocumentRecord() = SupplierDocument(
    id = getObjectId("_id"),
    tenantId = getObjectId("tenantId"),
    supplierId = getObjectId("supplierId"),
    kind = getString("kind")?.let { raw -> SupplierDocumentKind.entries.firstOrNull { it.name == raw } } ?: SupplierDocumentKind.OTHER,
    title = getString("title").orEmpty(),
    reference = getString("reference"),
    issuer = getString("issuer"),
    issuedOn = day("issuedOn"),
    expiresOn = day("expiresOn"),
    notes = getString("notes"),
    file = get("file", Document::class.java)?.let {
        DocumentFile(it.getString("path").orEmpty(), it.getString("name").orEmpty(), it.getString("contentType").orEmpty(), (it.get("bytes") as? Number)?.toLong() ?: 0L)
    },
    alerted = (get("alerted") as? Number)?.toInt() ?: 0,
    createdBy = getString("createdBy").orEmpty(),
    createdAt = getInstant("createdAt"),
    updatedAt = getInstant("updatedAt"),
)
