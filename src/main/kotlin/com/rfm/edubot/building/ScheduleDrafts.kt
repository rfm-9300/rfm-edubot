package com.rfm.edubot.building

import com.rfm.edubot.building.model.Activity
import com.rfm.edubot.building.model.ActivityBaseline
import com.rfm.edubot.building.model.ActivityLink
import com.rfm.edubot.building.model.DependencyType
import com.rfm.edubot.building.model.WorkCalendar
import com.rfm.edubot.building.model.ZoneProgress
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber

// What staff type for the plan: on an edit an omitted (null) field keeps what is stored and an empty string clears it.

data class ActivityDraft(
    val code: String? = null,
    val name: String? = null,
    val group: String? = null,
    val phaseId: String? = null,
    /** Working days; zero is a milestone. */
    val durationDays: Int? = null,
    /** What it follows, as typed: "3, 5SS+2, 7FF-1". Blank clears them. */
    val predecessors: String? = null,
    val startNoEarlierThan: String? = null,
    val employeeId: String? = null,
    val supplierId: String? = null,
    /** Zero clears it, like the project's rates. */
    val leadDays: Int? = null,
    val notes: String? = null,
)

/** Where an activity stands: a percentage, or a percentage per zone, and the days it really started and finished. */
data class ProgressDraft(
    val progressPct: Int? = null,
    /** The zones and how far each is; empty clears them, null keeps them. */
    val zones: List<ZoneProgress>? = null,
    val actualStart: String? = null,
    val actualFinish: String? = null,
)

data class CalendarDraft(
    val start: String? = null,
    /** ISO day numbers, Monday 1 to Sunday 7. */
    val workDays: List<Int>? = null,
    val holidays: List<String>? = null,
)

/** What an imported activity follows: the code of the predecessor, how, and the lag in working days. */
data class ImportedLink(val code: String, val type: DependencyType = DependencyType.FS, val lagDays: Int = 0)

/** One row of a plan read from a file, before it becomes an [Activity]. */
data class ImportedActivity(
    val code: String,
    val name: String,
    val group: String? = null,
    val durationDays: Int = 1,
    val links: List<ImportedLink> = emptyList(),
    val startNoEarlierThan: LocalDate? = null,
    /** Null when the file doesn't say, so an activity already in the plan keeps its own. */
    val progressPct: Int? = null,
    val actualStart: LocalDate? = null,
    val actualFinish: LocalDate? = null,
    val notes: String? = null,
    /** The dates the file held the activity to, when it has them. */
    val baseline: ActivityBaseline? = null,
)

/**
 * A plan read from a file: its rows and, when the format has them, its first day and working calendar. [warnings]
 * are stable codes for what the file held that the plan can't (a recurring holiday, a constraint of another kind),
 * so the import goes through and says what it left out.
 */
data class ImportedPlan(
    val activities: List<ImportedActivity>,
    val start: LocalDate? = null,
    val calendar: WorkCalendar? = null,
    val warnings: List<String> = emptyList(),
)

/** Whether an import puts the plan in place of the project's activities or after them. */
enum class ImportMode { REPLACE, APPEND }

/**
 * What an activity waits for, as a line of text: "3" (finish to start), "5SS+2" (start to start, two working days
 * later), "7FF-1". The types read in English (FS, SS, FF, SF) or as Project writes them in Portuguese (TI, II, TT,
 * IT) and in Spanish (FC, CC, FF, CF); the lag is working days, with an optional "d". A code that contains a sign is read whole when it is a code
 * of the plan, so "A-10" is that activity unless only "A" exists.
 */
internal object PredecessorText {
    private val SUFFIX = Regex("^(FS|SS|FF|SF|TI|II|TT|IT|FC|CC|CF)?([+-]\\d{1,4})?[dD]?$", RegexOption.IGNORE_CASE)
    private val SHAPE = Regex("^[A-Za-z0-9][A-Za-z0-9._/-]*?(FS|SS|FF|SF|TI|II|TT|IT|FC|CC|CF)?([+-]\\d{1,4})?[dD]?$", RegexOption.IGNORE_CASE)

    private val TYPES = mapOf(
        "FS" to DependencyType.FS, "TI" to DependencyType.FS, "FC" to DependencyType.FS,
        "SS" to DependencyType.SS, "II" to DependencyType.SS, "CC" to DependencyType.SS,
        "FF" to DependencyType.FF, "TT" to DependencyType.FF,
        "SF" to DependencyType.SF, "IT" to DependencyType.SF, "CF" to DependencyType.SF,
    )

    /** The codes [text] names with their type and lag, or the token that couldn't be read (`invalid_links`) or isn't a code (`unknown_predecessor`). */
    fun parse(text: String, codes: Set<String>): Parsed<List<Triple<String, DependencyType, Int>>> {
        val byLower = codes.associateBy { it.lowercase() }
        val out = ArrayList<Triple<String, DependencyType, Int>>()
        for (raw in text.split(',', ';')) {
            val token = raw.trim()
            if (token.isEmpty()) continue
            var found: Triple<String, DependencyType, Int>? = null
            for (cut in token.length downTo 1) {
                val code = byLower[token.substring(0, cut).lowercase()] ?: continue
                val match = SUFFIX.matchEntire(token.substring(cut)) ?: continue
                val type = match.groupValues[1].takeIf { it.isNotEmpty() }?.let { TYPES.getValue(it.uppercase()) } ?: DependencyType.FS
                val lag = match.groupValues[2].takeIf { it.isNotEmpty() }?.toInt() ?: 0
                found = Triple(code, type, lag)
                break
            }
            if (found == null) {
                return Parsed.Bad(if (SHAPE.matches(token)) "unknown_predecessor" else "invalid_links", token)
            }
            out.add(found)
        }
        return Parsed.Good(out)
    }

    /** [links] as text, naming each predecessor by its code. */
    fun format(links: List<ActivityLink>, codeOf: (String) -> String?): String = links.mapNotNull { link ->
        val code = codeOf(link.predecessorId) ?: return@mapNotNull null
        // With a lag the type is always written, so a code ending in a sign and number ("A-1") can't be read as a lag.
        val type = if (link.type == DependencyType.FS && link.lagDays == 0) "" else link.type.name
        val lag = when {
            link.lagDays > 0 -> "+${link.lagDays}"
            link.lagDays < 0 -> link.lagDays.toString()
            else -> ""
        }
        "$code$type$lag"
    }.joinToString(", ")
}

/** A code people can type in a predecessor list: no spaces, commas or signs that could read as a lag. */
internal val ACTIVITY_CODE = Regex("^[A-Za-z0-9][A-Za-z0-9._/-]*$")

internal fun WorkCalendar.isoDays(): List<Int> = workDays.map(DayOfWeek::isoDayNumber).sorted()

/** The next free number as a code: one more than the largest all-digit code, so a plan numbered 1, 2, 3 goes on with 4. */
internal fun nextActivityCode(activities: List<Activity>): String {
    val taken = activities.map { it.code.lowercase() }.toSet()
    var n = (activities.mapNotNull { it.code.toIntOrNull() }.maxOrNull() ?: 0) + 1
    while (n.toString() in taken) n++
    return n.toString()
}
