package com.rfm.edubot.dashboard.building

import com.rfm.edubot.building.ImportMode
import com.rfm.edubot.building.ScheduleFormat
import com.rfm.edubot.building.api.ActivityProgressRequest
import com.rfm.edubot.building.api.ActivityRequest
import com.rfm.edubot.building.api.ScheduleCalendarRequest
import com.rfm.edubot.building.api.scheduleDto
import com.rfm.edubot.building.Outcome
import com.rfm.edubot.dashboard.DashboardDeps
import com.rfm.edubot.dashboard.DashboardFeature
import com.rfm.edubot.dashboard.DashboardModules
import com.rfm.edubot.http.ApiErrors
import com.rfm.edubot.http.ErrorBody
import com.rfm.edubot.http.enumValue
import com.rfm.edubot.http.idParam
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray

/**
 * `/building/projects/{id}/schedule`: the plan of a project. Activities with their logic, how far each is, the days the
 * company works, the baseline, and plans in and out as Project XML or Excel. Every write answers with the plan
 * recomputed, so the page never works out a date itself.
 */
internal object ScheduleRoutes : DashboardFeature(DashboardModules.PROJECTS) {
    /** A plan file: 2 000 activities in Excel or Project XML come to a few megabytes. */
    private const val MAX_PLAN_BYTES = 8 * 1024 * 1024

    override fun Route.routes(deps: DashboardDeps) {
        route("/building/projects/{id}/schedule") {
            get {
                val b = deps.building(call)
                call.respondOutcome(b.schedule.view(call.idParam("id"), b.stamp)) { b.records.scheduleDto(it) }
            }
            put("/calendar") {
                val b = deps.building(call)
                val id = call.idParam("id")
                call.respondOutcome(b.schedule.setCalendar(id, call.receive<ScheduleCalendarRequest>().toDraft(), b.stamp)) { b.records.scheduleDto(it) }
            }
            post("/activities") {
                val b = deps.building(call)
                val id = call.idParam("id")
                call.respondOutcome(b.schedule.addActivity(id, call.receive<ActivityRequest>().toDraft(), b.stamp), HttpStatusCode.Created) { b.records.scheduleDto(it) }
            }
            patch("/activities/{activityId}") {
                val b = deps.building(call)
                val id = call.idParam("id")
                val draft = call.receive<ActivityRequest>().toDraft()
                call.respondOutcome(b.schedule.updateActivity(id, call.parameters["activityId"].orEmpty(), draft, b.stamp)) { b.records.scheduleDto(it) }
            }
            delete("/activities/{activityId}") {
                val b = deps.building(call)
                val id = call.idParam("id")
                call.respondOutcome(b.schedule.deleteActivity(id, call.parameters["activityId"].orEmpty(), b.stamp)) { b.records.scheduleDto(it) }
            }
            post("/activities/{activityId}/progress") {
                val b = deps.building(call)
                val id = call.idParam("id")
                val draft = call.receive<ActivityProgressRequest>().toDraft()
                call.respondOutcome(b.schedule.setProgress(id, call.parameters["activityId"].orEmpty(), draft, b.stamp)) { b.records.scheduleDto(it) }
            }
            post("/baseline") {
                val b = deps.building(call)
                call.respondOutcome(b.schedule.fixBaseline(call.idParam("id"), b.stamp)) { b.records.scheduleDto(it) }
            }
            delete("/baseline") {
                val b = deps.building(call)
                call.respondOutcome(b.schedule.clearBaseline(call.idParam("id"), b.stamp)) { b.records.scheduleDto(it) }
            }
            post("/import") {
                val b = deps.building(call)
                val id = call.idParam("id")
                val mode = call.request.queryParameters["mode"]?.let { enumValue<ImportMode>(it.uppercase(), "mode", ApiErrors.INVALID_REQUEST) } ?: ImportMode.REPLACE
                val file = call.receivePlanFile(MAX_PLAN_BYTES) ?: return@post
                call.respondOutcome(b.schedule.importFile(id, file, mode, b.stamp)) { b.records.scheduleDto(it.view, it.warnings) }
            }
            get("/export") {
                val b = deps.building(call)
                val id = call.idParam("id")
                val format = enumValue<ScheduleFormat>(call.request.queryParameters["format"].orEmpty().uppercase(), "format", ApiErrors.INVALID_REQUEST)
                when (val outcome = b.schedule.export(id, format, b.tenant.locale, b.stamp)) {
                    is Outcome.Done -> {
                        val file = outcome.value
                        call.response.header(HttpHeaders.ContentDisposition, ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, file.fileName).toString())
                        call.respondBytes(file.bytes, ContentType.parse(file.contentType))
                    }
                    is Outcome.Refused -> call.respondRefused(outcome)
                    Outcome.NotFound -> call.respond(HttpStatusCode.NotFound)
                }
            }
        }
    }
}

/**
 * The plan file the browser uploads, as the `file` part; or null after answering why not: larger than [limit] (413) or
 * missing (400). What is in it is the service's to judge.
 */
private suspend fun ApplicationCall.receivePlanFile(limit: Int): ByteArray? {
    var file: ByteArray? = null
    var tooLarge = false
    receiveMultipart().forEachPart { part ->
        if (part is PartData.FileItem && part.name == "file" && file == null) {
            val bytes = part.provider().readRemaining(limit + 1L).readByteArray()
            if (bytes.size > limit) tooLarge = true else file = bytes
        }
        part.dispose()
    }
    if (tooLarge) {
        respond(HttpStatusCode.PayloadTooLarge, ErrorBody(ApiErrors.PAYLOAD_TOO_LARGE))
        return null
    }
    val bytes = file?.takeIf { it.isNotEmpty() }
    if (bytes == null) respond(HttpStatusCode.BadRequest, ErrorBody("no_file"))
    return bytes
}
