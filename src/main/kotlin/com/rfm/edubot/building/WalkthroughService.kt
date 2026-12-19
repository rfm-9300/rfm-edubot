package com.rfm.edubot.building

import com.rfm.edubot.building.model.DecidedVia
import com.rfm.edubot.building.model.IssueEvent
import com.rfm.edubot.building.model.IssueStatus
import com.rfm.edubot.building.model.LinkProof
import com.rfm.edubot.building.model.SiteIssue
import com.rfm.edubot.building.model.Walkthrough
import com.rfm.edubot.building.model.WalkthroughKind
import com.rfm.edubot.dashboard.DashboardModules
import com.rfm.edubot.events.SubjectRef
import com.rfm.edubot.events.SubjectTypes
import com.rfm.edubot.notifications.NotificationAudience
import com.rfm.edubot.notifications.NotificationKinds
import kotlinx.datetime.LocalDate
import org.bson.types.ObjectId

/**
 * How many of a snag list's items are where: [open] still to fix (or being fixed), [fixed] said to be fixed and
 * waiting for someone to check them, [closed] checked. [criticalOpen] counts the critical items not closed, which
 * stand in the way of handing the work over; [overdue] the open ones past their day.
 */
data class WalkthroughCounts(val total: Int, val open: Int, val fixed: Int, val closed: Int, val criticalOpen: Int, val overdue: Int) {
    /** Every item is closed, and there is at least one. */
    val isDone: Boolean get() = total > 0 && closed == total

    companion object {
        fun of(items: List<SiteIssue>, today: LocalDate) = WalkthroughCounts(
            total = items.size,
            open = items.count { it.isOpen },
            fixed = items.count { it.status == IssueStatus.RESOLVED },
            closed = items.count { it.status == IssueStatus.CLOSED },
            criticalOpen = items.count { it.blocksHandover },
            overdue = items.count { it.isOverdue(today) },
        )
    }
}

/**
 * Walkthroughs: visits of a project's work that list what is left to fix. An internal list is the team's; a joint
 * list is the one agreed with the client, which the team can put on a page the client follows from a link and where
 * they say, item by item, that a fix is right or that it is not.
 */
class WalkthroughService(private val records: BuildingRecords) {
    suspend fun create(projectId: ObjectId?, draft: WalkthroughDraft, stamp: Stamp): Outcome<Walkthrough> {
        val project = projectId?.let { records.projects.findById(it) } ?: return invalid("project_not_found")
        val kind = draft.kind?.let { enumOf<WalkthroughKind>(it) ?: return invalid("invalid_kind", "kind") } ?: WalkthroughKind.INTERNAL
        val base = Walkthrough(
            tenantId = records.tenantId, projectId = project.id, number = "", kind = kind, title = "", date = stamp.today,
            createdBy = stamp.who, createdAt = stamp.now, updatedAt = stamp.now,
        )
        val walkthrough = walkthroughFrom(draft, base).orElse { return it.refused() }
        if (walkthrough.title.isBlank()) return invalid("title_required", "title")
        val stored = walkthrough.copy(number = records.walkthroughs.nextNumber())
        records.walkthroughs.insert(stored)
        return Outcome.Done(stored)
    }

    suspend fun update(id: ObjectId, draft: WalkthroughDraft, stamp: Stamp): Outcome<Walkthrough> {
        val walkthrough = records.walkthroughs.findById(id) ?: return Outcome.NotFound
        if (draft.kind != null && enumOf<WalkthroughKind>(draft.kind) != walkthrough.kind) return conflict("kind_locked", "kind")
        val edited = walkthroughFrom(draft, walkthrough.copy(updatedAt = stamp.now)).orElse { return it.refused() }
        return records.walkthroughs.replace(walkthrough, edited)?.let { Outcome.Done(it) } ?: conflict("conflict")
    }

    /** The list goes; its items stay on the project as issues, and a page for the client stops. */
    suspend fun delete(id: ObjectId, stamp: Stamp): Outcome<Unit> {
        val walkthrough = records.walkthroughs.findById(id) ?: return Outcome.NotFound
        records.issues.detachWalkthrough(walkthrough.id, stamp.now)
        if (!records.walkthroughs.delete(walkthrough.id)) return Outcome.NotFound
        if (walkthrough.isShared) records.projects.findById(walkthrough.projectId)?.let { records.events.walkthroughShareChanged(it, walkthrough, ShareActions.OFF) }
        return Outcome.Done(Unit)
    }

    /** Turns the client's page for a joint list on (once: a second call finds it on). */
    suspend fun share(id: ObjectId, stamp: Stamp): Outcome<Walkthrough> {
        val walkthrough = records.walkthroughs.findById(id) ?: return Outcome.NotFound
        if (walkthrough.kind != WalkthroughKind.JOINT) return conflict("internal_list")
        if (walkthrough.isShared) return Outcome.Done(walkthrough)
        return setToken(walkthrough, secretToken(), stamp, ShareActions.ON)
    }

    /** A new address for the same page; whoever had the old one can't open it any more. */
    suspend fun rotate(id: ObjectId, stamp: Stamp): Outcome<Walkthrough> {
        val walkthrough = records.walkthroughs.findById(id) ?: return Outcome.NotFound
        if (!walkthrough.isShared) return conflict("not_shared")
        return setToken(walkthrough, secretToken(), stamp, ShareActions.ROTATED)
    }

    suspend fun stopSharing(id: ObjectId, stamp: Stamp): Outcome<Walkthrough> {
        val walkthrough = records.walkthroughs.findById(id) ?: return Outcome.NotFound
        if (!walkthrough.isShared) return Outcome.Done(walkthrough)
        return setToken(walkthrough, null, stamp, ShareActions.OFF)
    }

    private suspend fun setToken(walkthrough: Walkthrough, token: String?, stamp: Stamp, action: String): Outcome<Walkthrough> {
        val stored = records.walkthroughs.setToken(walkthrough, token, stamp.who, stamp.now) ?: return conflict("conflict")
        records.projects.findById(stored.projectId)?.let { records.events.walkthroughShareChanged(it, stored, action) }
        return Outcome.Done(stored)
    }

    /**
     * Puts issues the project already has on [id]'s list: what the site director found before the visit, or an item
     * of the internal list that was agreed with the client. An item is on one list, so it leaves the one it was on.
     * Returns how many moved. Nothing moves unless every id is one of the project's issues.
     */
    suspend fun addItems(id: ObjectId, issueIds: List<String>, stamp: Stamp): Outcome<Int> {
        val walkthrough = records.walkthroughs.findById(id) ?: return Outcome.NotFound
        val project = records.projects.findById(walkthrough.projectId) ?: return Outcome.NotFound
        val ids = issueIds.map { objectIdOrNull(it.trim()) ?: return invalid("issue_not_found", "issueIds") }.distinct()
        if (ids.isEmpty()) return invalid("no_items", "issueIds")
        if (ids.size > MAX_MOVE) return invalid("too_many_items", "issueIds")
        val issues = records.issues.byIds(ids)
        if (issues.size != ids.size || issues.values.any { it.projectId != project.id }) return invalid("issue_not_found", "issueIds")
        var moved = 0
        for (issue in issues.values.filter { it.walkthroughId != walkthrough.id }) {
            val stored = records.issues.replace(issue, issue.copy(walkthroughId = walkthrough.id, updatedAt = stamp.now)) ?: return conflict("conflict")
            records.events.issueUpdated(stored, project)
            moved++
        }
        return Outcome.Done(moved)
    }

    /**
     * The client, from the page of a joint list, said that a fixed item of it is right ([ACCEPT]: it closes) or that
     * it still is not, or has come back ([REOPEN]: it opens again, with what they say is wrong), in the [name] they
     * typed, [proof] where it came from. Anything else about an item is the team's. The team hears it on the bell.
     */
    suspend fun decideByClient(
        walkthroughId: ObjectId, token: String, issueId: String, decision: String, name: String, note: String?, proof: LinkProof?, stamp: Stamp,
    ): Outcome<SiteIssue> {
        val walkthrough = records.walkthroughs.findById(walkthroughId)?.takeIf { it.clientToken == token && it.kind == WalkthroughKind.JOINT } ?: return Outcome.NotFound
        val issue = objectIdOrNull(issueId.trim())?.let { records.issues.findById(it) }?.takeIf { it.walkthroughId == walkthrough.id } ?: return Outcome.NotFound
        val accepts = when (decision.trim().uppercase()) {
            ACCEPT -> true
            REOPEN -> false
            else -> return invalid("invalid_decision", "decision")
        }
        val words = when (val typed = linkWords(name, note)) {
            is Outcome.Done -> typed.value
            is Outcome.Refused -> return typed
            Outcome.NotFound -> return Outcome.NotFound
        }
        val to = if (accepts) IssueStatus.CLOSED else IssueStatus.OPEN
        // A fix is accepted once it has been said to be one; a client who changes their mind can reopen what they or the team closed.
        val allowed = if (accepts) issue.status == IssueStatus.RESOLVED else issue.status == IssueStatus.RESOLVED || issue.status == IssueStatus.CLOSED
        if (!allowed) return conflict("invalid_transition")
        if (!accepts && words.note == null) return invalid("note_required", "note")
        val step = IssueEvent(stamp.now, words.name, issue.status, to, words.note, DecidedVia.CLIENT_LINK, proof)
        val next = issue.copy(status = to, history = issue.history + step, updatedAt = stamp.now).stamped(to, stamp.now)
        val stored = records.issues.replace(issue, next) ?: return conflict("conflict")
        val project = records.projects.findById(stored.projectId)
        if (project != null) records.events.issueStatusChanged(stored, issue.status, project, DecidedVia.CLIENT_LINK)
        runCatching {
            records.notifications.notify(
                tenantId = records.tenantId,
                kind = NotificationKinds.SITE_ISSUE_CLIENT,
                audience = NotificationAudience.ALL,
                params = mapOf(
                    "name" to words.name, "number" to stored.number, "title" to stored.title, "project" to project?.name.orEmpty(),
                    "list" to walkthrough.number, "decision" to if (accepts) "ACCEPTED" else "REOPENED",
                ),
                link = DashboardModules.SITE_ISSUES,
                subject = SubjectRef.of(SubjectTypes.SITE_ISSUE, stored.id),
            )
        }
        return Outcome.Done(stored)
    }

    private fun walkthroughFrom(draft: WalkthroughDraft, base: Walkthrough): Parsed<Walkthrough> {
        val title = draft.title?.trim() ?: base.title
        if (draft.title != null && title.isEmpty()) return Parsed.Bad("title_required", "title")
        if (title.length > BuildingLimits.NAME) return Parsed.Bad("title_too_long", "title")
        val day = date(draft.date, base.date, "date").orElse { return it } ?: return Parsed.Bad("date_required", "date")
        val participants = text(draft.participants, base.participants, BuildingLimits.NOTE, "participants_too_long").orElse { return it }
        val notes = text(draft.notes, base.notes, BuildingLimits.TEXT, "notes_too_long").orElse { return it }
        return Parsed.Good(base.copy(title = title, date = day, participants = participants, notes = notes))
    }

    companion object {
        const val ACCEPT = "ACCEPT"
        const val REOPEN = "REOPEN"

        /** Most issues moved onto a list in one go. */
        const val MAX_MOVE = 200
    }
}
