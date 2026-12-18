package com.rfm.edubot.building.api

import com.rfm.edubot.building.AttendeeDraft
import com.rfm.edubot.building.BuildingRecords
import com.rfm.edubot.building.DecisionDraft
import com.rfm.edubot.building.MeetingDraft
import com.rfm.edubot.building.TaskDraft
import com.rfm.edubot.building.model.Meeting
import com.rfm.edubot.building.model.ProjectTask
import com.rfm.edubot.building.model.TaskStatus
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.serialization.Serializable
import org.bson.types.ObjectId

// Tasks and meeting minutes over HTTP. On an edit an omitted field keeps what is stored and an empty string clears it.

@Serializable
internal data class TaskRequest(
    val title: String? = null,
    val notes: String? = null,
    val priority: String? = null,
    val status: String? = null,
    val ownerId: String? = null,
    val dueDate: String? = null,
) {
    fun toDraft() = TaskDraft(title, notes, priority, status, ownerId, dueDate)
}

@Serializable
internal data class AttendeeRequest(val name: String? = null, val employeeId: String? = null)

@Serializable
internal data class DecisionRequest(val id: String? = null, val text: String? = null)

@Serializable
internal data class MeetingRequest(
    val title: String? = null,
    val date: String? = null,
    val location: String? = null,
    val attendees: List<AttendeeRequest>? = null,
    val points: List<String>? = null,
    val decisions: List<DecisionRequest>? = null,
    val notes: String? = null,
) {
    fun toDraft() = MeetingDraft(
        title, date, location, attendees?.map { AttendeeDraft(it.name, it.employeeId) }, points, decisions?.map { DecisionDraft(it.id, it.text) }, notes,
    )
}

@Serializable
internal data class TaskDto(
    val id: String,
    val number: String,
    val projectId: String,
    val projectNumber: String,
    val projectName: String,
    val title: String,
    val notes: String?,
    val priority: String,
    val status: String,
    /** Open and past its day. */
    val overdue: Boolean,
    /** Calendar days past its day while it is overdue, else 0. */
    val daysLate: Int,
    val ownerId: String?,
    val ownerName: String?,
    val dueDate: String?,
    val meetingId: String?,
    val meetingNumber: String?,
    val meetingTitle: String?,
    val decisionId: String?,
    val completedAt: String?,
    val completedBy: String?,
    val createdBy: String,
    val createdAt: String,
    val updatedAt: String,
)

/** A project's tasks, open ones first, and how many there are in each state. */
@Serializable
internal data class TaskListDto(val tasks: List<TaskDto>, val open: Int, val overdue: Int, val done: Int)

@Serializable
internal data class AttendeeDto(val name: String, val employeeId: String?)

/** What a decision turned into, as the minutes show it. */
@Serializable
internal data class DecisionTaskDto(
    val id: String,
    val number: String,
    val title: String,
    val status: String,
    val overdue: Boolean,
    val dueDate: String?,
    val ownerName: String?,
)

@Serializable
internal data class DecisionDto(val id: String, val text: String, val task: DecisionTaskDto?)

@Serializable
internal data class MeetingDto(
    val id: String,
    val number: String,
    val projectId: String,
    val projectNumber: String,
    val projectName: String,
    val title: String,
    val date: String,
    val location: String?,
    val attendees: List<AttendeeDto>,
    val points: List<String>,
    val decisions: List<DecisionDto>,
    val notes: String?,
    val createdBy: String,
    val createdAt: String,
    val updatedAt: String,
)

internal suspend fun BuildingRecords.taskDtos(list: List<ProjectTask>, today: LocalDate): List<TaskDto> {
    if (list.isEmpty()) return emptyList()
    val projectsById = projects.byIds(list.map { it.projectId }).associateBy { it.id }
    val owners = employees.findByIds(list.mapNotNull { it.ownerId }).mapValues { it.value.name }
    val meetingsById = meetings.byIds(list.mapNotNull { it.meetingId })
    return list.map { task ->
        val project = projectsById[task.projectId]
        val meeting = task.meetingId?.let { meetingsById[it] }
        TaskDto(
            id = task.id.toHexString(),
            number = task.number,
            projectId = task.projectId.toHexString(),
            projectNumber = project?.number.orEmpty(),
            projectName = project?.name.orEmpty(),
            title = task.title,
            notes = task.notes,
            priority = task.priority.name,
            status = task.status.name,
            overdue = task.isOverdue(today),
            daysLate = task.dueDate?.takeIf { task.isOverdue(today) }?.daysUntil(today) ?: 0,
            ownerId = task.ownerId?.toHexString(),
            ownerName = task.ownerId?.let { owners[it] },
            dueDate = task.dueDate?.toString(),
            meetingId = meeting?.id?.toHexString(),
            meetingNumber = meeting?.number,
            meetingTitle = meeting?.title,
            decisionId = task.decisionId.takeIf { meeting != null },
            completedAt = task.completedAt?.toString(),
            completedBy = task.completedBy,
            createdBy = task.createdBy,
            createdAt = task.createdAt.toString(),
            updatedAt = task.updatedAt.toString(),
        )
    }
}

/** The tasks of [projectId]: what is open first, the soonest due on top, then what is done, the latest first. */
internal suspend fun BuildingRecords.taskList(projectId: ObjectId, today: LocalDate): TaskListDto {
    val all = tasks.forProject(projectId)
    val open = all.filter { it.status == TaskStatus.OPEN }
        .sortedWith(compareBy<ProjectTask>({ it.dueDate == null }, { it.dueDate }, { it.priority.ordinal }, { it.number }))
    val done = all.filter { it.status == TaskStatus.DONE }.sortedByDescending { it.completedAt }
    return TaskListDto(taskDtos(open + done, today), open = open.size, overdue = open.count { it.isOverdue(today) }, done = done.size)
}

internal suspend fun BuildingRecords.meetingDtos(list: List<Meeting>, today: LocalDate): List<MeetingDto> {
    if (list.isEmpty()) return emptyList()
    val projectsById = projects.byIds(list.map { it.projectId }).associateBy { it.id }
    val outcomes = tasks.byIds(list.flatMap { meeting -> meeting.decisions.mapNotNull { it.taskId } })
    val owners = employees.findByIds(outcomes.values.mapNotNull { it.ownerId }).mapValues { it.value.name }
    return list.map { meeting ->
        val project = projectsById[meeting.projectId]
        MeetingDto(
            id = meeting.id.toHexString(),
            number = meeting.number,
            projectId = meeting.projectId.toHexString(),
            projectNumber = project?.number.orEmpty(),
            projectName = project?.name.orEmpty(),
            title = meeting.title,
            date = meeting.date.toString(),
            location = meeting.location,
            attendees = meeting.attendees.map { AttendeeDto(it.name, it.employeeId?.toHexString()) },
            points = meeting.points,
            decisions = meeting.decisions.map { decision ->
                val task = decision.taskId?.let { outcomes[it] }
                DecisionDto(
                    decision.id, decision.text,
                    task?.let {
                        DecisionTaskDto(it.id.toHexString(), it.number, it.title, it.status.name, it.isOverdue(today), it.dueDate?.toString(), it.ownerId?.let { id -> owners[id] })
                    },
                )
            },
            notes = meeting.notes,
            createdBy = meeting.createdBy,
            createdAt = meeting.createdAt.toString(),
            updatedAt = meeting.updatedAt.toString(),
        )
    }
}
