package com.rfm.edubot.building

import com.rfm.edubot.building.model.Project
import com.rfm.edubot.building.model.ProjectTask
import com.rfm.edubot.building.model.TaskPriority
import com.rfm.edubot.building.model.TaskStatus
import org.bson.types.ObjectId

/**
 * What people owe a project: tasks with an owner, a day and a priority, numbered per company. Doing a task and taking
 * it back are stamped with who and when. Moving its day or reopening it starts the overdue watch afresh, so a task
 * that is late again is announced again. A task that came out of a decision in a meeting remembers which one
 * ([MeetingService.taskFromDecision]).
 */
class TaskService(private val records: BuildingRecords) {
    suspend fun create(projectId: ObjectId?, draft: TaskDraft, stamp: Stamp): Outcome<ProjectTask> {
        val project = projectId?.let { records.projects.findById(it) } ?: return invalid("project_not_found")
        return createFor(project, draft, stamp, meetingId = null, decisionId = null)
    }

    /** A task of [project]; [meetingId] and [decisionId] say which decision of which meeting it is the outcome of. */
    internal suspend fun createFor(project: Project, draft: TaskDraft, stamp: Stamp, meetingId: ObjectId?, decisionId: String?): Outcome<ProjectTask> {
        if (records.tasks.count(project.id) >= BuildingLimits.TASKS) return conflict("too_many_tasks")
        val base = ProjectTask(
            tenantId = records.tenantId, projectId = project.id, number = "", title = "", meetingId = meetingId, decisionId = decisionId,
            createdBy = stamp.who, createdAt = stamp.now, updatedAt = stamp.now,
        )
        val task = taskFrom(draft, base).orElse { return it.refused() }
        if (task.title.isBlank()) return invalid("title_required", "title")
        val stored = settled(null, task.copy(number = records.tasks.nextNumber()), stamp)
        records.tasks.insert(stored)
        records.events.taskCreated(stored, project)
        return Outcome.Done(stored)
    }

    /** Doing it, taking it back, or any other edit; an edit that changes nothing writes nothing. */
    suspend fun update(id: ObjectId, draft: TaskDraft, stamp: Stamp): Outcome<ProjectTask> {
        val task = records.tasks.findById(id) ?: return Outcome.NotFound
        val project = records.projects.findById(task.projectId) ?: return Outcome.NotFound
        val edited = taskFrom(draft, task).orElse { return it.refused() }
        if (edited == task) return Outcome.Done(task)
        val stored = records.tasks.replace(settled(task, edited, stamp).copy(updatedAt = stamp.now)) ?: return Outcome.NotFound
        when {
            stored.status == task.status -> records.events.taskUpdated(stored, project)
            stored.status == TaskStatus.DONE -> records.events.taskCompleted(stored, project)
            else -> records.events.taskReopened(stored, project)
        }
        return Outcome.Done(stored)
    }

    /** The decision a task came out of stays in the minutes, with no task. */
    suspend fun delete(id: ObjectId): Boolean {
        val task = records.tasks.findById(id) ?: return false
        if (!records.tasks.delete(id)) return false
        task.meetingId?.let { records.meetings.unlinkTask(it, task.id) }
        records.projects.findById(task.projectId)?.let { records.events.taskDeleted(task, it) }
        return true
    }

    /**
     * [task] with what follows from its status and day: done is stamped with who and when, open again is not, and
     * either (or a new day) clears how far the watch had chased it. [before] is null for a new task.
     */
    private fun settled(before: ProjectTask?, task: ProjectTask, stamp: Stamp): ProjectTask {
        val moved = before == null || before.status != task.status
        return when {
            moved && task.status == TaskStatus.DONE -> task.copy(completedAt = stamp.now, completedBy = stamp.who, chased = 0)
            moved -> task.copy(completedAt = null, completedBy = null, chased = 0)
            before != null && before.dueDate != task.dueDate -> task.copy(chased = 0)
            else -> task
        }
    }

    private suspend fun taskFrom(draft: TaskDraft, base: ProjectTask): Parsed<ProjectTask> {
        val title = draft.title?.trim() ?: base.title
        if (draft.title != null && title.isEmpty()) return Parsed.Bad("title_required", "title")
        if (title.length > BuildingLimits.NAME) return Parsed.Bad("title_too_long", "title")
        val notes = text(draft.notes, base.notes, BuildingLimits.TEXT, "notes_too_long").orElse { return it }
        val priority = draft.priority?.let { enumOf<TaskPriority>(it) ?: return Parsed.Bad("invalid_priority", "priority") } ?: base.priority
        val status = draft.status?.let { enumOf<TaskStatus>(it) ?: return Parsed.Bad("invalid_status", "status") } ?: base.status
        val ownerId = when (val raw = draft.ownerId?.trim()) {
            null -> base.ownerId
            "" -> null
            else -> objectIdOrNull(raw)?.takeIf { records.employees.findById(it) != null } ?: return Parsed.Bad("employee_not_found", "ownerId")
        }
        val dueDate = date(draft.dueDate, base.dueDate, "dueDate").orElse { return it }
        return Parsed.Good(base.copy(title = title, notes = notes, priority = priority, status = status, ownerId = ownerId, dueDate = dueDate))
    }
}
