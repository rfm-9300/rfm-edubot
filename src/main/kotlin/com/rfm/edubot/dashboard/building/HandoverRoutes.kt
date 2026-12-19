package com.rfm.edubot.dashboard.building

import com.rfm.edubot.building.api.HandoverRequest
import com.rfm.edubot.building.api.HandoverSignRequest
import com.rfm.edubot.building.api.handoverDto
import com.rfm.edubot.building.api.handoverList
import com.rfm.edubot.dashboard.DashboardDeps
import com.rfm.edubot.dashboard.DashboardFeature
import com.rfm.edubot.dashboard.DashboardModules
import com.rfm.edubot.dashboard.isAdmin
import com.rfm.edubot.http.ErrorBody
import com.rfm.edubot.http.idParam
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.route

/**
 * `/building/projects/{id}/handovers` and `/building/handovers/{id}`: handing a project's work to the client. A handover
 * is a draft the team writes and then signs on the screen (`/sign`): the client's representative draws their signature,
 * the company's side signs too, and the record is locked for good. Signing is refused while the project has a critical
 * issue open, unless an administrator gives a reason. It is a tab of the project's record, so it needs the Projects module.
 */
internal object HandoverRoutes : DashboardFeature(DashboardModules.PROJECTS) {
    override fun Route.routes(deps: DashboardDeps) {
        route("/building") {
            get("/projects/{id}/handovers") {
                val b = deps.building(call)
                val id = call.idParam("id")
                b.records.projects.findById(id) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(b.records.handoverList(id, b.stamp.today, canOverride = b.ctx.isAdmin()))
            }
            post("/projects/{id}/handovers") {
                val b = deps.building(call)
                val project = b.records.projects.findById(call.idParam("id")) ?: return@post call.respond(HttpStatusCode.NotFound)
                call.respondOutcome(b.handovers.create(project.id, call.receive<HandoverRequest>().toDraft(), b.stamp), HttpStatusCode.Created) { b.records.handoverDto(it) }
            }
            get("/handovers/{id}") {
                val b = deps.building(call)
                val handover = b.records.handovers.findById(call.idParam("id")) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(b.records.handoverDto(handover))
            }
            patch("/handovers/{id}") {
                val b = deps.building(call)
                call.respondOutcome(b.handovers.update(call.idParam("id"), call.receive<HandoverRequest>().toDraft(), b.stamp)) { b.records.handoverDto(it) }
            }
            delete("/handovers/{id}") {
                val b = deps.building(call)
                call.respondOutcome(b.handovers.delete(call.idParam("id"))) { DeletedDto(true) }
            }
            post("/handovers/{id}/sign") {
                val b = deps.building(call)
                val request = call.receive<HandoverSignRequest>()
                // Handing the work over with critical items open is an administrator's decision on the record; nobody else sends a reason.
                if (!request.overrideReason.isNullOrBlank() && !b.ctx.isAdmin()) return@post call.respond(HttpStatusCode.Forbidden, ErrorBody("not_allowed"))
                call.respondOutcome(b.handovers.sign(call.idParam("id"), request.toSigning(), call.linkProof(), b.stamp)) { b.records.handoverDto(it) }
            }
            get("/handovers/{id}/pdf") {
                val b = deps.building(call)
                val document = b.documents.handover(call.idParam("id"), b.template, b.tenant.locale, b.stamp) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respondPdf(document)
            }
            // A drawn signature, `client` or `company`: only once the handover is signed.
            get("/handovers/{id}/signature/{who}") {
                val b = deps.building(call)
                val signature = b.records.handovers.findById(call.idParam("id"))?.signature ?: return@get call.respond(HttpStatusCode.NotFound)
                val image = when (call.parameters["who"]) {
                    "client" -> signature.clientImage
                    "company" -> signature.companyImage
                    else -> null
                } ?: return@get call.respond(HttpStatusCode.NotFound)
                call.response.header(HttpHeaders.CacheControl, "private, no-store")
                call.response.header("X-Content-Type-Options", "nosniff")
                call.respondBytes(image.png, ContentType.Image.PNG)
            }
        }
    }
}
