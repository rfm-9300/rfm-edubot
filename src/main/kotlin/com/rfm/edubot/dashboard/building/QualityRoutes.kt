package com.rfm.edubot.dashboard.building

import com.rfm.edubot.building.api.CheckItemRequest
import com.rfm.edubot.building.api.CheckRequest
import com.rfm.edubot.building.api.CorrectionRequest
import com.rfm.edubot.building.api.NonConformityRequest
import com.rfm.edubot.building.api.TemplateRequest
import com.rfm.edubot.building.api.checkDto
import com.rfm.edubot.building.api.dto
import com.rfm.edubot.building.api.qualityList
import com.rfm.edubot.dashboard.DashboardDeps
import com.rfm.edubot.dashboard.DashboardFeature
import com.rfm.edubot.dashboard.DashboardModules
import com.rfm.edubot.http.idParam
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.route

/**
 * `/building/quality/templates`: the company's lists of points to inspect; `/building/projects/{id}/quality` and
 * `/building/quality/checks/{id}`: a project's checks, with the answer to each point, the signature that locks a
 * check, the correction (with its reason) that is the only way to change it afterwards, and the issue raised for a
 * non-conform point. They are a tab of the project's record and raise issues, so they need the Projects and the
 * Issues modules.
 */
internal object QualityRoutes : DashboardFeature(DashboardModules.PROJECTS, DashboardModules.SITE_ISSUES) {
    override fun Route.routes(deps: DashboardDeps) {
        route("/building") {
            get("/quality/templates") {
                val b = deps.building(call)
                call.respond(b.records.qualityTemplates.list().map { it.dto() })
            }
            post("/quality/templates") {
                val b = deps.building(call)
                call.respondOutcome(b.quality.createTemplate(call.receive<TemplateRequest>().toDraft(), b.stamp), HttpStatusCode.Created) { it.dto() }
            }
            patch("/quality/templates/{templateId}") {
                val b = deps.building(call)
                call.respondOutcome(b.quality.updateTemplate(call.idParam("templateId"), call.receive<TemplateRequest>().toDraft(), b.stamp)) { it.dto() }
            }
            delete("/quality/templates/{templateId}") {
                val b = deps.building(call)
                if (!b.quality.deleteTemplate(call.idParam("templateId"))) return@delete call.respond(HttpStatusCode.NotFound)
                call.respond(DeletedDto(true))
            }

            get("/projects/{id}/quality") {
                val b = deps.building(call)
                val id = call.idParam("id")
                b.records.projects.findById(id) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(b.records.qualityList(id))
            }
            post("/projects/{id}/quality") {
                val b = deps.building(call)
                val project = b.records.projects.findById(call.idParam("id")) ?: return@post call.respond(HttpStatusCode.NotFound)
                call.respondOutcome(b.quality.create(project.id, call.receive<CheckRequest>().toDraft(), b.stamp), HttpStatusCode.Created) {
                    b.records.checkDto(it, b.stamp.today)
                }
            }
            get("/quality/checks/{checkId}") {
                val b = deps.building(call)
                val check = b.records.qualityChecks.findById(call.idParam("checkId")) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(b.records.checkDto(check, b.stamp.today))
            }
            patch("/quality/checks/{checkId}") {
                val b = deps.building(call)
                call.respondOutcome(b.quality.update(call.idParam("checkId"), call.receive<CheckRequest>().toDraft(), b.stamp)) {
                    b.records.checkDto(it, b.stamp.today)
                }
            }
            // The answer to one point: its result and its note, saved as the inspector gives them.
            patch("/quality/checks/{checkId}/items/{itemId}") {
                val b = deps.building(call)
                val itemId = call.parameters["itemId"].orEmpty()
                call.respondOutcome(b.quality.answer(call.idParam("checkId"), itemId, call.receive<CheckItemRequest>().toDraft(), b.stamp)) {
                    b.records.checkDto(it, b.stamp.today)
                }
            }
            delete("/quality/checks/{checkId}") {
                val b = deps.building(call)
                call.respondOutcome(b.quality.delete(call.idParam("checkId"))) { DeletedDto(true) }
            }
            post("/quality/checks/{checkId}/sign-off") {
                val b = deps.building(call)
                call.respondOutcome(b.quality.signOff(call.idParam("checkId"), b.stamp)) { b.records.checkDto(it, b.stamp.today) }
            }
            post("/quality/checks/{checkId}/correct") {
                val b = deps.building(call)
                call.respondOutcome(b.quality.correct(call.idParam("checkId"), call.receive<CorrectionRequest>().toDraft(), b.stamp)) {
                    b.records.checkDto(it, b.stamp.today)
                }
            }
            post("/quality/checks/{checkId}/items/{itemId}/issue") {
                val b = deps.building(call)
                val itemId = call.parameters["itemId"].orEmpty()
                call.respondOutcome(
                    b.quality.raiseNonConformity(call.idParam("checkId"), itemId, call.receive<NonConformityRequest>().toDraft(), b.stamp),
                    HttpStatusCode.Created,
                ) { b.records.checkDto(it, b.stamp.today) }
            }
        }
    }
}
