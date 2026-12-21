package com.rfm.edubot.building

import com.mongodb.client.model.Filters
import com.rfm.edubot.building.model.DocumentFile
import com.rfm.edubot.building.model.Drawing
import com.rfm.edubot.building.model.DrawingDiscipline
import com.rfm.edubot.building.model.DrawingFormat
import com.rfm.edubot.building.model.DrawingRevision
import com.rfm.edubot.crm.getInstant
import com.rfm.edubot.crm.toDate
import com.rfm.edubot.persistence.MongoModule
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import org.bson.Document
import org.bson.conversions.Bson
import org.bson.types.ObjectId

/** A project's drawings, each with its revisions inside it. */
class DrawingRepository(mongo: MongoModule, private val tenantId: ObjectId) {
    private val collection = mongo.database.getCollection<Document>(COLLECTION)

    /** By specialty, then by number and title, as a drawing list reads. */
    suspend fun forProject(projectId: ObjectId): List<Drawing> =
        collection.find(scoped(Filters.eq("projectId", projectId))).sort(Document("createdAt", 1)).limit(MAX_LIST).toList().mapNotNull { it.toDrawing() }
            .sortedWith(compareBy<Drawing>({ it.discipline.ordinal }, { it.code.isNullOrBlank() }, { it.code?.lowercase() }, { it.title.lowercase() }))

    suspend fun findById(id: ObjectId): Drawing? = collection.find(scoped(Filters.eq("_id", id))).firstOrNull()?.toDrawing()

    suspend fun count(projectId: ObjectId): Long = collection.countDocuments(scoped(Filters.eq("projectId", projectId)))

    suspend fun insert(drawing: Drawing) {
        collection.insertOne(drawing.toDocument())
    }

    /** Stores [next] over [expected]: only while nobody changed it in between. */
    suspend fun replace(expected: Drawing, next: Drawing): Drawing? {
        val guard = Filters.and(Filters.eq("_id", expected.id), Filters.eq("updatedAt", expected.updatedAt.toDate()))
        return next.takeIf { collection.replaceOne(scoped(guard), next.toDocument()).matchedCount > 0 }
    }

    /** The drawing that was deleted, so its files can go too. */
    suspend fun delete(id: ObjectId): Drawing? = collection.findOneAndDelete(scoped(Filters.eq("_id", id)))?.toDrawing()

    suspend fun deleteForProject(projectId: ObjectId) {
        collection.deleteMany(scoped(Filters.eq("projectId", projectId)))
    }

    private fun scoped(filter: Bson): Bson = Filters.and(Filters.eq("tenantId", tenantId), filter)

    companion object {
        const val COLLECTION = "building.drawings"
        const val MAX_LIST = 1_000
    }
}

private fun DocumentFile.toDocument() = Document("path", path).append("name", name).append("contentType", contentType).append("bytes", bytes)

private fun Document.toFile() = DocumentFile(getString("path").orEmpty(), getString("name").orEmpty(), getString("contentType").orEmpty(), (get("bytes") as? Number)?.toLong() ?: 0L)

private fun DrawingRevision.toDocument() = Document("_id", id)
    .append("label", label)
    .append("format", format.name)
    .append("file", file.toDocument())
    .append("note", note)
    .append("uploadedBy", uploadedBy)
    .append("uploadedAt", uploadedAt.toDate())

private fun Document.toRevision(): DrawingRevision? {
    val format = getString("format")?.let { raw -> DrawingFormat.entries.firstOrNull { it.name == raw } } ?: return null
    val file = get("file", Document::class.java)?.toFile() ?: return null
    return DrawingRevision(
        id = getObjectId("_id"),
        label = getString("label").orEmpty(),
        format = format,
        file = file,
        note = getString("note"),
        uploadedBy = getString("uploadedBy").orEmpty(),
        uploadedAt = getInstant("uploadedAt"),
    )
}

private fun Drawing.toDocument(): Document = Document("_id", id)
    .append("tenantId", tenantId)
    .append("projectId", projectId)
    .append("code", code)
    .append("title", title)
    .append("discipline", discipline.name)
    .append("notes", notes)
    .append("revisions", revisions.map { it.toDocument() })
    .append("createdBy", createdBy)
    .append("createdAt", createdAt.toDate())
    .append("updatedAt", updatedAt.toDate())

/** A drawing as stored; null when none of its revisions can be read, since a drawing is its revisions. */
private fun Document.toDrawing(): Drawing? = Drawing(
    id = getObjectId("_id"),
    tenantId = getObjectId("tenantId"),
    projectId = getObjectId("projectId"),
    code = getString("code"),
    title = getString("title").orEmpty(),
    discipline = getString("discipline")?.let { raw -> DrawingDiscipline.entries.firstOrNull { it.name == raw } } ?: DrawingDiscipline.OTHER,
    notes = getString("notes"),
    revisions = getList("revisions", Document::class.java).orEmpty().mapNotNull { it.toRevision() },
    createdBy = getString("createdBy").orEmpty(),
    createdAt = getInstant("createdAt"),
    updatedAt = getInstant("updatedAt"),
).takeIf { it.revisions.isNotEmpty() }
