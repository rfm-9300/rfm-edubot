package com.rfm.edubot.building.api

import com.rfm.edubot.building.BuildingRecords
import com.rfm.edubot.building.WalkthroughCounts
import com.rfm.edubot.building.WalkthroughDraft
import com.rfm.edubot.building.model.DecidedVia
import com.rfm.edubot.building.model.IssueStatus
import com.rfm.edubot.building.model.Project
import com.rfm.edubot.building.model.SiteIssue
import com.rfm.edubot.building.model.Walkthrough
import com.rfm.edubot.crm.model.Client
import com.rfm.edubot.tenant.model.Tenant
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import org.bson.types.ObjectId

// Walkthroughs (snag lists) over HTTP, and the page a client follows a joint list from. On an edit an omitted field
// keeps what is stored and an empty string clears it.

@Serializable
internal data class WalkthroughRequest(
    /** `INTERNAL` or `JOINT`, chosen when the list is made. */
    val kind: String? = null,
    val title: String? = null,
    val date: String? = null,
    val participants: String? = null,
    val notes: String? = null,
) {
    fun toDraft() = WalkthroughDraft(kind, title, date, participants, notes)
}

/** Issues of the project to put on the list. */
@Serializable
internal data class WalkthroughItemsRequest(val issueIds: List<String> = emptyList())

/** What the client typed and chose on their page: [decision] is `ACCEPT` or `REOPEN` for the item [issueId]. */
@Serializable
internal data class SnagDecisionRequest(val issueId: String = "", val decision: String = "", val name: String = "", val note: String? = null)

@Serializable
internal data class SnagCountsDto(val total: Int, val open: Int, val fixed: Int, val closed: Int, val criticalOpen: Int, val overdue: Int, val done: Boolean)

@Serializable
internal data class WalkthroughDto(
    val id: String,
    val number: String,
    val projectId: String,
    val projectNumber: String,
    val projectName: String,
    val kind: String,
    val title: String,
    val date: String,
    val participants: String?,
    val notes: String?,
    val shared: Boolean,
    val sharedAt: String?,
    val sharedBy: String?,
    /** The secret of the client's address, on one list's record only. */
    val clientToken: String?,
    /** The project's client, on one list's record only: who the link is sent to. */
    val clientName: String?,
    val clientPhone: String?,
    val counts: SnagCountsDto,
    val createdBy: String,
    val createdAt: String,
    val updatedAt: String,
)

/** A project's walkthroughs, newest visit first, and its critical items not closed (with or without a list). */
@Serializable
internal data class WalkthroughListDto(val walkthroughs: List<WalkthroughDto>, val criticalOpen: List<IssueDto>)

@Serializable
internal data class WalkthroughDetailDto(val walkthrough: WalkthroughDto, val items: List<IssueDto>)

/** What a walkthrough changed: how many items moved onto it. */
@Serializable
internal data class MovedItemsDto(val moved: Int, val walkthrough: WalkthroughDto)

private fun WalkthroughCounts.dto() = SnagCountsDto(total, open, fixed, closed, criticalOpen, overdue, isDone)

internal fun Walkthrough.dto(project: Project?, items: List<SiteIssue>, today: LocalDate, withToken: Boolean = false, client: Client? = null) = WalkthroughDto(
    id = id.toHexString(),
    number = number,
    projectId = projectId.toHexString(),
    projectNumber = project?.number.orEmpty(),
    projectName = project?.name.orEmpty(),
    kind = kind.name,
    title = title,
    date = date.toString(),
    participants = participants,
    notes = notes,
    shared = isShared,
    sharedAt = sharedAt?.toString(),
    sharedBy = sharedBy,
    clientToken = clientToken.takeIf { withToken },
    clientName = client?.name,
    clientPhone = client?.phone,
    counts = WalkthroughCounts.of(items, today).dto(),
    createdBy = createdBy,
    createdAt = createdAt.toString(),
    updatedAt = updatedAt.toString(),
)

/** [list] as the team sees them, each with how many of its items are where. */
internal suspend fun BuildingRecords.walkthroughDtos(list: List<Walkthrough>, today: LocalDate, withToken: Boolean = false): List<WalkthroughDto> {
    if (list.isEmpty()) return emptyList()
    val projectsById = projects.byIds(list.map { it.projectId }).associateBy { it.id }
    val items = issues.forWalkthroughs(list.map { it.id }).groupBy { it.walkthroughId }
    return list.map { it.dto(projectsById[it.projectId], items[it.id].orEmpty(), today, withToken) }
}

internal suspend fun BuildingRecords.walkthroughList(projectId: ObjectId, today: LocalDate): WalkthroughListDto =
    WalkthroughListDto(walkthroughDtos(walkthroughs.forProject(projectId), today), issueDtos(issues.criticalOpen(projectId), today))

internal suspend fun BuildingRecords.walkthroughDetail(walkthrough: Walkthrough, today: LocalDate): WalkthroughDetailDto {
    val items = issues.forWalkthrough(walkthrough.id)
    val project = projects.findById(walkthrough.projectId)
    val client = project?.clientId?.let { clients.findByIds(listOf(it))[it] }
    return WalkthroughDetailDto(
        walkthrough.dto(project, items, today, withToken = true, client = client),
        issueDtos(items, today),
    )
}

// ── The client's page ───────────────────────────────────────────────────────────────────────────────────────

/** How many items of a joint list are where, as the client sees it: nothing about what the team marked critical. */
@Serializable
internal data class SharedSnagCountsDto(val total: Int, val open: Int, val fixed: Int, val closed: Int)

/**
 * One item as the client sees it: what was agreed, where, by when, how it stands and its photos, and their own last
 * answer. Never who is to fix it, how urgent the team thinks it is, or what the team wrote in its history.
 */
@Serializable
internal data class SharedSnagDto(
    val id: String,
    val number: String,
    val title: String,
    val description: String?,
    val location: String?,
    val status: String,
    val dueDate: String?,
    val overdue: Boolean,
    val photoIds: List<String>,
    /** The client's own answer, while it is the last thing that happened to the item: `ACCEPTED` or `REOPENED`. */
    val decision: String?,
    val decidedBy: String?,
    val decidedAt: String?,
    val decisionNote: String?,
)

@Serializable
internal data class SharedWalkthroughDto(
    val company: String,
    val hasLogo: Boolean,
    val locale: String,
    val projectNumber: String,
    val projectName: String,
    val address: String?,
    val number: String,
    val title: String,
    val date: String,
    val counts: SharedSnagCountsDto,
    val items: List<SharedSnagDto>,
)

/** The joint list as its client's page shows it. */
internal suspend fun BuildingRecords.sharedWalkthroughDto(walkthrough: Walkthrough, project: Project, tenant: Tenant, hasLogo: Boolean, today: LocalDate): SharedWalkthroughDto {
    val items = issues.forWalkthrough(walkthrough.id)
    val photosByIssue = photos.forIssues(items.map { it.id }).groupBy { it.issueId }
    val counts = WalkthroughCounts.of(items, today)
    return SharedWalkthroughDto(
        company = tenant.documentTemplate.companyName.ifBlank { tenant.name },
        hasLogo = hasLogo,
        locale = tenant.locale,
        projectNumber = project.number,
        projectName = project.name,
        address = project.address,
        number = walkthrough.number,
        title = walkthrough.title,
        date = walkthrough.date.toString(),
        counts = SharedSnagCountsDto(counts.total, counts.open, counts.fixed, counts.closed),
        items = items.map { it.sharedDto(photosByIssue[it.id].orEmpty().sortedBy { p -> p.takenAt ?: p.createdAt }.map { p -> p.id.toHexString() }, today) },
    )
}

private fun SiteIssue.sharedDto(photoIds: List<String>, today: LocalDate): SharedSnagDto {
    val last = history.lastOrNull()?.takeIf { it.via == DecidedVia.CLIENT_LINK }
    return SharedSnagDto(
        id = id.toHexString(),
        number = number,
        title = title,
        description = description,
        location = location,
        status = status.name,
        dueDate = dueDate?.toString(),
        overdue = isOverdue(today),
        photoIds = photoIds,
        decision = last?.let { if (it.to == IssueStatus.CLOSED) "ACCEPTED" else "REOPENED" },
        decidedBy = last?.by,
        decidedAt = last?.at?.toString(),
        decisionNote = last?.note,
    )
}
