package com.rfm.edubot.building.model

import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import org.bson.types.ObjectId

enum class TaskStatus { OPEN, DONE }

/** How much a task matters: it orders the list and says how hard to chase it. */
enum class TaskPriority { CRITICAL, HIGH, NORMAL }

/**
 * Something a person owes a project: the employee who has to do it ([ownerId]) and the company's day it is due. A task
 * that came out of a decision in the minutes of a meeting remembers both ([meetingId], [decisionId]).
 */
data class ProjectTask(
    val id: ObjectId = ObjectId(),
    val tenantId: ObjectId,
    val projectId: ObjectId,
    val number: String,
    val title: String,
    val notes: String? = null,
    val priority: TaskPriority = TaskPriority.NORMAL,
    val status: TaskStatus = TaskStatus.OPEN,
    val ownerId: ObjectId? = null,
    val dueDate: LocalDate? = null,
    val meetingId: ObjectId? = null,
    val decisionId: String? = null,
    val completedAt: Instant? = null,
    val completedBy: String? = null,
    /** How far the hourly watch has chased it while it was late: 0 not at all, 1 the team, 2 the direction. */
    val chased: Int = 0,
    val createdBy: String,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    val isOpen: Boolean get() = status == TaskStatus.OPEN

    /** Open, with a day, and that day has passed. */
    fun isOverdue(today: LocalDate): Boolean = isOpen && dueDate != null && dueDate < today
}

/** Someone at a meeting: a name, and the employee they are when they are one. */
data class MeetingAttendee(val name: String, val employeeId: ObjectId? = null)

/** What the meeting decided, and the task that came out of it. */
data class MeetingDecision(val id: String, val text: String, val taskId: ObjectId? = null)

/** The minutes (ata) of a meeting about a project. */
data class Meeting(
    val id: ObjectId = ObjectId(),
    val tenantId: ObjectId,
    val projectId: ObjectId,
    val number: String,
    val title: String,
    val date: LocalDate,
    val location: String? = null,
    val attendees: List<MeetingAttendee> = emptyList(),
    val points: List<String> = emptyList(),
    val decisions: List<MeetingDecision> = emptyList(),
    val notes: String? = null,
    val createdBy: String,
    val createdAt: Instant,
    val updatedAt: Instant,
)
