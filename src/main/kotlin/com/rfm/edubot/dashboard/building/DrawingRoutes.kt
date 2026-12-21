package com.rfm.edubot.dashboard.building

import com.rfm.edubot.building.DrawingDraft
import com.rfm.edubot.building.DrawingStore
import com.rfm.edubot.building.RevisionDraft
import com.rfm.edubot.building.api.DrawingRequest
import com.rfm.edubot.building.api.drawingsDto
import com.rfm.edubot.building.api.dto
import com.rfm.edubot.dashboard.DashboardDeps
import com.rfm.edubot.dashboard.DashboardFeature
import com.rfm.edubot.dashboard.DashboardModules
import com.rfm.edubot.http.ErrorBody
import com.rfm.edubot.http.idParam
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.http.content.LocalPathContent
import io.ktor.server.request.receive
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlin.coroutines.cancellation.CancellationException

/**
 * `/building/projects/{id}/drawings` and `/building/drawings/{id}`: a project's drawings (plans, sections, site surveys,
 * building models) and every revision of each. A file is a PDF, a PNG, a JPEG, a DXF, a DWG or an IFC of at most
 * [DrawingStore.MAX_BYTES], told apart by its first bytes; the dashboard shows it in two or three dimensions. It is a tab
 * of the project's record, so it needs the Projects module.
 */
internal object DrawingRoutes : DashboardFeature(DashboardModules.PROJECTS) {
    override fun Route.routes(deps: DashboardDeps) {
        route("/building") {
            get("/projects/{id}/drawings") {
                val b = deps.building(call)
                val project = b.records.projects.findById(call.idParam("id")) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(drawingsDto(b.records.drawings.forProject(project.id)))
            }
            post("/projects/{id}/drawings") {
                val b = deps.building(call)
                val project = b.records.projects.findById(call.idParam("id")) ?: return@post call.respond(HttpStatusCode.NotFound)
                val form = call.receiveDrawingForm(b.drawingStore, b.tenant.slug) ?: return@post
                val draft = DrawingDraft(code = form.fields["code"], title = form.fields["title"], discipline = form.fields["discipline"], notes = form.fields["notes"])
                call.respondOutcome(b.drawings.create(project.id, draft, form.revision(), form.incoming, b.tenant.slug, b.stamp), HttpStatusCode.Created) { it.dto() }
            }
            patch("/drawings/{drawingId}") {
                val b = deps.building(call)
                call.respondOutcome(b.drawings.update(call.idParam("drawingId"), call.receive<DrawingRequest>().toDraft(), b.stamp)) { it.dto() }
            }
            delete("/drawings/{drawingId}") {
                val b = deps.building(call)
                b.drawings.delete(call.idParam("drawingId")) ?: return@delete call.respond(HttpStatusCode.NotFound)
                call.respond(DeletedDto(true))
            }
            post("/drawings/{drawingId}/revisions") {
                val b = deps.building(call)
                val id = call.idParam("drawingId")
                b.records.drawings.findById(id) ?: return@post call.respond(HttpStatusCode.NotFound)
                val form = call.receiveDrawingForm(b.drawingStore, b.tenant.slug) ?: return@post
                call.respondOutcome(b.drawings.addRevision(id, form.revision(), form.incoming, b.tenant.slug, b.stamp), HttpStatusCode.Created) { it.dto() }
            }
            delete("/drawings/{drawingId}/revisions/{revisionId}") {
                val b = deps.building(call)
                call.respondOutcome(b.drawings.deleteRevision(call.idParam("drawingId"), call.idParam("revisionId"), b.stamp)) { it.dto() }
            }
            // The file of one revision, streamed from the disk: a building's model is too large to read into memory.
            get("/drawings/{drawingId}/revisions/{revisionId}/file") {
                val b = deps.building(call)
                val revisionId = call.idParam("revisionId")
                val revision = b.records.drawings.findById(call.idParam("drawingId"))?.revisions?.firstOrNull { it.id == revisionId }
                    ?: return@get call.respond(HttpStatusCode.NotFound)
                val path = b.drawings.path(revision.file) ?: return@get call.respond(HttpStatusCode.NotFound)
                val disposition = if (revision.format.inline) ContentDisposition.Inline else ContentDisposition.Attachment
                call.response.header(HttpHeaders.ContentDisposition, disposition.withParameter(ContentDisposition.Parameters.FileName, revision.file.name).toString())
                call.response.header(HttpHeaders.CacheControl, "private, no-store")
                // The type came from the file's first bytes when it was uploaded; the browser must not guess another.
                call.response.header("X-Content-Type-Options", "nosniff")
                call.respond(LocalPathContent(path, ContentType.parse(revision.format.contentType)))
            }
        }
    }
}

/** What a drawing's form sends: its fields, and the file that arrived (none when the form had no file). */
internal class DrawingForm(val fields: Map<String, String>, val incoming: DrawingStore.Incoming?) {
    fun revision() = RevisionDraft(label = fields["label"], note = fields["note"])
}

/** Room the form's other fields and the multipart boundaries take beside the file. */
private const val FORM_OVERHEAD = 256 * 1024
private const val MAX_FIELDS = 20

/**
 * The drawing the browser sends as a multipart form: its fields, and the `file` part, streamed to disk as it arrives.
 * Null after answering why not: too large (413), not a drawing (415) or not a form at all (400). A body that says it is
 * larger than any file can be is refused before it is read.
 */
internal suspend fun ApplicationCall.receiveDrawingForm(store: DrawingStore, companySlug: String): DrawingForm? {
    val declared = request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
    if (declared != null && declared > DrawingStore.MAX_BYTES + FORM_OVERHEAD) {
        respond(HttpStatusCode.PayloadTooLarge, ErrorBody("file_too_large"))
        return null
    }
    var received: DrawingStore.Received? = null
    val fields = mutableMapOf<String, String>()
    try {
        receiveMultipart(formFieldLimit = DrawingStore.MAX_BYTES + FORM_OVERHEAD).forEachPart { part ->
            when (part) {
                is PartData.FileItem -> if (part.name == "file" && received == null) {
                    received = store.receive(companySlug, part.provider().toInputStream(), part.originalFileName)
                }
                is PartData.FormItem -> if (fields.size < MAX_FIELDS) fields[part.name.orEmpty()] = part.value
                else -> Unit
            }
            part.dispose()
        }
    } catch (e: CancellationException) {
        (received as? DrawingStore.Received.Ok)?.let { store.discard(it.incoming) }
        throw e
    } catch (e: Exception) {
        (received as? DrawingStore.Received.Ok)?.let { store.discard(it.incoming) }
        // The multipart reader refuses a part over its limit with an IOException; anything else is a malformed body.
        if (e.message?.contains("limit", ignoreCase = true) == true) respond(HttpStatusCode.PayloadTooLarge, ErrorBody("file_too_large"))
        else respond(HttpStatusCode.BadRequest, ErrorBody("invalid_request"))
        return null
    }
    return when (val result = received) {
        DrawingStore.Received.TooLarge -> null.also { respond(HttpStatusCode.PayloadTooLarge, ErrorBody("file_too_large")) }
        DrawingStore.Received.Unsupported -> null.also { respond(HttpStatusCode.UnsupportedMediaType, ErrorBody("file_type")) }
        is DrawingStore.Received.Ok -> DrawingForm(fields, result.incoming)
        DrawingStore.Received.Empty, null -> DrawingForm(fields, null)
    }
}
