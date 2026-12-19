package com.rfm.edubot.dashboard.building

import com.rfm.edubot.building.BuildingDocuments
import com.rfm.edubot.building.BuildingRecords
import com.rfm.edubot.building.Outcome
import com.rfm.edubot.building.PhotoStore
import com.rfm.edubot.building.Stamp
import com.rfm.edubot.building.WalkthroughRepository
import com.rfm.edubot.building.WalkthroughService
import com.rfm.edubot.building.api.SnagDecisionRequest
import com.rfm.edubot.building.api.sharedWalkthroughDto
import com.rfm.edubot.building.model.Project
import com.rfm.edubot.building.model.Walkthrough
import com.rfm.edubot.building.model.WalkthroughKind
import com.rfm.edubot.dashboard.settings.logoFile
import com.rfm.edubot.dashboard.settings.respondLogo
import com.rfm.edubot.events.Actor
import com.rfm.edubot.events.ActorContext
import com.rfm.edubot.events.ActorType
import com.rfm.edubot.persistence.MongoModule
import com.rfm.edubot.shared.SystemClock
import com.rfm.edubot.tenant.TenantRepository
import com.rfm.edubot.tenant.model.Tenant
import com.rfm.edubot.tenant.model.TenantStatus
import com.rfm.edubot.timesheets.zone
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.withContext
import kotlinx.datetime.toLocalDateTime
import org.bson.types.ObjectId

/**
 * The page a client follows a joint snag list from, without an account: `/app/share/snags/{token}`, beside the
 * project's page. It shows what was agreed (each item's text, place, day, state and photos) and lets them say, from
 * their own name, that a fixed item is right or that it is not. It never shows who is to fix an item, how urgent the
 * team thinks it is or what the team wrote about it, and it works while the company is active and the team shares
 * the list.
 */
internal fun Route.snagShareRoutes(mongo: MongoModule, tenants: TenantRepository, storagePath: () -> String) {
    class SharedList(val walkthrough: Walkthrough, val project: Project, val tenant: Tenant) {
        val records = BuildingRecords(mongo, tenant.id)

        suspend fun dto() = records.sharedWalkthroughDto(
            walkthrough, project, tenant, hasLogo = tenant.documentTemplate.logoFile() != null, today = SystemClock.now().toLocalDateTime(tenant.zone()).date,
        )
    }

    suspend fun ApplicationCall.sharedList(): SharedList? {
        val walkthrough = parameters["token"]?.let { WalkthroughRepository.byClientToken(mongo, it) }?.takeIf { it.kind == WalkthroughKind.JOINT }
        val tenant = walkthrough?.let { tenants.findById(it.tenantId) }?.takeIf { it.status == TenantStatus.ACTIVE }
        val project = tenant?.let { BuildingRecords(mongo, it.id).projects.findById(walkthrough.projectId) }
        if (walkthrough == null || tenant == null || project == null) {
            respond(HttpStatusCode.NotFound)
            return null
        }
        noIndex()
        response.header(HttpHeaders.CacheControl, "no-store")
        return SharedList(walkthrough, project, tenant)
    }

    get("/app/share/snags/{token}") {
        val html = this::class.java.classLoader.getResource("share/snags.html")?.readText() ?: return@get call.respond(HttpStatusCode.NotFound)
        call.noIndex()
        call.respondText(html, ContentType.Text.Html)
    }
    get("/app/share/snags/{token}/data") {
        val shared = call.sharedList() ?: return@get
        call.respond(shared.dto())
    }
    post("/app/share/snags/{token}/decision") {
        val shared = call.sharedList() ?: return@post
        val request = call.receive<SnagDecisionRequest>()
        val name = request.name.trim()
        val stamp = Stamp(name, SystemClock.now(), shared.tenant.zone())
        val outcome = withContext(ActorContext(Actor(ActorType.CLIENT, name = name.take(MAX_ACTOR_NAME)))) {
            WalkthroughService(shared.records)
                .decideByClient(shared.walkthrough.id, call.parameters["token"].orEmpty(), request.issueId, request.decision, request.name, request.note, call.linkProof(), stamp)
        }
        when (outcome) {
            is Outcome.Done -> call.respond(shared.dto())
            is Outcome.Refused -> call.respondRefused(outcome)
            Outcome.NotFound -> call.respond(HttpStatusCode.NotFound)
        }
    }
    // A photo of one of the list's items, and only of those.
    get("/app/share/snags/{token}/photos/{id}") {
        val shared = call.sharedList() ?: return@get
        val photo = call.parameters["id"]?.takeIf(ObjectId::isValid)?.let { shared.records.photos.findById(ObjectId(it)) }
            ?.takeIf { p -> p.issueId?.let { shared.records.issues.findById(it) }?.walkthroughId == shared.walkthrough.id }
            ?: return@get call.respond(HttpStatusCode.NotFound)
        val bytes = PhotoStore(storagePath).read(photo, thumb = call.request.queryParameters["size"] == "thumb") ?: return@get call.respond(HttpStatusCode.NotFound)
        call.response.header(HttpHeaders.CacheControl, "private, max-age=3600")
        call.respondBytes(bytes, ContentType.Image.JPEG)
    }
    // The client's copy of the list as it stands.
    get("/app/share/snags/{token}/pdf") {
        val shared = call.sharedList() ?: return@get
        val stamp = Stamp(shared.walkthrough.createdBy, SystemClock.now(), shared.tenant.zone())
        val template = shared.tenant.documentTemplate.withCompanyFallback(shared.tenant.name)
        val document = BuildingDocuments(shared.records, PhotoStore(storagePath)).walkthrough(shared.walkthrough, template, shared.tenant.locale, stamp)
            ?: return@get call.respond(HttpStatusCode.NotFound)
        call.respondPdf(document)
    }
    get("/app/share/snags/{token}/logo") {
        val shared = call.sharedList() ?: return@get
        call.respondLogo(shared.tenant.documentTemplate)
    }
}

private const val MAX_ACTOR_NAME = 160
