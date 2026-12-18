package com.rfm.edubot.building

import com.mongodb.ErrorCategory
import com.mongodb.MongoServerException
import com.mongodb.client.model.Filters
import com.mongodb.client.model.Updates
import com.rfm.edubot.building.model.Activity
import com.rfm.edubot.building.model.ActivityBaseline
import com.rfm.edubot.building.model.ActivityLink
import com.rfm.edubot.building.model.DependencyType
import com.rfm.edubot.building.model.ProjectSchedule
import com.rfm.edubot.building.model.WorkCalendar
import com.rfm.edubot.building.model.ZoneProgress
import com.rfm.edubot.crm.getInstant
import com.rfm.edubot.crm.toDate
import com.rfm.edubot.crm.toInstantValue
import com.rfm.edubot.persistence.MongoModule
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import org.bson.Document
import org.bson.conversions.Bson
import org.bson.types.ObjectId

/** A write to a schedule: the schedule after it, or a stable error code with what it is about. */
sealed interface ScheduleChange {
    data class Ok(val schedule: ProjectSchedule) : ScheduleChange
    data class Refused(val error: String, val detail: String? = null) : ScheduleChange
}

/**
 * The plan of each project, one document of at most [BuildingLimits.ACTIVITIES] activities. A write applies a change
 * to the stored schedule and lands only over the version it read, so two people editing the plan don't lose each
 * other's work; a project that has none yet gets one from [create] on its first write.
 */
class ScheduleRepository(mongo: MongoModule, private val tenantId: ObjectId) {
    private val collection = mongo.database.getCollection<Document>(COLLECTION)

    suspend fun forProject(projectId: ObjectId): ProjectSchedule? =
        collection.find(scoped(Filters.eq("projectId", projectId))).firstOrNull()?.toSchedule()

    suspend fun forProjects(projectIds: Collection<ObjectId>): Map<ObjectId, ProjectSchedule> =
        if (projectIds.isEmpty()) emptyMap()
        else collection.find(scoped(Filters.`in`("projectId", projectIds.distinct()))).toList().map { it.toSchedule() }.associateBy { it.projectId }

    /** How many activities each of [projectIds] has, without reading their plans; a project with none is left out. */
    suspend fun activityCounts(projectIds: Collection<ObjectId>): Map<ObjectId, Int> {
        if (projectIds.isEmpty()) return emptyMap()
        return collection.aggregate<Document>(
            listOf(
                Document("\$match", Document("tenantId", tenantId).append("projectId", Document("\$in", projectIds.distinct()))),
                Document("\$project", Document("projectId", 1).append("n", Document("\$size", Document("\$ifNull", listOf("\$activities", emptyList<Any>()))))),
            ),
        ).toList().associate { it.getObjectId("projectId") to (it.get("n") as Number).toInt() }.filterValues { it > 0 }
    }

    /**
     * Applies [change] to the project's schedule, [create]d first when it has none, and stores the result over the
     * version it was computed from, reading again when someone else wrote in between.
     */
    suspend fun update(projectId: ObjectId, create: () -> ProjectSchedule, change: suspend (ProjectSchedule) -> ScheduleChange): ScheduleChange {
        repeat(RETRIES) {
            val stored = forProject(projectId)
            val current = stored ?: create()
            when (val outcome = change(current)) {
                is ScheduleChange.Refused -> return outcome
                is ScheduleChange.Ok -> {
                    if (stored != null && outcome.schedule == stored) return outcome
                    val next = outcome.schedule.copy(version = current.version + 1)
                    if (stored == null) {
                        if (insert(next)) return ScheduleChange.Ok(next)
                    } else {
                        val done = collection.replaceOne(scoped(Filters.and(Filters.eq("projectId", projectId), Filters.eq("version", current.version))), next.toDocument())
                        if (done.matchedCount > 0) return ScheduleChange.Ok(next)
                    }
                }
            }
        }
        return ScheduleChange.Refused("conflict")
    }

    /** What the hourly watch last announced, written without a new version: nobody edits it. */
    suspend fun setWatchedLate(id: ObjectId, activityIds: List<String>) {
        collection.updateOne(scoped(Filters.eq("_id", id)), Updates.set("watchedLate", activityIds))
    }

    suspend fun deleteForProject(projectId: ObjectId) {
        collection.deleteMany(scoped(Filters.eq("projectId", projectId)))
    }

    /** False when another write made the project's schedule first (the unique index decides). */
    private suspend fun insert(schedule: ProjectSchedule): Boolean = try {
        collection.insertOne(schedule.toDocument())
        true
    } catch (e: MongoServerException) {
        if (ErrorCategory.fromErrorCode(e.code) != ErrorCategory.DUPLICATE_KEY) throw e
        false
    }

    private fun scoped(filter: Bson): Bson = Filters.and(Filters.eq("tenantId", tenantId), filter)

    companion object {
        const val COLLECTION = "building.schedules"
        private const val RETRIES = 3
    }
}

private fun Document.day(field: String): LocalDate? = getString(field)?.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

private fun Document.docs(field: String): List<Document> = getList(field, Document::class.java).orEmpty()

private fun Document.int(field: String): Int? = (get(field) as? Number)?.toInt()

private fun Document.objectId(field: String): ObjectId? = get(field, ObjectId::class.java)

private inline fun <reified E : Enum<E>> enumOr(value: String?, default: E): E =
    value?.let { raw -> enumValues<E>().firstOrNull { it.name == raw } } ?: default

private fun ProjectSchedule.toDocument(): Document = Document("_id", id)
    .append("tenantId", tenantId)
    .append("projectId", projectId)
    .append("start", start.toString())
    .append("workDays", calendar.workDays.map { it.isoDayNumber }.sorted())
    .append("holidays", calendar.holidays.map { it.toString() }.sorted())
    .append("activities", activities.map { it.toDocument() })
    .append("baselineAt", baselineAt?.toDate())
    .append("baselineBy", baselineBy)
    .append("watchedLate", watchedLate)
    .append("version", version)
    .append("createdAt", createdAt.toDate())
    .append("updatedAt", updatedAt.toDate())

private fun Activity.toDocument(): Document = Document("id", id)
    .append("code", code)
    .append("name", name)
    .append("group", group)
    .append("phaseId", phaseId)
    .append("durationDays", durationDays)
    .append("links", links.map { Document("predecessorId", it.predecessorId).append("type", it.type.name).append("lagDays", it.lagDays) })
    .append("startNoEarlierThan", startNoEarlierThan?.toString())
    .append("progressPct", progressPct)
    .append("zones", zones.map { Document("name", it.name).append("progressPct", it.progressPct) })
    .append("actualStart", actualStart?.toString())
    .append("actualFinish", actualFinish?.toString())
    .append("employeeId", employeeId)
    .append("supplierId", supplierId)
    .append("leadDays", leadDays)
    .append("notes", notes)
    .append("baseline", baseline?.let { Document("start", it.start.toString()).append("finish", it.finish.toString()) })

private fun Document.toSchedule() = ProjectSchedule(
    id = getObjectId("_id"),
    tenantId = getObjectId("tenantId"),
    projectId = getObjectId("projectId"),
    start = day("start") ?: LocalDate.fromEpochDays(0),
    calendar = WorkCalendar(
        workDays = getList("workDays", Number::class.java).orEmpty().mapNotNull { n -> DayOfWeek.entries.firstOrNull { it.isoDayNumber == n.toInt() } }.toSet()
            .ifEmpty { WorkCalendar.DEFAULT_WORK_DAYS },
        holidays = getList("holidays", String::class.java).orEmpty().mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.toSet(),
    ),
    activities = docs("activities").map { it.toActivity() },
    baselineAt = getDate("baselineAt")?.toInstantValue(),
    baselineBy = getString("baselineBy"),
    watchedLate = getList("watchedLate", String::class.java).orEmpty(),
    version = (get("version") as? Number)?.toLong() ?: 0,
    createdAt = getInstant("createdAt"),
    updatedAt = getInstant("updatedAt"),
)

private fun Document.toActivity() = Activity(
    id = getString("id").orEmpty(),
    code = getString("code").orEmpty(),
    name = getString("name").orEmpty(),
    group = getString("group"),
    phaseId = getString("phaseId"),
    durationDays = int("durationDays") ?: 1,
    links = docs("links").map {
        ActivityLink(it.getString("predecessorId").orEmpty(), enumOr(it.getString("type"), DependencyType.FS), it.int("lagDays") ?: 0)
    },
    startNoEarlierThan = day("startNoEarlierThan"),
    progressPct = int("progressPct") ?: 0,
    zones = docs("zones").map { ZoneProgress(it.getString("name").orEmpty(), it.int("progressPct") ?: 0) },
    actualStart = day("actualStart"),
    actualFinish = day("actualFinish"),
    employeeId = objectId("employeeId"),
    supplierId = objectId("supplierId"),
    leadDays = int("leadDays"),
    notes = getString("notes"),
    baseline = get("baseline", Document::class.java)?.let { b ->
        val start = b.day("start")
        val finish = b.day("finish")
        if (start != null && finish != null) ActivityBaseline(start, finish) else null
    },
)
