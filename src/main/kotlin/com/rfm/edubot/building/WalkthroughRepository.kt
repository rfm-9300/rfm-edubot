package com.rfm.edubot.building

import com.mongodb.client.model.Filters
import com.mongodb.client.model.Updates
import com.rfm.edubot.building.model.Walkthrough
import com.rfm.edubot.building.model.WalkthroughKind
import com.rfm.edubot.crm.SequenceRepository
import com.rfm.edubot.crm.getInstant
import com.rfm.edubot.crm.toDate
import com.rfm.edubot.crm.toInstantValue
import com.rfm.edubot.persistence.MongoModule
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import org.bson.Document
import org.bson.conversions.Bson
import org.bson.types.ObjectId

/** The walkthroughs of a company's projects, numbered per company (`VS-001`). */
class WalkthroughRepository(mongo: MongoModule, private val tenantId: ObjectId) {
    private val collection = mongo.database.getCollection<Document>(COLLECTION)
    private val sequences = SequenceRepository(mongo, tenantId)

    suspend fun nextNumber(): String = "VS-${sequences.next("walkthrough_number").toString().padStart(3, '0')}"

    /** Newest visit first. */
    suspend fun forProject(projectId: ObjectId): List<Walkthrough> =
        collection.find(scoped(Filters.eq("projectId", projectId))).sort(Document("date", -1).append("createdAt", -1)).limit(MAX_LIST).toList().map { it.toWalkthrough() }

    suspend fun findById(id: ObjectId): Walkthrough? = collection.find(scoped(Filters.eq("_id", id))).firstOrNull()?.toWalkthrough()

    suspend fun byIds(ids: Collection<ObjectId>): Map<ObjectId, Walkthrough> {
        if (ids.isEmpty()) return emptyMap()
        return collection.find(scoped(Filters.`in`("_id", ids.distinct()))).toList().map { it.toWalkthrough() }.associateBy { it.id }
    }

    suspend fun count(projectId: ObjectId): Long = collection.countDocuments(scoped(Filters.eq("projectId", projectId)))

    suspend fun insert(walkthrough: Walkthrough) {
        collection.insertOne(walkthrough.toDocument())
    }

    /** Stores [next] over the one that was [expected]'s: only while nobody changed it in between. */
    suspend fun replace(expected: Walkthrough, next: Walkthrough): Walkthrough? {
        val guard = Filters.and(Filters.eq("_id", expected.id), Filters.eq("updatedAt", expected.updatedAt.toDate()))
        return next.takeIf { collection.replaceOne(scoped(guard), next.toDocument()).matchedCount > 0 }
    }

    /**
     * Sets the client's address of [expected] to [token] (null turns the page off) when it still is [expected]'s own:
     * two people turning it on at once end with one address, and the second is told to look again.
     */
    suspend fun setToken(expected: Walkthrough, token: String?, by: String, now: Instant): Walkthrough? {
        val current = expected.clientToken?.let { Filters.eq("clientToken", it) } ?: Filters.eq("clientToken", null)
        val update = if (token == null) {
            Updates.combine(Updates.unset("clientToken"), Updates.unset("sharedAt"), Updates.unset("sharedBy"), Updates.set("updatedAt", now.toDate()))
        } else {
            Updates.combine(Updates.set("clientToken", token), Updates.set("sharedAt", now.toDate()), Updates.set("sharedBy", by), Updates.set("updatedAt", now.toDate()))
        }
        val changed = collection.updateOne(scoped(Filters.and(Filters.eq("_id", expected.id), current)), update).matchedCount > 0
        return if (changed) findById(expected.id) else null
    }

    suspend fun delete(id: ObjectId): Boolean = collection.deleteOne(scoped(Filters.eq("_id", id))).deletedCount > 0

    suspend fun deleteForProject(projectId: ObjectId) {
        collection.deleteMany(scoped(Filters.eq("projectId", projectId)))
    }

    private fun scoped(filter: Bson): Bson = Filters.and(Filters.eq("tenantId", tenantId), filter)

    companion object {
        const val COLLECTION = "building.walkthroughs"
        const val MAX_LIST = 500

        /** The joint list a client's page opens, whatever its company. */
        suspend fun byClientToken(mongo: MongoModule, token: String): Walkthrough? {
            if (token.isBlank() || token.length > 100) return null
            return mongo.database.getCollection<Document>(COLLECTION).find(Filters.eq("clientToken", token)).firstOrNull()?.toWalkthrough()
        }
    }
}

private fun Document.day(field: String): LocalDate? = getString(field)?.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

private fun Document.instantOrNull(field: String): Instant? = getDate(field)?.toInstantValue()

private fun Walkthrough.toDocument(): Document = Document("_id", id)
    .append("tenantId", tenantId)
    .append("projectId", projectId)
    .append("number", number)
    .append("kind", kind.name)
    .append("title", title)
    .append("date", date.toString())
    .append("participants", participants)
    .append("notes", notes)
    .append("clientToken", clientToken)
    .append("sharedAt", sharedAt?.toDate())
    .append("sharedBy", sharedBy)
    .append("createdBy", createdBy)
    .append("createdAt", createdAt.toDate())
    .append("updatedAt", updatedAt.toDate())

private fun Document.toWalkthrough() = Walkthrough(
    id = getObjectId("_id"),
    tenantId = getObjectId("tenantId"),
    projectId = getObjectId("projectId"),
    number = getString("number").orEmpty(),
    kind = getString("kind")?.let { raw -> WalkthroughKind.entries.firstOrNull { it.name == raw } } ?: WalkthroughKind.INTERNAL,
    title = getString("title").orEmpty(),
    date = day("date") ?: LocalDate(1970, 1, 1),
    participants = getString("participants"),
    notes = getString("notes"),
    clientToken = getString("clientToken"),
    sharedAt = instantOrNull("sharedAt"),
    sharedBy = getString("sharedBy"),
    createdBy = getString("createdBy").orEmpty(),
    createdAt = getInstant("createdAt"),
    updatedAt = getInstant("updatedAt"),
)
