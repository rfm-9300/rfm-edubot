package com.rfm.edubot.building.api

import com.rfm.edubot.building.ActivityDraft
import com.rfm.edubot.building.BuildingRecords
import com.rfm.edubot.building.CalendarDraft
import com.rfm.edubot.building.PredecessorText
import com.rfm.edubot.building.ProgressDraft
import com.rfm.edubot.building.ScheduleView
import com.rfm.edubot.building.model.ZoneProgress
import com.rfm.edubot.building.isoDays
import kotlinx.serialization.Serializable

// The plan of a project over HTTP. On an edit an omitted field keeps what is stored and an empty string clears it.

@Serializable
internal data class ActivityRequest(
    val code: String? = null,
    val name: String? = null,
    val group: String? = null,
    val phaseId: String? = null,
    val durationDays: Int? = null,
    /** What it follows, as typed: "3, 5SS+2". */
    val predecessors: String? = null,
    val startNoEarlierThan: String? = null,
    val employeeId: String? = null,
    val supplierId: String? = null,
    val leadDays: Int? = null,
    val notes: String? = null,
) {
    fun toDraft() = ActivityDraft(code, name, group, phaseId, durationDays, predecessors, startNoEarlierThan, employeeId, supplierId, leadDays, notes)
}

@Serializable
internal data class ZoneRequest(val name: String = "", val progressPct: Int = 0)

@Serializable
internal data class ActivityProgressRequest(
    val progressPct: Int? = null,
    val zones: List<ZoneRequest>? = null,
    val actualStart: String? = null,
    val actualFinish: String? = null,
) {
    fun toDraft() = ProgressDraft(progressPct, zones?.map { ZoneProgress(it.name, it.progressPct) }, actualStart, actualFinish)
}

@Serializable
internal data class ScheduleCalendarRequest(
    val start: String? = null,
    /** ISO day numbers: Monday 1 to Sunday 7. */
    val workDays: List<Int>? = null,
    val holidays: List<String>? = null,
) {
    fun toDraft() = CalendarDraft(start, workDays, holidays)
}

@Serializable
internal data class ZoneDto(val name: String, val progressPct: Int)

@Serializable
internal data class ActivityDto(
    val id: String,
    val code: String,
    val name: String,
    val group: String? = null,
    val phaseId: String? = null,
    val durationDays: Int,
    val milestone: Boolean,
    /** What it follows, in the text it is typed in. */
    val predecessors: String,
    val startNoEarlierThan: String? = null,
    val progressPct: Int,
    val zones: List<ZoneDto>,
    val actualStart: String? = null,
    val actualFinish: String? = null,
    val employeeId: String? = null,
    val employeeName: String? = null,
    val supplierId: String? = null,
    val supplierName: String? = null,
    val leadDays: Int? = null,
    val notes: String? = null,
    val baselineStart: String? = null,
    val baselineFinish: String? = null,
    // What the logic works out.
    val state: String,
    val start: String,
    val finish: String,
    val lateStart: String? = null,
    val lateFinish: String? = null,
    val floatDays: Int? = null,
    val critical: Boolean,
    val remainingDays: Int,
    val startVarianceDays: Int? = null,
    val finishVarianceDays: Int? = null,
    val awardBy: String? = null,
)

@Serializable
internal data class ScheduleSummaryDto(
    val start: String? = null,
    val finish: String? = null,
    val baselineFinish: String? = null,
    /** Working days the forecast end is after the baseline's (negative: before). */
    val finishVarianceDays: Int? = null,
    val progressPct: Double,
    /** The ids of the critical activities that aren't done, in the order they run. */
    val criticalPath: List<String>,
    val activityCount: Int,
    val doneCount: Int,
)

@Serializable
internal data class ScheduleDto(
    val projectId: String,
    val version: Long,
    /** Today in the company's time zone, which the dates were computed for. */
    val today: String,
    val start: String,
    /** ISO day numbers: Monday 1 to Sunday 7. */
    val workDays: List<Int>,
    val holidays: List<String>,
    val baselineAt: String? = null,
    val baselineBy: String? = null,
    val summary: ScheduleSummaryDto,
    val activities: List<ActivityDto>,
    /** After an import: what the file held that the plan can't. */
    val warnings: List<String>? = null,
)

/** The plan as the dashboard shows it, naming the people and suppliers it refers to with one query each. */
internal suspend fun BuildingRecords.scheduleDto(view: ScheduleView, warnings: List<String>? = null): ScheduleDto {
    val schedule = view.schedule
    val computed = view.computed
    val employeeNames = employees.findByIds(schedule.activities.mapNotNull { it.employeeId }).mapValues { it.value.name }
    val supplierNames = suppliers.findByIds(schedule.activities.mapNotNull { it.supplierId }).mapValues { it.value.name }
    val codeOf = schedule.activities.associate { it.id to it.code }
    return ScheduleDto(
        projectId = schedule.projectId.toHexString(),
        version = schedule.version,
        today = view.today.toString(),
        start = schedule.start.toString(),
        workDays = schedule.calendar.isoDays(),
        holidays = schedule.calendar.holidays.sorted().map { it.toString() },
        baselineAt = schedule.baselineAt?.toString(),
        baselineBy = schedule.baselineBy,
        summary = ScheduleSummaryDto(
            start = computed.start?.toString(),
            finish = computed.finish?.toString(),
            baselineFinish = computed.baselineFinish?.toString(),
            finishVarianceDays = computed.finishVarianceDays,
            progressPct = computed.progressPct,
            criticalPath = computed.criticalPath,
            activityCount = computed.activities.size,
            doneCount = computed.activities.count { it.progressPct >= 100 },
        ),
        activities = computed.activities.map { s ->
            val a = s.activity
            ActivityDto(
                id = a.id,
                code = a.code,
                name = a.name,
                group = a.group,
                phaseId = a.phaseId,
                durationDays = a.durationDays,
                milestone = a.isMilestone,
                predecessors = PredecessorText.format(a.links) { codeOf[it] },
                startNoEarlierThan = a.startNoEarlierThan?.toString(),
                progressPct = s.progressPct,
                zones = a.zones.map { ZoneDto(it.name, it.progressPct) },
                actualStart = a.actualStart?.toString(),
                actualFinish = a.actualFinish?.toString(),
                employeeId = a.employeeId?.toHexString(),
                employeeName = a.employeeId?.let { employeeNames[it] },
                supplierId = a.supplierId?.toHexString(),
                supplierName = a.supplierId?.let { supplierNames[it] },
                leadDays = a.leadDays,
                notes = a.notes,
                baselineStart = a.baseline?.start?.toString(),
                baselineFinish = a.baseline?.finish?.toString(),
                state = s.state.name,
                start = s.start.toString(),
                finish = s.finish.toString(),
                lateStart = s.lateStart?.toString(),
                lateFinish = s.lateFinish?.toString(),
                floatDays = s.floatDays,
                critical = s.critical,
                remainingDays = s.remainingDays,
                startVarianceDays = s.startVarianceDays,
                finishVarianceDays = s.finishVarianceDays,
                awardBy = s.awardBy?.toString(),
            )
        },
        warnings = warnings?.takeIf { it.isNotEmpty() },
    )
}
