package com.rfm.edubot.dashboard.building

import com.rfm.edubot.building.api.MeetingRequest
import com.rfm.edubot.building.api.TaskRequest
import com.rfm.edubot.building.api.meetingDtos
import com.rfm.edubot.building.api.taskDtos
import com.rfm.edubot.building.api.taskList
import com.rfm.edubot.dashboard.DashboardDeps
import com.rfm.edubot.dashboard.DashboardFeature
import com.rfm.edubot.dashboard.DashboardModules
import com.rfm.edubot.http.idParam
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.request.receiveNullable
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.route

/**
 * `/building/projects/{id}/tasks` and `/building/tasks/{id}`: what people owe a project, with an owner, a day and a
 * priority; and `/building/projects/{id}/meetings` and `/building/meetings/{id}`: the minutes of its meetings, whose
 * decisions turn into tasks with one request. They are tabs of the project's record, so they follow the projects module.
 */
internal object TaskRoutes : DashboardFeature(DashboardModules.PROJECTS) {
    override fun Route.routes(deps: DashboardDeps) {
        route("/building") {
            get("/projects/{id}/tasks") {
                val b = deps.building(call)
                val id = call.idParam("id")
                b.records.projects.findById(id) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(b.records.taskList(id, b.stamp.today))
            }
            post("/projects/{id}/tasks") {
                val b = deps.building(call)
                val project = b.records.projects.findById(call.idParam("id")) ?: return@post call.respond(HttpStatusCode.NotFound)
                call.respondOutcome(b.tasks.create(project.id, call.receive<TaskRequest>().toDraft(), b.stamp), HttpStatusCode.Created) {
                    b.records.taskDtos(listOf(it), b.stamp.today).single()
                }
            }
            get("/tasks/{taskId}") {
                val b = deps.building(call)
                val task = b.records.tasks.findById(call.idParam("taskId")) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(b.records.taskDtos(listOf(task), b.stamp.today).single())
            }
            patch("/tasks/{taskId}") {
                val b = deps.building(call)
                val id = call.idParam("taskId")
                call.respondOutcome(b.tasks.update(id, call.receive<TaskRequest>().toDraft(), b.stamp)) {
                    b.records.taskDtos(listOf(it), b.stamp.today).single()
                }
            }
            delete("/tasks/{taskId}") {
                val b = deps.building(call)
                if (!b.tasks.delete(call.idParam("taskId"))) return@delete call.respond(HttpStatusCode.NotFound)
                call.respond(DeletedDto(true))
            }

            get("/projects/{id}/meetings") {
                val b = deps.building(call)
                val id = call.idParam("id")
                b.records.projects.findById(id) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(b.records.meetingDtos(b.records.meetings.forProject(id), b.stamp.today))
            }
            post("/projects/{id}/meetings") {
                val b = deps.building(call)
                val project = b.records.projects.findById(call.idParam("id")) ?: return@post call.respond(HttpStatusCode.NotFound)
                call.respondOutcome(b.meetings.create(project.id, call.receive<MeetingRequest>().toDraft(), b.stamp), HttpStatusCode.Created) {
                    b.records.meetingDtos(listOf(it), b.stamp.today).single()
                }
            }
            get("/meetings/{meetingId}") {
                val b = deps.building(call)
                val meeting = b.records.meetings.findById(call.idParam("meetingId")) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(b.records.meetingDtos(listOf(meeting), b.stamp.today).single())
            }
            patch("/meetings/{meetingId}") {
                val b = deps.building(call)
                val id = call.idParam("meetingId")
                call.respondOutcome(b.meetings.update(id, call.receive<MeetingRequest>().toDraft(), b.stamp)) {
                    b.records.meetingDtos(listOf(it), b.stamp.today).single()
                }
            }
            delete("/meetings/{meetingId}") {
                val b = deps.building(call)
                if (!b.meetings.delete(call.idParam("meetingId"))) return@delete call.respond(HttpStatusCode.NotFound)
                call.respond(DeletedDto(true))
            }
            // The decision's task: an owner, a day and a priority are optional, the decision's words are its title.
            post("/meetings/{meetingId}/decisions/{decisionId}/task") {
                val b = deps.building(call)
                val id = call.idParam("meetingId")
                val draft = (call.receiveNullable<TaskRequest>() ?: TaskRequest()).toDraft()
                call.respondOutcome(b.meetings.taskFromDecision(id, call.parameters["decisionId"].orEmpty(), draft, b.stamp), HttpStatusCode.Created) {
                    b.records.taskDtos(listOf(it), b.stamp.today).single()
                }
            }
        }
    }
}
