package com.rfm.edubot.building

import com.rfm.edubot.building.model.Activity
import com.rfm.edubot.building.model.ActivityBaseline
import com.rfm.edubot.building.model.ActivityLink
import com.rfm.edubot.building.model.Project
import com.rfm.edubot.building.model.ProjectSchedule
import com.rfm.edubot.building.model.ProjectStatus
import com.rfm.edubot.building.model.WorkCalendar
import com.rfm.edubot.building.model.ZoneProgress
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put
import org.bson.types.ObjectId
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** A project's plan with the dates its logic works out to, as of [today]. */
class ScheduleView(val project: Project, val schedule: ProjectSchedule, val computed: ComputedSchedule, val today: LocalDate)

/** A plan after an import, and what the file held that it left out. */
class ScheduleImport(val view: ScheduleView, val warnings: List<String>)

/**
 * Writes to a project's plan: its activities, how they follow each other, how far each is, the days the company
 * works, the baseline, and a plan read from a file. Every write is checked as a whole (codes, links, no loop) and
 * lands over the version it read; the phases that have activities take their progress from them afterwards.
 */
class ScheduleService(private val records: BuildingRecords) {
    suspend fun view(projectId: ObjectId, stamp: Stamp): Outcome<ScheduleView> {
        val project = records.projects.findById(projectId) ?: return Outcome.NotFound
        return viewOf(project, records.schedules.forProject(projectId) ?: emptySchedule(project, stamp), stamp)
    }

    suspend fun addActivity(projectId: ObjectId, draft: ActivityDraft, stamp: Stamp): Outcome<ScheduleView> =
        edit(projectId, stamp, ScheduleActions.ACTIVITY_ADDED) { project, schedule ->
            if (schedule.activities.size >= BuildingLimits.ACTIVITIES) return@edit ScheduleChange.Refused("too_many_activities")
            when (val made = activityFrom(draft, null, schedule, project)) {
                is Parsed.Bad -> ScheduleChange.Refused(made.error, made.detail)
                is Parsed.Good -> ScheduleChange.Ok(schedule.copy(activities = schedule.activities + made.value, updatedAt = stamp.now))
            }
        }

    suspend fun updateActivity(projectId: ObjectId, activityId: String, draft: ActivityDraft, stamp: Stamp): Outcome<ScheduleView> =
        edit(projectId, stamp, ScheduleActions.ACTIVITY_CHANGED) { project, schedule ->
            val current = schedule.activities.firstOrNull { it.id == activityId } ?: return@edit ScheduleChange.Refused("activity_not_found")
            when (val made = activityFrom(draft, current, schedule, project)) {
                is Parsed.Bad -> ScheduleChange.Refused(made.error, made.detail)
                is Parsed.Good -> ScheduleChange.Ok(schedule.copy(activities = schedule.activities.map { if (it.id == activityId) made.value else it }, updatedAt = stamp.now))
            }
        }

    /** The activities that followed it lose the link and start where their other links allow. */
    suspend fun deleteActivity(projectId: ObjectId, activityId: String, stamp: Stamp): Outcome<ScheduleView> =
        edit(projectId, stamp, ScheduleActions.ACTIVITY_DELETED) { _, schedule ->
            if (schedule.activities.none { it.id == activityId }) return@edit ScheduleChange.Refused("activity_not_found")
            val kept = schedule.activities.filter { it.id != activityId }.map { a -> a.copy(links = a.links.filter { it.predecessorId != activityId }) }
            ScheduleChange.Ok(schedule.copy(activities = kept, updatedAt = stamp.now))
        }

    /**
     * How far an activity is. It started the day it first moved (or when its logic had it starting, if earlier)
     * and finished the day it reached 100%, unless the draft says which days those really were.
     */
    suspend fun setProgress(projectId: ObjectId, activityId: String, draft: ProgressDraft, stamp: Stamp): Outcome<ScheduleView> =
        edit(projectId, stamp, ScheduleActions.PROGRESS) { project, schedule ->
            val current = schedule.activities.firstOrNull { it.id == activityId } ?: return@edit ScheduleChange.Refused("activity_not_found")
            val planned = (ScheduleEngine.compute(schedule, stamp.today, project.runs()) as? ScheduleResult.Ok)?.schedule?.activities?.firstOrNull { it.activity.id == activityId }
            when (val made = progressFrom(draft, current, planned?.start, stamp.today)) {
                is Parsed.Bad -> ScheduleChange.Refused(made.error, made.detail)
                is Parsed.Good -> ScheduleChange.Ok(schedule.copy(activities = schedule.activities.map { if (it.id == activityId) made.value else it }, updatedAt = stamp.now))
            }
        }

    suspend fun setCalendar(projectId: ObjectId, draft: CalendarDraft, stamp: Stamp): Outcome<ScheduleView> =
        edit(projectId, stamp, ScheduleActions.CALENDAR) { _, schedule ->
            val start = date(draft.start, schedule.start, "start").orElse { return@edit ScheduleChange.Refused(it.error, it.detail) } ?: schedule.start
            val calendar = calendarFrom(draft, schedule.calendar).orElse { return@edit ScheduleChange.Refused(it.error, it.detail) }
            ScheduleChange.Ok(schedule.copy(start = start, calendar = calendar, updatedAt = stamp.now))
        }

    /** Takes the dates the plan works out to today as the ones to be held against. */
    suspend fun fixBaseline(projectId: ObjectId, stamp: Stamp): Outcome<ScheduleView> =
        edit(projectId, stamp, ScheduleActions.BASELINE_SET) { project, schedule ->
            if (schedule.activities.isEmpty()) return@edit ScheduleChange.Refused("no_activities")
            when (val result = ScheduleEngine.compute(schedule, stamp.today, project.runs())) {
                is ScheduleResult.Cycle -> ScheduleChange.Refused("cycle", result.codes.joinToString(", "))
                is ScheduleResult.Ok -> {
                    val dates = result.schedule.activities.associate { it.activity.id to ActivityBaseline(it.start, it.finish) }
                    ScheduleChange.Ok(
                        schedule.copy(
                            activities = schedule.activities.map { it.copy(baseline = dates[it.id]) },
                            baselineAt = stamp.now, baselineBy = stamp.who, updatedAt = stamp.now,
                        ),
                    )
                }
            }
        }

    suspend fun clearBaseline(projectId: ObjectId, stamp: Stamp): Outcome<ScheduleView> =
        edit(projectId, stamp, ScheduleActions.BASELINE_CLEARED) { _, schedule ->
            ScheduleChange.Ok(schedule.copy(activities = schedule.activities.map { it.copy(baseline = null) }, baselineAt = null, baselineBy = null, updatedAt = stamp.now))
        }

    /**
     * Puts a plan read from a file in the project: instead of its activities, which keep their progress, baseline and
     * people where the code still matches, or after them.
     */
    suspend fun import(projectId: ObjectId, plan: ImportedPlan, mode: ImportMode, stamp: Stamp): Outcome<ScheduleView> =
        edit(projectId, stamp, ScheduleActions.IMPORTED, extra = { put("activities", plan.activities.size); put("mode", mode.name) }) { _, schedule ->
            when (val made = importedInto(schedule, plan, mode, stamp)) {
                is Parsed.Bad -> ScheduleChange.Refused(made.error, made.detail)
                is Parsed.Good -> ScheduleChange.Ok(made.value.copy(updatedAt = stamp.now))
            }
        }

    /** [bytes] read as a plan (Project XML or Excel) and put in the project; the warnings say what the file held that the plan can't. */
    suspend fun importFile(projectId: ObjectId, bytes: ByteArray, mode: ImportMode, stamp: Stamp): Outcome<ScheduleImport> {
        records.projects.findById(projectId) ?: return Outcome.NotFound
        val plan = try {
            ScheduleExchange.read(bytes)
        } catch (e: ScheduleFileException) {
            return Outcome.Refused(e.error, conflict = false, detail = e.detail)
        }
        return when (val done = import(projectId, plan, mode, stamp)) {
            is Outcome.Done -> Outcome.Done(ScheduleImport(done.value, plan.warnings))
            is Outcome.Refused -> done
            Outcome.NotFound -> Outcome.NotFound
        }
    }

    /** The plan as a file to download, with the forecast dates and float as of today and the words of [locale]. */
    suspend fun export(projectId: ObjectId, format: ScheduleFormat, locale: String, stamp: Stamp): Outcome<ScheduleFile> =
        when (val view = view(projectId, stamp)) {
            is Outcome.Done -> Outcome.Done(ScheduleExchange.write(format, view.value.project.name, locale, view.value.schedule, view.value.computed))
            is Outcome.Refused -> view
            Outcome.NotFound -> Outcome.NotFound
        }

    // -- the write every change goes through

    private suspend fun edit(
        projectId: ObjectId,
        stamp: Stamp,
        action: String,
        extra: JsonObjectBuilder.() -> Unit = {},
        change: suspend (Project, ProjectSchedule) -> ScheduleChange,
    ): Outcome<ScheduleView> {
        val project = records.projects.findById(projectId) ?: return Outcome.NotFound
        val outcome = records.schedules.update(projectId, create = { emptySchedule(project, stamp) }) { current ->
            when (val next = change(project, current)) {
                is ScheduleChange.Refused -> next
                is ScheduleChange.Ok -> checked(next.schedule, stamp)
            }
        }
        return when (outcome) {
            is ScheduleChange.Refused -> Outcome.Refused(outcome.error, conflict = outcome.error == "conflict" || outcome.error == "cycle", detail = outcome.detail)
            is ScheduleChange.Ok -> {
                rollUp(project, outcome.schedule, stamp)
                records.events.scheduleChanged(project, action, extra)
                viewOf(records.projects.findById(projectId) ?: project, outcome.schedule, stamp)
            }
        }
    }

    /** The checks that hold for the plan as a whole, after any change to it. */
    private fun checked(schedule: ProjectSchedule, stamp: Stamp): ScheduleChange {
        val activities = schedule.activities
        if (activities.size > BuildingLimits.ACTIVITIES) return ScheduleChange.Refused("too_many_activities")
        val ids = activities.map { it.id }.toSet()
        if (ids.size != activities.size) return ScheduleChange.Refused("duplicate_activity")
        activities.groupBy { it.code.lowercase() }.entries.firstOrNull { it.value.size > 1 }?.let { return ScheduleChange.Refused("code_taken", it.value.first().code) }
        for (activity in activities) {
            if (activity.links.size > BuildingLimits.ACTIVITY_LINKS) return ScheduleChange.Refused("too_many_links", activity.code)
            for (link in activity.links) {
                if (link.predecessorId == activity.id) return ScheduleChange.Refused("self_link", activity.code)
                if (link.predecessorId !in ids) return ScheduleChange.Refused("unknown_predecessor", activity.code)
            }
        }
        return when (val result = ScheduleEngine.compute(schedule, stamp.today, forecast = false)) {
            is ScheduleResult.Cycle -> ScheduleChange.Refused("cycle", result.codes.joinToString(", "))
            is ScheduleResult.Ok -> ScheduleChange.Ok(schedule)
        }
    }

    /** A phase that has activities is as far along as they are, each weighing its days. */
    private suspend fun rollUp(project: Project, schedule: ProjectSchedule, stamp: Stamp) {
        val byPhase = schedule.activities.filter { it.phaseId != null }.groupBy { it.phaseId!! }
        if (byPhase.isEmpty()) return
        records.projects.update(project.id) { current ->
            val phases = current.phases.map { phase ->
                val activities = byPhase[phase.id] ?: return@map phase
                val weights = activities.sumOf { max(1, it.durationDays) }
                val progress = (activities.sumOf { max(1, it.durationDays) * ScheduleEngine.progressOf(it) }.toDouble() / weights).roundToInt()
                if (progress == phase.progressPct) phase else phase.withProgress(progress, stamp.today)
            }
            if (phases == current.phases) ProjectChange.Ok(current) else ProjectChange.Ok(current.copy(phases = phases, updatedAt = stamp.now))
        }
    }

    /** The plan with its dates, or the refusal when its links loop back (only a hand-edited plan can). */
    private fun viewOf(project: Project, schedule: ProjectSchedule, stamp: Stamp): Outcome<ScheduleView> =
        when (val result = ScheduleEngine.compute(schedule, stamp.today, project.runs())) {
            is ScheduleResult.Ok -> Outcome.Done(ScheduleView(project, schedule, result.schedule, stamp.today))
            is ScheduleResult.Cycle -> Outcome.Refused("cycle", conflict = true, detail = result.codes.joinToString(", "))
        }

    private fun emptySchedule(project: Project, stamp: Stamp) = ProjectSchedule(
        tenantId = records.tenantId, projectId = project.id, start = project.plannedStart ?: stamp.today, createdAt = stamp.now, updatedAt = stamp.now,
    )

    // -- what is typed, as an activity

    private suspend fun activityFrom(draft: ActivityDraft, base: Activity?, schedule: ProjectSchedule, project: Project): Parsed<Activity> {
        val others = schedule.activities.filter { it.id != base?.id }
        val name = draft.name?.trim() ?: base?.name.orEmpty()
        if (name.isEmpty()) return Parsed.Bad("name_required")
        if (name.length > BuildingLimits.ACTIVITY_NAME) return Parsed.Bad("name_too_long")
        // A blank code, as a form sends when it is left empty, is no code: the activity keeps its own or takes the next.
        val code = draft.code?.trim()?.takeIf { it.isNotEmpty() } ?: base?.code ?: nextActivityCode(schedule.activities)
        if (code.length > BuildingLimits.ACTIVITY_CODE || !ACTIVITY_CODE.matches(code)) return Parsed.Bad("invalid_code")
        if (others.any { it.code.equals(code, ignoreCase = true) }) return Parsed.Bad("code_taken", code)
        val group = text(draft.group, base?.group, BuildingLimits.ACTIVITY_GROUP, "group_too_long").orElse { return it }
        val phaseId = when (val raw = draft.phaseId?.trim()) {
            null -> base?.phaseId
            "" -> null
            else -> raw.takeIf { id -> project.phases.any { it.id == id } } ?: return Parsed.Bad("phase_not_found")
        }
        val duration = draft.durationDays ?: base?.durationDays ?: 1
        if (duration !in 0..BuildingLimits.ACTIVITY_DAYS) return Parsed.Bad("invalid_duration")
        val links = draft.predecessors?.let { linksFrom(it, code, others).orElse { bad -> return bad } } ?: base?.links.orEmpty()
        val notBefore = date(draft.startNoEarlierThan, base?.startNoEarlierThan, "startNoEarlierThan").orElse { return it }
        val employeeId = when (val raw = draft.employeeId?.trim()) {
            null -> base?.employeeId
            "" -> null
            else -> objectIdOrNull(raw)?.takeIf { records.employees.findById(it) != null } ?: return Parsed.Bad("employee_not_found")
        }
        val supplierId = when (val raw = draft.supplierId?.trim()) {
            null -> base?.supplierId
            "" -> null
            else -> objectIdOrNull(raw)?.takeIf { records.suppliers.findById(it) != null } ?: return Parsed.Bad("supplier_not_found")
        }
        val lead = when (val raw = draft.leadDays) {
            null -> base?.leadDays
            0 -> null
            in 1..BuildingLimits.ACTIVITY_DAYS -> raw
            else -> return Parsed.Bad("invalid_lead")
        }
        val notes = text(draft.notes, base?.notes, BuildingLimits.NOTE, "note_too_long").orElse { return it }
        return Parsed.Good(
            (base ?: Activity(id = newLineId(), code = code, name = name)).copy(
                code = code, name = name, group = group, phaseId = phaseId, durationDays = duration, links = links,
                startNoEarlierThan = notBefore, employeeId = employeeId, supplierId = supplierId, leadDays = lead, notes = notes,
            ),
        )
    }

    /** [text] as links to the activities of the plan [others], none to itself, none twice, at most the limit. */
    private fun linksFrom(text: String, own: String, others: List<Activity>): Parsed<List<ActivityLink>> {
        val ids = others.associate { it.code.lowercase() to it.id }
        val parsed = PredecessorText.parse(text, others.map { it.code }.toSet() + own).orElse { return it }
        if (parsed.size > BuildingLimits.ACTIVITY_LINKS) return Parsed.Bad("too_many_links", own)
        val seen = mutableSetOf<String>()
        return Parsed.Good(
            parsed.map { (code, type, lag) ->
                if (code.equals(own, ignoreCase = true)) return Parsed.Bad("self_link", code)
                if (abs(lag) > BuildingLimits.ACTIVITY_DAYS) return Parsed.Bad("invalid_links", code)
                if (!seen.add(code.lowercase())) return Parsed.Bad("duplicate_link", code)
                ActivityLink(ids.getValue(code.lowercase()), type, lag)
            },
        )
    }

    private fun progressFrom(draft: ProgressDraft, base: Activity, plannedStart: LocalDate?, today: LocalDate): Parsed<Activity> {
        val zones = draft.zones?.let { list ->
            if (list.size > BuildingLimits.ZONES) return Parsed.Bad("too_many_zones")
            val names = mutableSetOf<String>()
            list.map { zone ->
                val name = zone.name.trim()
                if (name.isEmpty()) return Parsed.Bad("zone_name_required")
                if (name.length > BuildingLimits.ZONE_NAME) return Parsed.Bad("zone_name_too_long")
                if (zone.progressPct !in 0..100) return Parsed.Bad("invalid_progress")
                if (!names.add(name.lowercase())) return Parsed.Bad("duplicate_zone", name)
                ZoneProgress(name, zone.progressPct)
            }
        } ?: base.zones
        val typed = draft.progressPct
        if (typed != null && typed !in 0..100) return Parsed.Bad("invalid_progress")
        val progress = when {
            zones.isNotEmpty() -> ScheduleEngine.progressOf(base.copy(zones = zones))
            typed != null -> typed
            else -> base.progressPct
        }
        var actualStart = date(draft.actualStart, base.actualStart, "actualStart").orElse { return it }
        var actualFinish = date(draft.actualFinish, base.actualFinish, "actualFinish").orElse { return it }
        if (progress > 0 && actualStart == null) actualStart = minOf(plannedStart ?: today, today)
        if (progress >= 100 && actualFinish == null) actualFinish = today
        if (progress < 100 && draft.actualFinish == null) actualFinish = null
        if (progress == 0 && draft.actualStart == null && draft.actualFinish == null) actualStart = null
        if ((actualStart != null && actualStart > today) || (actualFinish != null && actualFinish > today)) return Parsed.Bad("future_day")
        if (actualStart != null && actualFinish != null && actualFinish < actualStart) return Parsed.Bad("invalid_dates")
        return Parsed.Good(base.copy(progressPct = progress, zones = zones, actualStart = actualStart, actualFinish = actualFinish))
    }

    private fun calendarFrom(draft: CalendarDraft, base: WorkCalendar): Parsed<WorkCalendar> {
        val days = draft.workDays?.let { numbers ->
            val set = numbers.map { n -> DayOfWeek.entries.firstOrNull { it.isoDayNumber == n } ?: return Parsed.Bad("invalid_work_days") }.toSet()
            if (set.isEmpty()) return Parsed.Bad("invalid_work_days")
            set
        } ?: base.workDays
        val holidays = draft.holidays?.let { raw ->
            if (raw.size > BuildingLimits.HOLIDAYS) return Parsed.Bad("too_many_holidays")
            raw.filter { it.isNotBlank() }.map { runCatching { LocalDate.parse(it.trim()) }.getOrNull() ?: return Parsed.Bad("invalid_date", "holidays") }.toSet()
        } ?: base.holidays
        return Parsed.Good(WorkCalendar(days, holidays))
    }

    // -- a plan from a file

    private fun importedInto(schedule: ProjectSchedule, plan: ImportedPlan, mode: ImportMode, stamp: Stamp): Parsed<ProjectSchedule> {
        if (plan.activities.isEmpty()) return Parsed.Bad("empty_plan")
        val before = if (mode == ImportMode.REPLACE) emptyList() else schedule.activities
        val matched = if (mode == ImportMode.REPLACE) schedule.activities.associateBy { it.code.lowercase() } else emptyMap()
        if (before.size + plan.activities.size > BuildingLimits.ACTIVITIES) return Parsed.Bad("too_many_activities")
        val taken = before.map { it.code.lowercase() }.toMutableSet()
        val made = ArrayList<Pair<Activity, List<ImportedLink>>>()
        for (row in plan.activities) {
            val code = row.code.trim()
            if (code.length > BuildingLimits.ACTIVITY_CODE || !ACTIVITY_CODE.matches(code)) return Parsed.Bad("invalid_code", code)
            if (!taken.add(code.lowercase())) return Parsed.Bad("code_taken", code)
            val name = row.name.trim()
            if (name.isEmpty()) return Parsed.Bad("name_required", code)
            if (name.length > BuildingLimits.ACTIVITY_NAME) return Parsed.Bad("name_too_long", code)
            if (row.durationDays !in 0..BuildingLimits.ACTIVITY_DAYS) return Parsed.Bad("invalid_duration", code)
            if (row.progressPct != null && row.progressPct !in 0..100) return Parsed.Bad("invalid_progress", code)
            val group = row.group?.trim()?.take(BuildingLimits.ACTIVITY_GROUP)?.ifEmpty { null }
            val notes = row.notes?.trim()?.take(BuildingLimits.NOTE)?.ifEmpty { null }
            val old = matched[code.lowercase()]
            val progress = row.progressPct ?: old?.progressPct ?: 0
            // A file that says how far the work is wins over what the plan recorded, unless it only repeats it: then the
            // zones it can't carry, and the days it was worked, are still true.
            val sameProgress = old != null && (row.progressPct == null || row.progressPct == ScheduleEngine.progressOf(old))
            val activity = Activity(
                id = old?.id ?: newLineId(), code = code, name = name, group = group, phaseId = old?.phaseId,
                durationDays = row.durationDays, startNoEarlierThan = row.startNoEarlierThan,
                progressPct = progress, zones = if (sameProgress) old?.zones.orEmpty() else emptyList(),
                actualStart = row.actualStart ?: old?.actualStart.takeIf { sameProgress },
                actualFinish = row.actualFinish ?: old?.actualFinish.takeIf { sameProgress },
                employeeId = old?.employeeId, supplierId = old?.supplierId, leadDays = old?.leadDays,
                notes = notes ?: old?.notes, baseline = row.baseline ?: old?.baseline,
            )
            made.add(activity to row.links)
        }
        val byCode = (before + made.map { it.first }).associate { it.code.lowercase() to it.id }
        val linked = made.map { (activity, wanted) ->
            if (wanted.size > BuildingLimits.ACTIVITY_LINKS) return Parsed.Bad("too_many_links", activity.code)
            val seen = mutableSetOf<String>()
            val links = wanted.mapNotNull { link ->
                val target = byCode[link.code.lowercase()] ?: return Parsed.Bad("unknown_predecessor", "${activity.code}: ${link.code}")
                when {
                    link.code.equals(activity.code, ignoreCase = true) -> return Parsed.Bad("self_link", activity.code)
                    abs(link.lagDays) > BuildingLimits.ACTIVITY_DAYS -> return Parsed.Bad("invalid_links", activity.code)
                    !seen.add(link.code.lowercase()) -> null
                    else -> ActivityLink(target, link.type, link.lagDays)
                }
            }
            activity.copy(links = links)
        }
        val fixed = plan.activities.any { it.baseline != null } && schedule.baselineAt == null
        val replacing = mode == ImportMode.REPLACE
        return Parsed.Good(
            schedule.copy(
                activities = before + linked,
                start = if (replacing) plan.start ?: schedule.start else schedule.start,
                calendar = if (replacing) plan.calendar ?: schedule.calendar else schedule.calendar,
                baselineAt = if (fixed) stamp.now else schedule.baselineAt,
                baselineBy = if (fixed) stamp.who else schedule.baselineBy,
            ),
        )
    }
}

internal fun Project.runs(): Boolean = status == ProjectStatus.ACTIVE || status == ProjectStatus.ON_HOLD

/** What a write to the plan was, for the activity log. */
object ScheduleActions {
    const val ACTIVITY_ADDED = "activity_added"
    const val ACTIVITY_CHANGED = "activity_changed"
    const val ACTIVITY_DELETED = "activity_deleted"
    const val PROGRESS = "progress"
    const val CALENDAR = "calendar"
    const val BASELINE_SET = "baseline_set"
    const val BASELINE_CLEARED = "baseline_cleared"
    const val IMPORTED = "imported"
}
