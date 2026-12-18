package com.rfm.edubot.building

import com.rfm.edubot.building.model.Activity
import com.rfm.edubot.building.model.DependencyType
import com.rfm.edubot.building.model.ProjectSchedule
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import java.util.PriorityQueue
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ActivityState { NOT_STARTED, IN_PROGRESS, DONE }

/** An activity as the plan puts it: its dates and float come from the logic, not from anything typed. */
data class ScheduledActivity(
    val activity: Activity,
    val progressPct: Int,
    val state: ActivityState,
    val start: LocalDate,
    val finish: LocalDate,
    /** The latest it can start and finish without moving the end of the project; null once it is done. */
    val lateStart: LocalDate?,
    val lateFinish: LocalDate?,
    /** Working days it can slip before the end of the project moves; null once it is done. */
    val floatDays: Int?,
    val critical: Boolean,
    /** Working days of work it still has to do. */
    val remainingDays: Int,
    /** Working days it starts later (positive) or earlier than the baseline; null without one. */
    val startVarianceDays: Int?,
    val finishVarianceDays: Int?,
    /** The day a purchase for it must be awarded by, when it has a lead time and hasn't started. */
    val awardBy: LocalDate?,
)

data class ComputedSchedule(
    val activities: List<ScheduledActivity>,
    val start: LocalDate?,
    val finish: LocalDate?,
    /** The end the baseline had planned, and how many working days the forecast end is after it. */
    val baselineFinish: LocalDate?,
    val finishVarianceDays: Int?,
    /** The critical activities that are not done, in the order they run. */
    val criticalPath: List<String>,
    /** The progress of the whole plan, each activity weighing its days (a milestone weighs one). */
    val progressPct: Double,
)

sealed interface ScheduleResult {
    data class Ok(val schedule: ComputedSchedule) : ScheduleResult

    /** The links loop back: [codes] are the activities of one such loop, in order. */
    data class Cycle(val codes: List<String>) : ScheduleResult
}

/**
 * The critical path method over a project's activities and working calendar.
 *
 * Forward, each activity starts when everything it waits for allows (and not before the schedule's start or its
 * "no earlier than" day); backward, each can finish no later than what follows it allows, so the gap between the two
 * is its float and the activities with none make the critical path. Work done is taken as it happened: an activity
 * that started keeps its start, and one that is in progress finishes after the remaining part of its days, counted
 * from today. That remaining part still waits for what the activity follows, so work reported ahead of its
 * predecessors doesn't pull the end forward (retained logic); and, while the project runs ([forecast]), one that
 * hasn't started can't start before today. The baseline, when fixed, is only compared with, never planned from.
 *
 * Days are working days of the calendar, counted on a [WorkAxis] so a weekend or a holiday inside an activity costs
 * nothing. A milestone has no length and sits on the day the work before it ends.
 */
object ScheduleEngine {
    fun compute(schedule: ProjectSchedule, today: LocalDate, forecast: Boolean): ScheduleResult {
        val activities = schedule.activities
        if (activities.isEmpty()) return ScheduleResult.Ok(ComputedSchedule(emptyList(), null, null, null, null, emptyList(), 0.0))
        val order = topologicalOrder(activities)
        if (order == null) return ScheduleResult.Cycle(findCycle(activities))

        val axis = WorkAxis(schedule.calendar, schedule.start)
        val todayIndex = axis.onOrAfter(today)
        val nodes = HashMap<String, Node>(activities.size * 2)
        for (activity in order) nodes[activity.id] = forward(activity, nodes, axis, todayIndex, forecast)

        val finishIndex = nodes.values.maxOf { it.finish }
        val successors = HashMap<String, MutableList<Pair<Node, Int>>>()
        for (node in nodes.values) node.activity.links.forEachIndexed { i, link -> successors.getOrPut(link.predecessorId) { mutableListOf() }.add(node to i) }
        for (activity in order.asReversed()) backward(nodes.getValue(activity.id), successors[activity.id].orEmpty(), finishIndex)

        val scheduled = activities.map { activity -> scheduled(nodes.getValue(activity.id), axis) }
        val baselineFinish = scheduled.mapNotNull { it.activity.baseline?.finish }.maxOrNull()
        val finish = axis.date(finishIndex)
        return ScheduleResult.Ok(
            ComputedSchedule(
                activities = scheduled,
                start = axis.date(nodes.values.minOf { it.start }),
                finish = finish,
                baselineFinish = baselineFinish,
                finishVarianceDays = baselineFinish?.let { finishIndex - axis.onOrBefore(it) },
                criticalPath = scheduled.filter { it.critical }.sortedWith(compareBy({ it.start }, { it.finish })).map { it.activity.id },
                progressPct = progress(activities),
            ),
        )
    }

    /** The progress of an activity: its zones' average when it is measured by zone, else the one typed. */
    fun progressOf(activity: Activity): Int =
        if (activity.zones.isEmpty()) activity.progressPct.coerceIn(0, 100) else activity.zones.map { it.progressPct.coerceIn(0, 100) }.average().roundToInt()

    private fun progress(activities: List<Activity>): Double {
        val weights = activities.map { max(1, it.durationDays).toDouble() }
        val total = weights.sum()
        return if (total <= 0) 0.0 else activities.indices.sumOf { weights[it] * progressOf(activities[it]) } / total
    }

    /** [resume] is where the work still to do begins: the start, except for an activity in progress. */
    private class Node(val activity: Activity, val progress: Int, val start: Int, val finish: Int, val remaining: Int, val resume: Int = start) {
        var lateStart: Int = 0
        var lateFinish: Int = 0
        val done: Boolean get() = progress >= 100
    }

    /** An FS link into a milestone lets it fall on the day the work before it ends; into anything else, the day after. */
    private fun fsStep(successor: Activity): Int = if (successor.isMilestone) 0 else 1

    private fun forward(activity: Activity, nodes: Map<String, Node>, axis: WorkAxis, todayIndex: Int, forecast: Boolean): Node {
        val progress = progressOf(activity)
        val length = max(1, activity.durationDays)
        var earliestStart = 0
        var earliestFinish = Int.MIN_VALUE
        activity.startNoEarlierThan?.let { earliestStart = max(earliestStart, axis.onOrAfter(it)) }
        for (link in activity.links) {
            val pred = nodes[link.predecessorId] ?: continue
            when (link.type) {
                DependencyType.FS -> earliestStart = max(earliestStart, pred.finish + fsStep(activity) + link.lagDays)
                DependencyType.SS -> earliestStart = max(earliestStart, pred.start + link.lagDays)
                DependencyType.FF -> earliestFinish = max(earliestFinish, pred.finish + link.lagDays)
                DependencyType.SF -> earliestFinish = max(earliestFinish, pred.start + link.lagDays)
            }
        }
        val started = progress > 0 || activity.actualStart != null || activity.actualFinish != null
        val actualStart = activity.actualStart?.let(axis::onOrAfter)
        val actualFinish = activity.actualFinish?.let(axis::onOrBefore)
        // Work reported before the plan begins (a date typed wrong) is read as of its first day.
        val now = max(todayIndex, 0)

        if (progress >= 100) {
            val start = actualStart ?: min(earliestStart, actualFinish ?: now)
            val finish = max(start, actualFinish ?: min(start + length - 1, now))
            return Node(activity, 100, start, if (activity.isMilestone) start else finish, 0)
        }
        if (started) {
            val start = actualStart ?: min(earliestStart, now)
            val remaining = if (activity.isMilestone) 1 else max(1, ceil(length * (100 - progress) / 100.0).toInt())
            // What it follows still holds the part that is left, however much was done before: it resumes today at the earliest.
            val resume = max(max(todayIndex, start), earliestStart)
            val finish = max(resume + remaining - 1, earliestFinish)
            return if (activity.isMilestone) Node(activity, progress, start, start, remaining) else Node(activity, progress, start, finish, remaining, resume)
        }
        if (forecast) earliestStart = max(earliestStart, todayIndex)
        var start = earliestStart
        var finish = start + length - 1
        if (earliestFinish > finish) {
            finish = earliestFinish
            start = finish - length + 1
        }
        return Node(activity, progress, start, if (activity.isMilestone) start else finish, if (activity.isMilestone) 0 else length)
    }

    private fun backward(node: Node, successors: List<Pair<Node, Int>>, projectFinish: Int) {
        // For work in progress, what can still move is the part that is left: its late start is the latest it can resume.
        val span = node.finish - node.resume
        var latestFinish = projectFinish
        var latestStart = Int.MAX_VALUE
        for ((succ, linkIndex) in successors) {
            if (succ.done) continue
            val link = succ.activity.links[linkIndex]
            when (link.type) {
                DependencyType.FS -> latestFinish = min(latestFinish, succ.lateStart - fsStep(succ.activity) - link.lagDays)
                DependencyType.SS -> latestStart = min(latestStart, succ.lateStart - link.lagDays)
                DependencyType.FF -> latestFinish = min(latestFinish, succ.lateFinish - link.lagDays)
                DependencyType.SF -> latestStart = min(latestStart, succ.lateFinish - link.lagDays)
            }
        }
        var lateStart = latestFinish - span
        if (latestStart < lateStart) lateStart = latestStart
        node.lateStart = lateStart
        node.lateFinish = lateStart + span
    }

    private fun scheduled(node: Node, axis: WorkAxis): ScheduledActivity {
        val activity = node.activity
        val float = if (node.done) null else node.lateFinish - node.finish
        val baseline = activity.baseline
        val state = when {
            node.done -> ActivityState.DONE
            node.progress > 0 || activity.actualStart != null -> ActivityState.IN_PROGRESS
            else -> ActivityState.NOT_STARTED
        }
        val lateStart = if (node.done) null else axis.date(node.lateStart)
        val awardBy = if (state == ActivityState.NOT_STARTED && lateStart != null) activity.leadDays?.let { lateStart.minus(it, DateTimeUnit.DAY) } else null
        return ScheduledActivity(
            activity = activity,
            progressPct = node.progress,
            state = state,
            start = axis.date(node.start),
            finish = axis.date(node.finish),
            lateStart = lateStart,
            lateFinish = if (node.done) null else axis.date(node.lateFinish),
            floatDays = float,
            critical = float != null && float <= 0,
            remainingDays = node.remaining,
            startVarianceDays = baseline?.let { node.start - axis.onOrAfter(it.start) },
            finishVarianceDays = baseline?.let { node.finish - axis.onOrBefore(it.finish) },
            awardBy = awardBy,
        )
    }

    /** Kahn's algorithm, keeping the activities' own order among those that are free to go; null when links loop. */
    private fun topologicalOrder(activities: List<Activity>): List<Activity>? {
        val byId = activities.associateBy { it.id }
        val waiting = HashMap<String, Int>()
        val followers = HashMap<String, MutableList<String>>()
        for (activity in activities) {
            val preds = activity.links.map { it.predecessorId }.filter { it in byId }.distinct()
            waiting[activity.id] = preds.size
            preds.forEach { followers.getOrPut(it) { mutableListOf() }.add(activity.id) }
        }
        val position = activities.withIndex().associate { it.value.id to it.index }
        val ready = PriorityQueue<String>(compareBy<String> { position.getValue(it) })
        activities.filter { waiting.getValue(it.id) == 0 }.forEach { ready.add(it.id) }
        val order = ArrayList<Activity>(activities.size)
        while (ready.isNotEmpty()) {
            val id = ready.poll()
            order.add(byId.getValue(id))
            for (next in followers[id].orEmpty()) {
                val left = waiting.getValue(next) - 1
                waiting[next] = left
                if (left == 0) ready.add(next)
            }
        }
        return order.takeIf { it.size == activities.size }
    }

    /** The codes of one loop of links, following each stuck activity back to what it waits for until one repeats. */
    private fun findCycle(activities: List<Activity>): List<String> {
        val byId = activities.associateBy { it.id }
        val state = HashMap<String, Int>()
        val path = ArrayList<String>()

        fun visit(id: String): List<String>? {
            state[id] = 1
            path.add(id)
            for (link in byId.getValue(id).links) {
                val next = link.predecessorId
                if (next !in byId) continue
                when (state[next]) {
                    1 -> return path.subList(path.indexOf(next), path.size).map { byId.getValue(it).code }
                    null -> visit(next)?.let { return it }
                }
            }
            path.removeAt(path.size - 1)
            state[id] = 2
            return null
        }
        for (activity in activities) if (state[activity.id] == null) visit(activity.id)?.let { return it }
        return emptyList()
    }
}
