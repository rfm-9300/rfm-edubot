package com.rfm.edubot.dashboard.building

import com.rfm.edubot.building.Outcome
import com.rfm.edubot.building.WalkthroughWorkbook
import com.rfm.edubot.building.api.MovedItemsDto
import com.rfm.edubot.building.api.WalkthroughItemsRequest
import com.rfm.edubot.building.api.WalkthroughRequest
import com.rfm.edubot.building.api.walkthroughDetail
import com.rfm.edubot.building.api.walkthroughDtos
import com.rfm.edubot.building.api.walkthroughList
import com.rfm.edubot.dashboard.DashboardDeps
import com.rfm.edubot.dashboard.DashboardFeature
import com.rfm.edubot.dashboard.DashboardModules
import com.rfm.edubot.http.idParam
import io.ktor.http.ContentDisposition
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
 * `/building/projects/{id}/walkthroughs` and `/building/walkthroughs/{id}`: the snag lists of a project. A walkthrough
 * is a visit of the finished work that lists what is left to fix; its items are the project's issues. An internal one
 * is the team's, a joint one is agreed with the client, who can follow it and answer from a page of their own
 * (`/walkthroughs/{id}/share`). Each list exports as a PDF and a workbook. They are a tab of the project's record
 * and their items are issues, so they need the Projects and the Issues modules.
 */
internal object WalkthroughRoutes : DashboardFeature(DashboardModules.PROJECTS, DashboardModules.SITE_ISSUES) {
    override fun Route.routes(deps: DashboardDeps) {
        route("/building") {
            get("/projects/{id}/walkthroughs") {
                val b = deps.building(call)
                val id = call.idParam("id")
                b.records.projects.findById(id) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(b.records.walkthroughList(id, b.stamp.today))
            }
            post("/projects/{id}/walkthroughs") {
                val b = deps.building(call)
                val project = b.records.projects.findById(call.idParam("id")) ?: return@post call.respond(HttpStatusCode.NotFound)
                call.respondOutcome(b.walkthroughs.create(project.id, call.receive<WalkthroughRequest>().toDraft(), b.stamp), HttpStatusCode.Created) {
                    b.records.walkthroughDetail(it, b.stamp.today)
                }
            }
            get("/walkthroughs/{id}") {
                val b = deps.building(call)
                val walkthrough = b.records.walkthroughs.findById(call.idParam("id")) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(b.records.walkthroughDetail(walkthrough, b.stamp.today))
            }
            patch("/walkthroughs/{id}") {
                val b = deps.building(call)
                call.respondOutcome(b.walkthroughs.update(call.idParam("id"), call.receive<WalkthroughRequest>().toDraft(), b.stamp)) {
                    b.records.walkthroughDetail(it, b.stamp.today)
                }
            }
            delete("/walkthroughs/{id}") {
                val b = deps.building(call)
                call.respondOutcome(b.walkthroughs.delete(call.idParam("id"), b.stamp)) { DeletedDto(true) }
            }
            // Puts issues the project already has on this list.
            post("/walkthroughs/{id}/items") {
                val b = deps.building(call)
                val id = call.idParam("id")
                when (val outcome = b.walkthroughs.addItems(id, call.receive<WalkthroughItemsRequest>().issueIds, b.stamp)) {
                    is Outcome.Done -> {
                        val walkthrough = b.records.walkthroughs.findById(id) ?: return@post call.respond(HttpStatusCode.NotFound)
                        call.respond(MovedItemsDto(outcome.value, b.records.walkthroughDtos(listOf(walkthrough), b.stamp.today, withToken = true).single()))
                    }
                    is Outcome.Refused -> call.respondRefused(outcome)
                    Outcome.NotFound -> call.respond(HttpStatusCode.NotFound)
                }
            }

            // The client's page of a joint list: turned on (once), renewed, turned off.
            post("/walkthroughs/{id}/share") {
                val b = deps.building(call)
                call.respondOutcome(b.walkthroughs.share(call.idParam("id"), b.stamp)) { b.records.walkthroughDetail(it, b.stamp.today) }
            }
            post("/walkthroughs/{id}/share/rotate") {
                val b = deps.building(call)
                call.respondOutcome(b.walkthroughs.rotate(call.idParam("id"), b.stamp)) { b.records.walkthroughDetail(it, b.stamp.today) }
            }
            delete("/walkthroughs/{id}/share") {
                val b = deps.building(call)
                call.respondOutcome(b.walkthroughs.stopSharing(call.idParam("id"), b.stamp)) { b.records.walkthroughDetail(it, b.stamp.today) }
            }

            get("/walkthroughs/{id}/pdf") {
                val b = deps.building(call)
                val document = b.documents.walkthrough(call.idParam("id"), b.template, b.tenant.locale, b.stamp) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respondPdf(document)
            }
            get("/walkthroughs/{id}/xlsx") {
                val b = deps.building(call)
                val document = b.documents.walkthroughWorkbook(call.idParam("id"), b.tenant.locale, b.stamp) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.response.header(HttpHeaders.ContentDisposition, ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, document.fileName).toString())
                call.respondBytes(document.bytes, ContentType.parse(WalkthroughWorkbook.CONTENT_TYPE))
            }
        }
    }
}
