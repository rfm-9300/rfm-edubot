package com.rfm.edubot.building

import com.rfm.edubot.building.model.Activity
import com.rfm.edubot.building.model.ActivityBaseline
import com.rfm.edubot.building.model.DependencyType
import com.rfm.edubot.building.model.ProjectSchedule
import com.rfm.edubot.building.model.WorkCalendar
import com.rfm.edubot.office.XlsxCell
import com.rfm.edubot.office.XlsxException
import com.rfm.edubot.office.XlsxReader
import com.rfm.edubot.office.XlsxSheet
import com.rfm.edubot.office.XlsxSheetData
import com.rfm.edubot.office.XlsxWriter
import com.rfm.edubot.office.XmlException
import com.rfm.edubot.office.child
import com.rfm.edubot.office.children
import com.rfm.edubot.office.elementName
import com.rfm.edubot.office.parseXmlSecurely
import com.rfm.edubot.office.text
import com.rfm.edubot.office.xmlEscape
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import org.w3c.dom.Element
import java.text.Normalizer
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * A plan file that couldn't be read: [error] is a stable code the dashboard words and [detail] what it is about. A
 * workbook's own mistakes are `row_…` codes whose detail starts with the sheet row ("3", or "3: 9" with the text
 * that couldn't be read), so the page can say where in the words of its language.
 */
class ScheduleFileException(val error: String, val detail: String? = null) : Exception(error)

/** A plan written as a file, ready to download. */
class ScheduleFile(val bytes: ByteArray, val fileName: String, val contentType: String)

enum class ScheduleFormat(val extension: String, val contentType: String) {
    /** Microsoft Project's XML (MSPDI), which Project, ProjectLibre, GanttProject and most planners open. */
    XML("xml", "application/xml"),
    XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
}

/**
 * Plans in and out of other tools: Microsoft Project XML (the export every planner offers) and Excel. What a file
 * holds that the plan can't (a recurring holiday, a constraint other than "not before") is left out and named in the
 * result's warnings, so an import never fails for the sake of something that isn't the logic of the plan.
 */
object ScheduleExchange {
    /** Reads [bytes] as either format, told apart by what they start with (an `.xlsx` is a zip). */
    fun read(bytes: ByteArray): ImportedPlan {
        if (bytes.isEmpty()) throw ScheduleFileException("empty_file")
        return if (bytes.size >= 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) ScheduleWorkbook.read(bytes) else ScheduleProjectXml.read(bytes)
    }

    fun write(format: ScheduleFormat, projectName: String, locale: String, schedule: ProjectSchedule, computed: ComputedSchedule): ScheduleFile {
        val bytes = when (format) {
            ScheduleFormat.XML -> ScheduleProjectXml.write(projectName, locale, schedule, computed)
            ScheduleFormat.XLSX -> ScheduleWorkbook.write(projectName, locale, schedule, computed)
        }
        val slug = Normalizer.normalize(projectName, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()
            .replace(Regex("[^a-z0-9]+"), "-").trim('-').take(60).ifEmpty { "plan" }
        return ScheduleFile(bytes, "schedule-$slug.${format.extension}", format.contentType)
    }
}

private fun dayPart(text: String?): LocalDate? = text?.trim()?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

// ---------------------------------------------------------------------------------------------------------------
// Microsoft Project XML
// ---------------------------------------------------------------------------------------------------------------

internal object ScheduleProjectXml {
    private const val MINUTES_PER_DAY = 480
    private const val SEPARATOR = " › "

    /** MSPDI numbers the weekdays from Sunday = 1. */
    private val WEEKDAYS = mapOf(
        1 to DayOfWeek.SUNDAY, 2 to DayOfWeek.MONDAY, 3 to DayOfWeek.TUESDAY, 4 to DayOfWeek.WEDNESDAY,
        5 to DayOfWeek.THURSDAY, 6 to DayOfWeek.FRIDAY, 7 to DayOfWeek.SATURDAY,
    )

    private val ELAPSED_LAG_FORMATS = setOf(4, 6, 8, 10, 12)
    private val PERCENT_LAG_FORMATS = setOf(19, 20)

    // -- reading

    private class Row(val uid: String, val task: Element, val group: String?)

    fun read(bytes: ByteArray): ImportedPlan {
        val root = try {
            parseXmlSecurely(bytes).documentElement
        } catch (e: XmlException) {
            throw ScheduleFileException("not_a_plan_file")
        }
        if (root.elementName != "Project") throw ScheduleFileException("not_a_plan_file")
        val warnings = linkedSetOf<String>()
        val minutesPerDay = root.text("MinutesPerDay")?.toIntOrNull()?.takeIf { it > 0 } ?: MINUTES_PER_DAY
        val calendar = calendarOf(root, warnings)

        val rows = ArrayList<Row>()
        val summaries = HashSet<String>()
        val stack = ArrayList<Pair<Int, String>>()
        for (task in root.child("Tasks")?.children("Task").orEmpty()) {
            val uid = task.text("UID") ?: continue
            if (task.text("IsNull") == "1") continue
            val level = task.text("OutlineLevel")?.toIntOrNull() ?: 1
            if (level <= 0) continue // the project's own summary row
            while (stack.isNotEmpty() && stack.last().first >= level) stack.removeAt(stack.lastIndex)
            if (task.text("Summary") == "1") {
                summaries.add(uid)
                stack.add(level to task.text("Name").orEmpty())
            } else {
                val path = stack.map { it.second }.filter { it.isNotBlank() }.joinToString(SEPARATOR)
                rows.add(Row(uid, task, path.takeLast(BuildingLimits.ACTIVITY_GROUP).ifEmpty { null }))
            }
        }
        if (rows.isEmpty()) throw ScheduleFileException("empty_plan")

        // A custom WBS is what the planner calls each task; the row number (ID) is what Project shows in its Predecessors column.
        val wbs = rows.map { it.task.text("WBS") }
        val custom = wbs.all { it != null && it.length <= BuildingLimits.ACTIVITY_CODE && ACTIVITY_CODE.matches(it) } &&
            wbs.map { it!!.lowercase() }.toSet().size == rows.size &&
            rows.any { it.task.text("WBS") != it.task.text("OutlineNumber") }
        val codes = rows.associate { row -> row.uid to (if (custom) row.task.text("WBS") else row.task.text("ID") ?: row.uid)!! }
        val durations = rows.associate { it.uid to durationDays(it.task, minutesPerDay) }

        val activities = rows.map { row ->
            val t = row.task
            val code = codes.getValue(row.uid)
            val constraint = t.text("ConstraintType")?.toIntOrNull() ?: 0
            if (constraint !in setOf(0, 2, 4)) warnings.add("constraints_skipped")
            val baseline = t.children("Baseline").firstOrNull { (it.text("Number") ?: "0") == "0" }?.let { b ->
                val start = dayPart(b.text("Start"))
                val finish = dayPart(b.text("Finish"))
                if (start != null && finish != null && finish >= start) ActivityBaseline(start, finish) else null
            }
            ImportedActivity(
                code = code,
                name = t.text("Name") ?: code,
                group = row.group,
                durationDays = durations.getValue(row.uid),
                links = t.children("PredecessorLink").mapNotNull { link -> linkOf(link, codes, summaries, durations, minutesPerDay, warnings) },
                startNoEarlierThan = if (constraint == 4 || constraint == 2) dayPart(t.text("ConstraintDate")) else null,
                progressPct = t.text("PercentComplete")?.toIntOrNull()?.coerceIn(0, 100),
                actualStart = dayPart(t.text("ActualStart")),
                actualFinish = dayPart(t.text("ActualFinish")),
                notes = t.text("Notes"),
                baseline = baseline,
            )
        }
        val start = dayPart(root.text("StartDate")) ?: rows.mapNotNull { dayPart(it.task.text("Start")) }.minOrNull()
        return ImportedPlan(activities, start, calendar, warnings.toList())
    }

    /** A task's length in working days, a part of a day counting as a whole one; a milestone, or no length at all, is zero. */
    private fun durationDays(task: Element, minutesPerDay: Int): Int {
        if (task.text("Milestone") == "1") return 0
        val minutes = task.text("Duration")?.let { runCatching { java.time.Duration.parse(it).toMinutes() }.getOrNull() } ?: return 1
        return ceil(minutes.toDouble() / minutesPerDay).toInt().coerceIn(0, Int.MAX_VALUE / 2)
    }

    private fun linkOf(
        link: Element, codes: Map<String, String>, summaries: Set<String>, durations: Map<String, Int>, minutesPerDay: Int, warnings: MutableSet<String>,
    ): ImportedLink? {
        val uid = link.text("PredecessorUID") ?: return null
        val code = codes[uid]
        if (code == null) {
            if (uid in summaries) warnings.add("summary_links_skipped")
            return null
        }
        val type = when (link.text("Type")?.toIntOrNull()) {
            0 -> DependencyType.FF
            2 -> DependencyType.SF
            3 -> DependencyType.SS
            else -> DependencyType.FS
        }
        // LinkLag is in tenths of a minute; of working time unless the lag is written in elapsed time or as a share of the predecessor.
        val tenths = link.text("LinkLag")?.toDoubleOrNull() ?: 0.0
        val format = link.text("LagFormat")?.toIntOrNull() ?: 7
        val days = when (format) {
            in PERCENT_LAG_FORMATS -> (durations[uid] ?: 0) * (tenths / 10.0) / 100.0
            in ELAPSED_LAG_FORMATS -> tenths / 10.0 / 1440.0
            else -> tenths / 10.0 / minutesPerDay
        }
        return ImportedLink(code, type, days.coerceIn(-100_000.0, 100_000.0).roundToInt())
    }

    private fun calendarOf(root: Element, warnings: MutableSet<String>): WorkCalendar? {
        val calendars = root.child("Calendars")?.children("Calendar").orEmpty()
        if (calendars.isEmpty()) return null
        val byUid = calendars.mapNotNull { c -> c.text("UID")?.let { it to c } }.toMap()
        val chain = ArrayList<Element>()
        var cursor: Element? = root.text("CalendarUID")?.let { byUid[it] } ?: calendars.firstOrNull { it.text("IsBaseCalendar") == "1" } ?: calendars.first()
        while (cursor != null && chain.size < 5 && cursor !in chain) {
            chain.add(cursor)
            cursor = cursor.text("BaseCalendarUID")?.let { byUid[it] }
        }

        val working = HashMap<DayOfWeek, Boolean>()
        for (calendar in chain) {
            for (day in calendar.child("WeekDays")?.children("WeekDay").orEmpty()) {
                val weekday = day.text("DayType")?.toIntOrNull()?.let { WEEKDAYS[it] } ?: continue
                val flag = day.text("DayWorking") ?: continue
                working.putIfAbsent(weekday, flag == "1")
            }
            if (calendar.child("WorkWeeks") != null) warnings.add("work_weeks_skipped")
        }
        val workDays = working.filterValues { it }.keys.ifEmpty { WorkCalendar.DEFAULT_WORK_DAYS }

        val holidays = sortedSetOf<LocalDate>()
        for (calendar in chain) {
            // Older files list the exceptions among the weekdays (DayType 0), newer ones in an Exceptions element.
            val exceptions = calendar.child("WeekDays")?.children("WeekDay").orEmpty().filter { it.text("DayType") == "0" } +
                calendar.child("Exceptions")?.children("Exception").orEmpty()
            for (exception in exceptions) {
                if (exception.text("DayWorking") == "1" || exception.child("WorkingTimes") != null && exception.text("DayWorking") != "0") {
                    warnings.add("working_exceptions_skipped")
                    continue
                }
                val type = exception.text("Type")?.toIntOrNull() ?: 1
                val period = exception.text("Period")?.toIntOrNull() ?: 1
                if (type != 1 || period != 1) {
                    warnings.add("recurring_holidays_skipped")
                    continue
                }
                val range = exception.child("TimePeriod") ?: continue
                val from = dayPart(range.text("FromDate")) ?: continue
                val to = dayPart(range.text("ToDate")) ?: from
                if (to < from) continue
                var day = from
                var length = 0
                while (day <= to && length++ < MAX_EXCEPTION_DAYS) {
                    if (day.dayOfWeek in workDays) holidays.add(day)
                    day = day.plus(1, DateTimeUnit.DAY)
                }
                if (day <= to) warnings.add("holidays_truncated")
            }
        }
        val kept = if (holidays.size > BuildingLimits.HOLIDAYS) {
            warnings.add("holidays_truncated")
            holidays.take(BuildingLimits.HOLIDAYS).toSet()
        } else holidays
        return WorkCalendar(workDays, kept)
    }

    private const val MAX_EXCEPTION_DAYS = 400

    // -- writing

    private class Entry(
        val uid: Int, val level: Int, val wbs: String, val outline: String, val name: String,
        val summary: Boolean, val scheduled: ScheduledActivity?, val children: List<ScheduledActivity> = emptyList(),
    )

    fun write(projectName: String, locale: String, schedule: ProjectSchedule, computed: ComputedSchedule): ByteArray {
        val axis = WorkAxis(schedule.calendar, schedule.start)
        val entries = entriesOf(computed.activities)
        val uidByActivity = entries.filter { it.scheduled != null }.associate { it.scheduled!!.activity.id to it.uid }
        val finish = computed.finish ?: schedule.start

        val xml = StringBuilder(64 * 1024)
        xml.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""").append('\n')
        xml.append("""<Project xmlns="http://schemas.microsoft.com/project">""").append('\n')
        xml.line("SaveVersion", "14")
        xml.line("Name", xmlEscape(projectName))
        xml.line("Title", xmlEscape(projectName))
        xml.line("ScheduleFromStart", "1")
        xml.line("StartDate", "${schedule.start}T08:00:00")
        xml.line("FinishDate", "${finish}T17:00:00")
        xml.line("CalendarUID", "1")
        xml.line("DefaultStartTime", "08:00:00")
        xml.line("DefaultFinishTime", "17:00:00")
        xml.line("MinutesPerDay", MINUTES_PER_DAY.toString())
        xml.line("MinutesPerWeek", (MINUTES_PER_DAY * schedule.calendar.workDays.size).toString())
        xml.line("DaysPerMonth", "20")
        xml.line("DefaultTaskType", "1")
        xml.line("DurationFormat", "7")
        calendarXml(xml, locale, schedule.calendar)
        xml.append("<Tasks>")
        for (entry in entries) taskXml(xml, entry, uidByActivity, axis)
        xml.append("</Tasks>\n</Project>\n")
        return xml.toString().toByteArray(Charsets.UTF_8)
    }

    /** The rows of the file: one summary row for each group, ahead of the activities in it. */
    private fun entriesOf(activities: List<ScheduledActivity>): List<Entry> {
        val buckets = LinkedHashMap<String?, MutableList<ScheduledActivity>>()
        for (a in activities) buckets.getOrPut(a.activity.group) { ArrayList() }.add(a)
        val entries = ArrayList<Entry>()
        var uid = 0
        var top = 0
        for ((group, members) in buckets) {
            if (group != null) {
                top++
                entries.add(Entry(++uid, 1, "$top", "$top", group, true, null, members))
                members.forEachIndexed { i, a -> entries.add(Entry(++uid, 2, a.activity.code, "$top.${i + 1}", a.activity.name, false, a)) }
            } else {
                for (a in members) {
                    top++
                    entries.add(Entry(++uid, 1, a.activity.code, "$top", a.activity.name, false, a))
                }
            }
        }
        return entries
    }

    private fun StringBuilder.line(name: String, value: String) {
        append('<').append(name).append('>').append(value).append("</").append(name).append(">\n")
    }

    private fun calendarXml(xml: StringBuilder, locale: String, calendar: WorkCalendar) {
        xml.append("<Calendars><Calendar>\n")
        xml.line("UID", "1")
        xml.line("Name", "Standard")
        xml.line("IsBaseCalendar", "1")
        xml.append("<WeekDays>")
        for ((number, day) in WEEKDAYS) {
            xml.append("<WeekDay><DayType>$number</DayType>")
            if (day in calendar.workDays) {
                xml.append("<DayWorking>1</DayWorking><WorkingTimes>")
                xml.append("<WorkingTime><FromTime>08:00:00</FromTime><ToTime>12:00:00</ToTime></WorkingTime>")
                xml.append("<WorkingTime><FromTime>13:00:00</FromTime><ToTime>17:00:00</ToTime></WorkingTime>")
                xml.append("</WorkingTimes>")
            } else xml.append("<DayWorking>0</DayWorking>")
            xml.append("</WeekDay>")
        }
        xml.append("</WeekDays>")
        if (calendar.holidays.isNotEmpty()) {
            val name = xmlEscape(BuildingCopy.t(locale, "sched.holiday"))
            xml.append("<Exceptions>")
            for (day in calendar.holidays.sorted()) {
                xml.append("<Exception><EnteredByOccurrences>0</EnteredByOccurrences>")
                xml.append("<TimePeriod><FromDate>${day}T00:00:00</FromDate><ToDate>${day}T23:59:00</ToDate></TimePeriod>")
                xml.append("<Occurrences>1</Occurrences><Name>$name</Name><Type>1</Type><Period>1</Period><DayWorking>0</DayWorking></Exception>")
            }
            xml.append("</Exceptions>")
        }
        xml.append("</Calendar></Calendars>\n")
    }

    private fun taskXml(xml: StringBuilder, entry: Entry, uidByActivity: Map<String, Int>, axis: WorkAxis) {
        val a = entry.scheduled
        val first = a?.start ?: entry.children.minOf { it.start }
        val last = a?.finish ?: entry.children.maxOf { it.finish }
        val days = a?.activity?.durationDays ?: (axis.between(first, last) + 1)
        val milestone = a?.activity?.isMilestone == true
        xml.append("<Task>\n")
        xml.line("UID", entry.uid.toString())
        xml.line("ID", entry.uid.toString())
        xml.line("Name", xmlEscape(entry.name))
        xml.line("Type", "1")
        xml.line("IsNull", "0")
        xml.line("WBS", xmlEscape(entry.wbs))
        xml.line("OutlineNumber", entry.outline)
        xml.line("OutlineLevel", entry.level.toString())
        xml.line("Priority", "500")
        xml.line("Start", "${first}T${if (milestone) "17:00:00" else "08:00:00"}")
        xml.line("Finish", "${last}T17:00:00")
        xml.line("Duration", "PT${days * 8}H0M0S")
        xml.line("DurationFormat", "7")
        xml.line("Milestone", if (milestone) "1" else "0")
        xml.line("Summary", if (entry.summary) "1" else "0")
        if (a != null) {
            xml.line("PercentComplete", a.progressPct.toString())
            a.activity.actualStart?.let { xml.line("ActualStart", "${it}T08:00:00") }
            a.activity.actualFinish?.let { xml.line("ActualFinish", "${it}T17:00:00") }
            val notBefore = a.activity.startNoEarlierThan
            xml.line("ConstraintType", if (notBefore != null) "4" else "0")
            if (notBefore != null) xml.line("ConstraintDate", "${notBefore}T08:00:00")
            a.activity.notes?.let { xml.line("Notes", xmlEscape(it)) }
            for (link in a.activity.links) {
                val uid = uidByActivity[link.predecessorId] ?: continue
                xml.append("<PredecessorLink>")
                xml.append("<PredecessorUID>$uid</PredecessorUID>")
                xml.append("<Type>${when (link.type) { DependencyType.FF -> 0; DependencyType.FS -> 1; DependencyType.SF -> 2; DependencyType.SS -> 3 }}</Type>")
                xml.append("<CrossProject>0</CrossProject>")
                xml.append("<LinkLag>${link.lagDays * MINUTES_PER_DAY * 10}</LinkLag><LagFormat>7</LagFormat>")
                xml.append("</PredecessorLink>\n")
            }
            a.activity.baseline?.let { b ->
                xml.append("<Baseline><Number>0</Number><Start>${b.start}T08:00:00</Start><Finish>${b.finish}T17:00:00</Finish>")
                xml.append("<Duration>PT${(axis.between(b.start, b.finish) + 1).coerceAtLeast(if (milestone) 0 else 1) * 8}H0M0S</Duration><DurationFormat>7</DurationFormat></Baseline>\n")
            }
        } else {
            xml.line("PercentComplete", summaryProgress(entry.children).toString())
        }
        xml.append("</Task>\n")
    }

    private fun summaryProgress(children: List<ScheduledActivity>): Int {
        val weight = children.sumOf { maxOf(1, it.activity.durationDays) }
        return (children.sumOf { maxOf(1, it.activity.durationDays) * it.progressPct }.toDouble() / weight).roundToInt()
    }
}

// ---------------------------------------------------------------------------------------------------------------
// Excel
// ---------------------------------------------------------------------------------------------------------------

internal object ScheduleWorkbook {
    private enum class Field {
        CODE, NAME, GROUP, DURATION, PREDECESSORS, NOT_BEFORE, START, FINISH, PROGRESS, ACTUAL_START, ACTUAL_FINISH, NOTES, BASELINE_START, BASELINE_FINISH,
    }

    /**
     * What each column may be called, read after dropping accents, case and anything in brackets. The columns the plan
     * writes for the forecast ("Forecast start", "Float"…) are deliberately not here: they are results, not input.
     */
    private val ALIASES: Map<Field, Set<String>> = mapOf(
        Field.CODE to setOf("code", "codigo", "cod", "id", "ref", "reference", "referencia", "wbs", "item", "n", "no", "num", "numero", "number", "#"),
        Field.NAME to setOf("activity", "atividade", "actividad", "name", "nome", "nombre", "task", "tarefa", "tarea", "description", "descricao", "descripcion", "designacao", "denominacion"),
        Field.GROUP to setOf("group", "grupo", "phase", "fase", "stage", "etapa", "chapter", "capitulo", "section", "seccao", "seccion"),
        Field.DURATION to setOf("duration", "duracao", "duracion", "dur", "days", "dias"),
        Field.PREDECESSORS to setOf(
            "predecessors", "predecessor", "predecessoras", "predecessores", "predecesoras", "predecesores", "antecessoras", "antecessores",
            "precedentes", "dependencies", "dependencias", "depends on", "depende de",
        ),
        Field.NOT_BEFORE to setOf("start no earlier than", "no earlier than", "inicio nao antes de", "inicio no antes de", "comienzo no antes de", "inicio minimo"),
        Field.START to setOf("start", "start date", "begin", "inicio", "data inicio", "data de inicio", "comienzo", "fecha inicio", "fecha de inicio"),
        Field.FINISH to setOf("finish", "finish date", "end", "end date", "fim", "data fim", "data de fim", "termino", "data de termino", "fin", "fecha fin", "fecha de fin", "final"),
        Field.PROGRESS to setOf("progress %", "progress", "% complete", "percent complete", "completion", "progresso %", "progresso", "% concluido", "% conclusao", "avance %", "avance", "% avance", "% completo", "%"),
        Field.ACTUAL_START to setOf("actual start", "inicio real", "comienzo real", "real start"),
        Field.ACTUAL_FINISH to setOf("actual finish", "actual end", "fim real", "termino real", "fin real"),
        Field.NOTES to setOf("notes", "note", "notas", "nota", "observacoes", "observaciones", "comments", "comentarios", "obs"),
        Field.BASELINE_START to setOf("baseline start", "inicio da linha de base", "inicio de la linea base"),
        Field.BASELINE_FINISH to setOf("baseline finish", "fim da linha de base", "fin de la linea base"),
    )

    private val DURATION = Regex("^(\\d+(?:[.,]\\d+)?)\\s*(?:d|dia|dias|day|days|dia util|dias uteis|dias laborables)?$", RegexOption.IGNORE_CASE)
    private val SLASH_DATE = Regex("^(\\d{1,2})[/.\\-](\\d{1,2})[/.\\-](\\d{2}|\\d{4})(?:[ T].*)?$")

    private fun normalize(header: String): String {
        val noBrackets = header.replace(Regex("\\([^)]*\\)"), " ")
        val bare = Normalizer.normalize(noBrackets, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()
        return bare.replace(Regex("[^a-z0-9%#]+"), " ").trim()
    }

    // -- reading

    fun read(bytes: ByteArray): ImportedPlan {
        val sheets = try {
            XlsxReader.read(bytes)
        } catch (e: XlsxException) {
            throw ScheduleFileException("not_a_plan_file", e.message)
        }
        for (sheet in sheets) readSheet(sheet)?.let { return it }
        throw ScheduleFileException("no_plan_found")
    }

    private class Raw(val line: Int, val cells: Map<Field, String>)

    private fun readSheet(sheet: XlsxSheet): ImportedPlan? {
        val headerAt = sheet.rows.take(30).indexOfFirst { row -> row.any { normalize(it) in ALIASES.getValue(Field.NAME) } }
        if (headerAt < 0) return null
        val columns = HashMap<Field, Int>()
        sheet.rows[headerAt].forEachIndexed { index, header ->
            val key = normalize(header)
            if (key.isEmpty()) return@forEachIndexed
            val field = ALIASES.entries.firstOrNull { key in it.value }?.key ?: return@forEachIndexed
            columns.putIfAbsent(field, index)
        }
        val raws = ArrayList<Raw>()
        for (index in headerAt + 1 until sheet.rows.size) {
            val row = sheet.rows[index]
            val cells = HashMap<Field, String>()
            for ((field, column) in columns) row.getOrNull(column)?.trim()?.takeIf { it.isNotEmpty() }?.let { cells[field] = it }
            if (cells.isNotEmpty()) raws.add(Raw(index + 1, cells))
        }
        if (raws.isEmpty()) return null

        val explicit = raws.mapNotNull { it.cells[Field.CODE]?.lowercase() }.toSet()
        var next = 1
        fun freeCode(): String {
            while (next.toString() in explicit) next++
            return (next++).toString()
        }
        val codes = raws.map { it.cells[Field.CODE] ?: freeCode() }
        val known = codes.toSet()

        val activities = raws.mapIndexed { i, raw ->
            val c = raw.cells
            val code = codes[i]
            val start = c[Field.START]?.let { dateOf(it, raw.line) }
            val finish = c[Field.FINISH]?.let { dateOf(it, raw.line) }
            val links = c[Field.PREDECESSORS]?.let { text ->
                when (val read = PredecessorText.parse(text, known)) {
                    is Parsed.Bad -> throw ScheduleFileException("row_${read.error}", "${raw.line}: ${read.detail}")
                    is Parsed.Good -> read.value.map { (target, type, lag) -> ImportedLink(target, type, lag) }
                }
            }.orEmpty()
            val baselineStart = c[Field.BASELINE_START]?.let { dateOf(it, raw.line) }
            val baselineFinish = c[Field.BASELINE_FINISH]?.let { dateOf(it, raw.line) }
            ImportedActivity(
                code = code,
                name = c[Field.NAME] ?: code,
                group = c[Field.GROUP],
                durationDays = c[Field.DURATION]?.let { durationOf(it, raw.line) } ?: if (start != null && finish != null) spanDays(start, finish) else 1,
                links = links,
                // A start date is what pins an activity that follows nothing; one that follows others starts when they allow it.
                startNoEarlierThan = c[Field.NOT_BEFORE]?.let { dateOf(it, raw.line) } ?: if (links.isEmpty()) start else null,
                progressPct = c[Field.PROGRESS]?.let { progressOf(it, raw.line) },
                actualStart = c[Field.ACTUAL_START]?.let { dateOf(it, raw.line) },
                actualFinish = c[Field.ACTUAL_FINISH]?.let { dateOf(it, raw.line) },
                notes = c[Field.NOTES],
                baseline = if (baselineStart != null && baselineFinish != null && baselineFinish >= baselineStart) ActivityBaseline(baselineStart, baselineFinish) else null,
            )
        }
        return ImportedPlan(activities)
    }

    private fun spanDays(start: LocalDate, finish: LocalDate): Int {
        if (finish < start) return 1
        return (WorkAxis(WorkCalendar(), start).between(start, finish) + 1).coerceAtLeast(1)
    }

    private fun durationOf(text: String, line: Int): Int {
        val match = DURATION.matchEntire(Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").trim())
            ?: throw ScheduleFileException("row_invalid_duration", "$line")
        return ceil(match.groupValues[1].replace(',', '.').toDouble()).toInt()
    }

    private fun progressOf(text: String, line: Int): Int {
        val value = text.trim().removeSuffix("%").trim().replace(',', '.').toDoubleOrNull() ?: throw ScheduleFileException("row_invalid_progress", "$line")
        if (value < 0 || value > 100) throw ScheduleFileException("row_invalid_progress", "$line")
        return value.roundToInt()
    }

    /** ISO dates, and day-first dates as written in Portugal and Spain (21/10/2026, 21-10-26). */
    private fun dateOf(text: String, line: Int): LocalDate {
        val t = text.trim()
        if (t.length >= 10 && (t.length == 10 || t[10] == 'T' || t[10] == ' ')) dayPart(t)?.let { return it }
        SLASH_DATE.matchEntire(t)?.let { m ->
            val year = m.groupValues[3].toInt().let { if (it < 100) 2000 + it else it }
            runCatching { LocalDate(year, m.groupValues[2].toInt(), m.groupValues[1].toInt()) }.getOrNull()?.let { return it }
        }
        throw ScheduleFileException("row_invalid_date", "$line")
    }

    // -- writing

    fun write(projectName: String, locale: String, schedule: ProjectSchedule, computed: ComputedSchedule): ByteArray {
        fun t(key: String) = BuildingCopy.t(locale, key)
        val header = listOf(
            "sched.code", "sched.activity", "sched.group", "sched.duration", "sched.predecessors", "sched.forecastStart", "sched.forecastFinish",
            "sched.float", "sched.critical", "sched.progress", "sched.notBefore", "sched.actualStart", "sched.actualFinish",
            "sched.baselineStart", "sched.baselineFinish", "sched.notes",
        ).map { XlsxCell.Text(t(it), bold = true) }
        val codeOf = schedule.activities.associate { it.id to it.code }
        val rows = ArrayList<List<XlsxCell>>()
        rows.add(header)
        for (s in computed.activities) {
            val a: Activity = s.activity
            rows.add(
                listOf(
                    XlsxCell.Text(a.code),
                    XlsxCell.Text(a.name),
                    a.group?.let { XlsxCell.Text(it) } ?: XlsxCell.Blank,
                    XlsxCell.Number(a.durationDays.toDouble()),
                    XlsxCell.Text(PredecessorText.format(a.links) { codeOf[it] }),
                    XlsxCell.Date(s.start),
                    XlsxCell.Date(s.finish),
                    s.floatDays?.let { XlsxCell.Number(it.toDouble()) } ?: XlsxCell.Blank,
                    XlsxCell.Text(t(if (s.critical) "sched.yes" else "sched.no")),
                    XlsxCell.Number(s.progressPct.toDouble()),
                    a.startNoEarlierThan?.let { XlsxCell.Date(it) } ?: XlsxCell.Blank,
                    a.actualStart?.let { XlsxCell.Date(it) } ?: XlsxCell.Blank,
                    a.actualFinish?.let { XlsxCell.Date(it) } ?: XlsxCell.Blank,
                    a.baseline?.let { XlsxCell.Date(it.start) } ?: XlsxCell.Blank,
                    a.baseline?.let { XlsxCell.Date(it.finish) } ?: XlsxCell.Blank,
                    a.notes?.let { XlsxCell.Text(it) } ?: XlsxCell.Blank,
                ),
            )
        }
        return XlsxWriter.write(listOf(XlsxSheetData(t("sched.sheet").ifBlank { projectName }, rows, widths = listOf(10, 44, 24, 14, 20, 14, 14, 12, 10, 12, 20, 14, 14, 18, 18, 40))))
    }
}
