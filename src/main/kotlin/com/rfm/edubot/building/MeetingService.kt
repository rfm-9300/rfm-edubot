package com.rfm.edubot.building

import com.rfm.edubot.building.model.Meeting
import com.rfm.edubot.building.model.MeetingAttendee
import com.rfm.edubot.building.model.MeetingDecision
import com.rfm.edubot.building.model.ProjectTask
import org.bson.types.ObjectId

/**
 * The minutes of a project's meetings: who came, what was discussed, what was decided. A decision becomes a task
 * with one step ([taskFromDecision]) and the minutes keep which one, so what was agreed and who is doing it stay
 * side by side.
 */
class MeetingService(private val records: BuildingRecords) {
    private val tasks = TaskService(records)

    suspend fun create(projectId: ObjectId?, draft: MeetingDraft, stamp: Stamp): Outcome<Meeting> {
        val project = projectId?.let { records.projects.findById(it) } ?: return invalid("project_not_found")
        if (records.meetings.count(project.id) >= BuildingLimits.MEETINGS) return conflict("too_many_meetings")
        val base = Meeting(
            tenantId = records.tenantId, projectId = project.id, number = "", title = "", date = stamp.today,
            createdBy = stamp.who, createdAt = stamp.now, updatedAt = stamp.now,
        )
        val meeting = meetingFrom(draft, base).orElse { return it.refused() }
        if (meeting.title.isBlank()) return invalid("title_required", "title")
        val stored = meeting.copy(number = records.meetings.nextNumber())
        records.meetings.insert(stored)
        records.events.meetingRecorded(stored, project)
        return Outcome.Done(stored)
    }

    /** An edit that changes nothing writes nothing. A decision keeps its task while its [DecisionDraft.id] is sent back. */
    suspend fun update(id: ObjectId, draft: MeetingDraft, stamp: Stamp): Outcome<Meeting> {
        val meeting = records.meetings.findById(id) ?: return Outcome.NotFound
        val project = records.projects.findById(meeting.projectId) ?: return Outcome.NotFound
        val edited = meetingFrom(draft, meeting).orElse { return it.refused() }
        if (edited == meeting) return Outcome.Done(meeting)
        val stored = records.meetings.replace(meeting, edited.copy(updatedAt = stamp.now)) ?: return conflict("conflict")
        records.events.meetingUpdated(stored, project)
        return Outcome.Done(stored)
    }

    /** The tasks that came out of the meeting stay, with no minutes to point at. */
    suspend fun delete(id: ObjectId): Boolean {
        val meeting = records.meetings.findById(id) ?: return false
        if (!records.meetings.delete(id)) return false
        records.tasks.detachMeeting(id)
        records.projects.findById(meeting.projectId)?.let { records.events.meetingDeleted(meeting, it) }
        return true
    }

    /**
     * The task a decision turns into: titled with the decision unless [draft] says otherwise, remembering which
     * decision of which meeting it came from. A decision has one task; asking again while it exists is refused with
     * the number of the task already there.
     */
    suspend fun taskFromDecision(meetingId: ObjectId, decisionId: String, draft: TaskDraft, stamp: Stamp): Outcome<ProjectTask> {
        val meeting = records.meetings.findById(meetingId) ?: return Outcome.NotFound
        val decision = meeting.decisions.firstOrNull { it.id == decisionId } ?: return Outcome.NotFound
        decision.taskId?.let { id -> records.tasks.findById(id)?.let { return conflict("decision_has_task", it.number) } }
        val project = records.projects.findById(meeting.projectId) ?: return Outcome.NotFound
        val asTask = draft.copy(
            title = draft.title?.takeIf { it.isNotBlank() } ?: titleOf(decision.text),
            notes = draft.notes ?: decision.text.takeIf { it.length > BuildingLimits.NAME },
        )
        val created = tasks.createFor(project, asTask, stamp, meeting.id, decision.id)
        val task = when (created) {
            is Outcome.Done -> created.value
            is Outcome.Refused -> return created
            Outcome.NotFound -> return Outcome.NotFound
        }
        val linked = meeting.copy(decisions = meeting.decisions.map { if (it.id == decision.id) it.copy(taskId = task.id) else it }, updatedAt = stamp.now)
        if (records.meetings.replace(meeting, linked) == null) {
            // Somebody edited the minutes meanwhile: take the task back, so asking again looks at what they wrote.
            records.tasks.delete(task.id)
            return conflict("conflict")
        }
        return Outcome.Done(task)
    }

    /** A decision as a title: whole while it fits, else cut at the limit with an ellipsis (the task keeps the whole text in its notes). */
    private fun titleOf(text: String): String =
        if (text.length <= BuildingLimits.NAME) text else text.take(BuildingLimits.NAME - 1).trimEnd() + "…"

    private suspend fun meetingFrom(draft: MeetingDraft, base: Meeting): Parsed<Meeting> {
        val title = draft.title?.trim() ?: base.title
        if (draft.title != null && title.isEmpty()) return Parsed.Bad("title_required", "title")
        if (title.length > BuildingLimits.NAME) return Parsed.Bad("title_too_long", "title")
        val day = date(draft.date, base.date, "date").orElse { return it } ?: return Parsed.Bad("date_required", "date")
        val location = text(draft.location, base.location, BuildingLimits.NAME, "location_too_long").orElse { return it }
        val notes = text(draft.notes, base.notes, BuildingLimits.TEXT, "notes_too_long").orElse { return it }
        val attendees = draft.attendees?.let { attendeesFrom(it).orElse { bad -> return bad } } ?: base.attendees
        val points = draft.points?.let { pointsFrom(it).orElse { bad -> return bad } } ?: base.points
        val decisions = draft.decisions?.let { decisionsFrom(it, base.decisions).orElse { bad -> return bad } } ?: base.decisions
        return Parsed.Good(base.copy(title = title, date = day, location = location, attendees = attendees, points = points, decisions = decisions, notes = notes))
    }

    /** A name, or an employee (whose name is then the default). */
    private suspend fun attendeesFrom(drafts: List<AttendeeDraft>): Parsed<List<MeetingAttendee>> {
        if (drafts.size > BuildingLimits.ATTENDEES) return Parsed.Bad("too_many_attendees", "attendees")
        val ids = drafts.mapNotNull { it.employeeId?.trim()?.takeIf(String::isNotEmpty) }.map { objectIdOrNull(it) ?: return Parsed.Bad("employee_not_found", "attendees") }
        val staff = records.employees.findByIds(ids)
        val list = ArrayList<MeetingAttendee>(drafts.size)
        for (draft in drafts) {
            val employee = draft.employeeId?.trim()?.takeIf(String::isNotEmpty)?.let { raw -> objectIdOrNull(raw)?.let(staff::get) ?: return Parsed.Bad("employee_not_found", "attendees") }
            val name = draft.name?.trim()?.takeIf { it.isNotEmpty() } ?: employee?.name ?: return Parsed.Bad("name_required", "attendees")
            if (name.length > BuildingLimits.NAME) return Parsed.Bad("name_too_long", "attendees")
            list += MeetingAttendee(name, employee?.id)
        }
        return Parsed.Good(list)
    }

    /** Blank points are dropped: a form sends its empty rows. */
    private fun pointsFrom(raw: List<String>): Parsed<List<String>> {
        val points = raw.map { it.trim() }.filter { it.isNotEmpty() }
        if (points.size > BuildingLimits.MEETING_POINTS) return Parsed.Bad("too_many_points", "points")
        if (points.any { it.length > BuildingLimits.NOTE }) return Parsed.Bad("point_too_long", "points")
        return Parsed.Good(points)
    }

    /** A decision sent back with its id keeps the task it has; one without a known id is new. Blank ones are dropped. */
    private fun decisionsFrom(drafts: List<DecisionDraft>, current: List<MeetingDecision>): Parsed<List<MeetingDecision>> {
        val known = current.associateBy { it.id }
        val taken = HashSet<String>()
        val list = ArrayList<MeetingDecision>(drafts.size)
        for (draft in drafts) {
            val text = draft.text?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (text.length > BuildingLimits.NOTE) return Parsed.Bad("decision_too_long", "decisions")
            val before = draft.id?.let { known[it] }?.takeIf { taken.add(it.id) }
            list += MeetingDecision(before?.id ?: newLineId(), text, before?.taskId)
        }
        if (list.size > BuildingLimits.MEETING_DECISIONS) return Parsed.Bad("too_many_decisions", "decisions")
        return Parsed.Good(list)
    }
}
