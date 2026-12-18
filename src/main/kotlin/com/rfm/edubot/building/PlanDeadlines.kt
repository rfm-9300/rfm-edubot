package com.rfm.edubot.building

import com.rfm.edubot.building.model.Project
import kotlinx.datetime.LocalDate

/**
 * The activities of [project]'s plan as it computes them as of [today], in the plan's order: the dates, the float and the
 * day a purchase for each must be awarded by ([ScheduledActivity.awardBy]). Empty when the project has no plan, or one whose
 * links loop back (only a hand-edited plan can).
 */
internal suspend fun BuildingRecords.plannedActivities(project: Project, today: LocalDate): List<ScheduledActivity> {
    val schedule = schedules.forProject(project.id) ?: return emptyList()
    return (ScheduleEngine.compute(schedule, today, project.runs()) as? ScheduleResult.Ok)?.schedule?.activities.orEmpty()
}
