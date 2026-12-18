package com.rfm.edubot.building

import com.mongodb.client.model.Accumulators
import com.mongodb.client.model.Aggregates
import com.mongodb.client.model.Filters
import com.mongodb.client.model.Updates
import com.rfm.edubot.building.model.Meeting
import com.rfm.edubot.building.model.MeetingAttendee
import com.rfm.edubot.building.model.MeetingDecision
import com.rfm.edubot.building.model.ProjectTask
import com.rfm.edubot.building.model.TaskPriority
import com.rfm.edubot.building.model.TaskStatus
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

/** The tasks of a company's projects, numbered per company (`TF-001`). */
class TaskRepository(mongo: MongoModule, private val tenantId: ObjectId) {
    private val collection = mongo.database.getCollection<Document>(COLLECTION)
    private val sequences = SequenceRepository(mongo, tenantId)

    suspend fun nextNumber(): String = "TF-${sequences.next("task_number").toString().padStart(3, '0')}"

    suspend fun forProject(projectId: ObjectId): List<ProjectTask> =
        collection.find(scoped(Filters.eq("projectId", projectId))).limit(MAX_LIST).toList().map { it.toTask() }

    suspend fun forMeeting(meetingId: ObjectId): List<ProjectTask> =
        collection.find(scoped(Filters.eq("meetingId", meetingId))).toList().map { it.toTask() }

    suspend fun findById(id: ObjectId): ProjectTask? = collection.find(scoped(Filters.eq("_id", id))).firstOrNull()?.toTask()

    suspend fun byIds(ids: Collection<ObjectId>): Map<ObjectId, ProjectTask> {
        if (ids.isEmpty()) return emptyMap()
        return collection.find(scoped(Filters.`in`("_id", ids.distinct()))).toList().map { it.toTask() }.associateBy { it.id }
    }

    suspend fun count(projectId: ObjectId): Long = collection.countDocuments(scoped(Filters.eq("projectId", projectId)))

    /** How many open tasks each of [projectIds] has, for its tab; a project with none is left out. */
    suspend fun openCounts(projectIds: Collection<ObjectId>): Map<ObjectId, Int> {
        if (projectIds.isEmpty()) return emptyMap()
        val match = scoped(Filters.and(Filters.`in`("projectId", projectIds.distinct()), Filters.eq("status", TaskStatus.OPEN.name)))
        return collection.aggregate(listOf(Aggregates.match(match), Aggregates.group("\$projectId", Accumulators.sum("n", 1)))).toList()
            .associate { (it.get("_id", ObjectId::class.java)) to (it.get("n") as Number).toInt() }
    }

    /** The open tasks of [projectIds] that were due before [today]. */
    suspend fun overdue(projectIds: Collection<ObjectId>, today: LocalDate): List<ProjectTask> {
        if (projectIds.isEmpty()) return emptyList()
        val filter = Filters.and(
            Filters.`in`("projectId", projectIds.distinct()), Filters.eq("status", TaskStatus.OPEN.name), Filters.lt("dueDate", today.toString()),
        )
        return collection.find(scoped(filter)).toList().map { it.toTask() }
    }

    suspend fun insert(task: ProjectTask) {
        collection.insertOne(task.toDocument())
    }

    suspend fun replace(task: ProjectTask): ProjectTask? =
        task.takeIf { collection.replaceOne(scoped(Filters.eq("_id", task.id)), task.toDocument()).matchedCount > 0 }

    /**
     * Records that the hourly watch has chased [task] up to [level], only if it is still open, still due the day it was
     * read with and not chased that far yet, so an edit made meanwhile (a new day, done) is not overwritten and two
     * looks at once announce it once. Whether it was written.
     */
    suspend fun markChased(task: ProjectTask, level: Int): Boolean {
        val guard = Filters.and(
            Filters.eq("_id", task.id), Filters.eq("status", TaskStatus.OPEN.name), Filters.eq("dueDate", task.dueDate?.toString()), Filters.lt("chased", level),
        )
        return collection.updateOne(scoped(guard), Updates.set("chased", level)).modifiedCount > 0
    }

    /** The tasks that came out of a meeting that is gone stay, with no meeting to point at. */
    suspend fun detachMeeting(meetingId: ObjectId) {
        collection.updateMany(scoped(Filters.eq("meetingId", meetingId)), Updates.combine(Updates.unset("meetingId"), Updates.unset("decisionId")))
    }

    suspend fun delete(id: ObjectId): Boolean = collection.deleteOne(scoped(Filters.eq("_id", id))).deletedCount > 0

    suspend fun deleteForProject(projectId: ObjectId) {
        collection.deleteMany(scoped(Filters.eq("projectId", projectId)))
    }

    private fun scoped(filter: Bson): Bson = Filters.and(Filters.eq("tenantId", tenantId), filter)

    companion object {
        const val COLLECTION = "building.tasks"
        const val MAX_LIST = 5000
    }
}

/** The minutes of a company's meetings, numbered per company (`AT-001`). */
class MeetingRepository(mongo: MongoModule, private val tenantId: ObjectId) {
    private val collection = mongo.database.getCollection<Document>(COLLECTION)
    private val sequences = SequenceRepository(mongo, tenantId)

    suspend fun nextNumber(): String = "AT-${sequences.next("meeting_number").toString().padStart(3, '0')}"

    suspend fun forProject(projectId: ObjectId): List<Meeting> =
        collection.find(scoped(Filters.eq("projectId", projectId))).sort(Document("date", -1).append("createdAt", -1)).limit(MAX_LIST).toList().map { it.toMeeting() }

    suspend fun findById(id: ObjectId): Meeting? = collection.find(scoped(Filters.eq("_id", id))).firstOrNull()?.toMeeting()

    suspend fun count(projectId: ObjectId): Long = collection.countDocuments(scoped(Filters.eq("projectId", projectId)))

    /** How many meetings each of [projectIds] has, for its tab; a project with none is left out. */
    suspend fun counts(projectIds: Collection<ObjectId>): Map<ObjectId, Int> {
        if (projectIds.isEmpty()) return emptyMap()
        val match = scoped(Filters.`in`("projectId", projectIds.distinct()))
        return collection.aggregate(listOf(Aggregates.match(match), Aggregates.group("\$projectId", Accumulators.sum("n", 1)))).toList()
            .associate { (it.get("_id", ObjectId::class.java)) to (it.get("n") as Number).toInt() }
    }

    suspend fun insert(meeting: Meeting) {
        collection.insertOne(meeting.toDocument())
    }

    suspend fun byIds(ids: Collection<ObjectId>): Map<ObjectId, Meeting> {
        if (ids.isEmpty()) return emptyMap()
        return collection.find(scoped(Filters.`in`("_id", ids.distinct()))).toList().map { it.toMeeting() }.associateBy { it.id }
    }

    suspend fun replace(meeting: Meeting): Meeting? =
        meeting.takeIf { collection.replaceOne(scoped(Filters.eq("_id", meeting.id)), meeting.toDocument()).matchedCount > 0 }

    /** Stores [next] only while the stored minutes are still the ones [expected] was read from. */
    suspend fun replace(expected: Meeting, next: Meeting): Meeting? {
        val guard = Filters.and(Filters.eq("_id", expected.id), Filters.eq("updatedAt", expected.updatedAt.toDate()))
        return next.takeIf { collection.replaceOne(scoped(guard), next.toDocument()).matchedCount > 0 }
    }

    /** A task that was deleted is no longer the outcome of the decision it came from. */
    suspend fun unlinkTask(meetingId: ObjectId, taskId: ObjectId) {
        val meeting = findById(meetingId) ?: return
        if (meeting.decisions.none { it.taskId == taskId }) return
        replace(meeting.copy(decisions = meeting.decisions.map { if (it.taskId == taskId) it.copy(taskId = null) else it }))
    }

    suspend fun delete(id: ObjectId): Boolean = collection.deleteOne(scoped(Filters.eq("_id", id))).deletedCount > 0

    suspend fun deleteForProject(projectId: ObjectId) {
        collection.deleteMany(scoped(Filters.eq("projectId", projectId)))
    }

    private fun scoped(filter: Bson): Bson = Filters.and(Filters.eq("tenantId", tenantId), filter)

    companion object {
        const val COLLECTION = "building.meetings"
        const val MAX_LIST = 1000
    }
}

private fun Document.day(field: String): LocalDate? = getString(field)?.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

private fun Document.docs(field: String): List<Document> = getList(field, Document::class.java).orEmpty()

private fun Document.objectId(field: String): ObjectId? = get(field, ObjectId::class.java)

private inline fun <reified E : Enum<E>> enumOr(value: String?, default: E): E =
    value?.let { raw -> enumValues<E>().firstOrNull { it.name == raw } } ?: default

private fun ProjectTask.toDocument(): Document = Document("_id", id)
    .append("tenantId", tenantId)
    .append("projectId", projectId)
    .append("number", number)
    .append("title", title)
    .append("notes", notes)
    .append("priority", priority.name)
    .append("status", status.name)
    .append("ownerId", ownerId)
    .append("dueDate", dueDate?.toString())
    .append("meetingId", meetingId)
    .append("decisionId", decisionId)
    .append("completedAt", completedAt?.toDate())
    .append("completedBy", completedBy)
    .append("chased", chased)
    .append("createdBy", createdBy)
    .append("createdAt", createdAt.toDate())
    .append("updatedAt", updatedAt.toDate())

private fun Document.toTask() = ProjectTask(
    id = getObjectId("_id"),
    tenantId = getObjectId("tenantId"),
    projectId = getObjectId("projectId"),
    number = getString("number").orEmpty(),
    title = getString("title").orEmpty(),
    notes = getString("notes"),
    priority = enumOr(getString("priority"), TaskPriority.NORMAL),
    status = enumOr(getString("status"), TaskStatus.OPEN),
    ownerId = objectId("ownerId"),
    dueDate = day("dueDate"),
    meetingId = objectId("meetingId"),
    decisionId = getString("decisionId"),
    completedAt = getDate("completedAt")?.toInstantValue(),
    completedBy = getString("completedBy"),
    chased = (get("chased") as? Number)?.toInt() ?: 0,
    createdBy = getString("createdBy").orEmpty(),
    createdAt = getInstant("createdAt"),
    updatedAt = getInstant("updatedAt"),
)

private fun Meeting.toDocument(): Document = Document("_id", id)
    .append("tenantId", tenantId)
    .append("projectId", projectId)
    .append("number", number)
    .append("title", title)
    .append("date", date.toString())
    .append("location", location)
    .append("attendees", attendees.map { Document("name", it.name).append("employeeId", it.employeeId) })
    .append("points", points)
    .append("decisions", decisions.map { Document("id", it.id).append("text", it.text).append("taskId", it.taskId) })
    .append("notes", notes)
    .append("createdBy", createdBy)
    .append("createdAt", createdAt.toDate())
    .append("updatedAt", updatedAt.toDate())

private fun Document.toMeeting() = Meeting(
    id = getObjectId("_id"),
    tenantId = getObjectId("tenantId"),
    projectId = getObjectId("projectId"),
    number = getString("number").orEmpty(),
    title = getString("title").orEmpty(),
    date = day("date") ?: LocalDate.parse("1970-01-01"),
    location = getString("location"),
    attendees = docs("attendees").map { MeetingAttendee(it.getString("name").orEmpty(), it.objectId("employeeId")) },
    points = getList("points", String::class.java).orEmpty(),
    decisions = docs("decisions").map { MeetingDecision(it.getString("id").orEmpty(), it.getString("text").orEmpty(), it.objectId("taskId")) },
    notes = getString("notes"),
    createdBy = getString("createdBy").orEmpty(),
    createdAt = getInstant("createdAt"),
    updatedAt = getInstant("updatedAt"),
)
