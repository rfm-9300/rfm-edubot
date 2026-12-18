package com.rfm.edubot.building

import com.rfm.edubot.building.model.Activity
import com.rfm.edubot.building.model.ActivityBaseline
import com.rfm.edubot.building.model.ActivityLink
import com.rfm.edubot.building.model.DependencyType
import com.rfm.edubot.building.model.ProjectSchedule
import com.rfm.edubot.building.model.WorkCalendar
import com.rfm.edubot.office.XlsxCell
import com.rfm.edubot.office.XlsxReader
import com.rfm.edubot.office.XlsxSheetData
import com.rfm.edubot.office.XlsxWriter
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import org.bson.types.ObjectId
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScheduleExchangeTest {
    private val epoch = Instant.fromEpochMilliseconds(0)
    private val monday = LocalDate.parse("2026-10-05")

    private fun day(value: String) = LocalDate.parse(value)

    private fun link(code: String, type: DependencyType = DependencyType.FS, lag: Int = 0) = ActivityLink("id-$code", type, lag)

    /** A plan that uses everything the formats carry. */
    private fun fullPlan(): ProjectSchedule {
        val activities = listOf(
            Activity(
                id = "id-S-1", code = "S-1", name = "Execução <fase 1> & \"teste\"", group = "Estrutura", durationDays = 3,
                startNoEarlierThan = day("2026-10-06"), progressPct = 100, actualStart = day("2026-10-06"), actualFinish = day("2026-10-08"),
                notes = "Primeira linha\nSegunda & <última>", baseline = ActivityBaseline(day("2026-10-05"), day("2026-10-07")),
            ),
            Activity(id = "id-S-2", code = "S-2", name = "Betonagem", group = "Estrutura", durationDays = 2, links = listOf(link("S-1", DependencyType.FS, 1)), progressPct = 40, actualStart = day("2026-10-12")),
            Activity(id = "id-M.1", code = "M.1", name = "Estrutura concluída", group = "Estrutura", durationDays = 0, links = listOf(link("S-2"))),
            Activity(
                id = "id-X/9", code = "X/9", name = "Impermeabilização", durationDays = 4,
                links = listOf(link("S-1", DependencyType.SS, 2), link("S-2", DependencyType.FF, -1), link("M.1", DependencyType.SF, 0)),
            ),
            Activity(id = "id-A", code = "A", name = "Ligação", durationDays = 1, links = listOf(link("X/9"))),
        )
        return ProjectSchedule(
            tenantId = ObjectId(), projectId = ObjectId(), start = monday,
            calendar = WorkCalendar(
                workDays = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY, DayOfWeek.SATURDAY),
                holidays = setOf(day("2026-11-02"), day("2026-12-25")),
            ),
            activities = activities, createdAt = epoch, updatedAt = epoch,
        )
    }

    private fun computed(schedule: ProjectSchedule): ComputedSchedule {
        val result = ScheduleEngine.compute(schedule, day("2026-10-20"), forecast = false)
        assertIs<ScheduleResult.Ok>(result)
        return result.schedule
    }

    /** What an imported row says about its links, by the codes of the plan. */
    private fun ImportedActivity.linkText() = links.joinToString(",") { "${it.code}:${it.type}:${it.lagDays}" }

    private fun Activity.linkText(plan: ProjectSchedule) =
        links.joinToString(",") { "${plan.activities.first { a -> a.id == it.predecessorId }.code}:${it.type}:${it.lagDays}" }

    private fun assertSamePlan(original: ProjectSchedule, imported: ImportedPlan, keepsGroupOrder: Boolean = true) {
        assertEquals(original.activities.map { it.code }.sorted(), imported.activities.map { it.code }.sorted())
        for (a in original.activities) {
            val row = imported.activities.first { it.code == a.code }
            assertEquals(a.name, row.name, "name of ${a.code}")
            assertEquals(a.group, row.group, "group of ${a.code}")
            assertEquals(a.durationDays, row.durationDays, "duration of ${a.code}")
            assertEquals(a.linkText(original), row.linkText(), "links of ${a.code}")
            assertEquals(a.startNoEarlierThan, row.startNoEarlierThan, "not before of ${a.code}")
            assertEquals(a.progressPct, row.progressPct, "progress of ${a.code}")
            assertEquals(a.actualStart, row.actualStart, "actual start of ${a.code}")
            assertEquals(a.actualFinish, row.actualFinish, "actual finish of ${a.code}")
            assertEquals(a.notes, row.notes, "notes of ${a.code}")
            assertEquals(a.baseline, row.baseline, "baseline of ${a.code}")
        }
        if (keepsGroupOrder) assertEquals(original.activities.map { it.code }, imported.activities.map { it.code })
    }

    // -- Microsoft Project XML

    @Test
    fun `a plan written as project xml reads back as the same plan`() {
        val plan = fullPlan()
        val file = ScheduleExchange.write(ScheduleFormat.XML, "Edifício A", "pt", plan, computed(plan))
        assertEquals("schedule-edificio-a.xml", file.fileName)
        val imported = ScheduleExchange.read(file.bytes)
        // The groups come out together, so the order of the activities that were not together may differ; the plan doesn't.
        assertSamePlan(plan, imported, keepsGroupOrder = false)
        assertEquals(plan.start, imported.start)
        assertEquals(plan.calendar, imported.calendar)
        assertEquals(emptyList(), imported.warnings)
    }

    @Test
    fun `a plan with no groups keeps the order of its activities through project xml`() {
        val plan = fullPlan().let { p -> p.copy(activities = p.activities.map { it.copy(group = null) }) }
        val imported = ScheduleExchange.read(ScheduleExchange.write(ScheduleFormat.XML, "Plano", "en", plan, computed(plan)).bytes)
        assertSamePlan(plan, imported)
    }

    @Test
    fun `codes that are plain numbers survive project xml with and without groups`() {
        val numbered = fullPlan().let { p -> p.copy(activities = p.activities.mapIndexed { i, a -> a.copy(code = "${i + 1}") }) }
        for (plan in listOf(numbered, numbered.copy(activities = numbered.activities.map { it.copy(group = null) }))) {
            val imported = ScheduleExchange.read(ScheduleExchange.write(ScheduleFormat.XML, "Plano", "en", plan, computed(plan)).bytes)
            assertEquals(plan.activities.map { it.code }.sorted(), imported.activities.map { it.code }.sorted())
        }
    }

    @Test
    fun `the exported project xml carries the calendar and the logic in the shape project reads`() {
        val plan = fullPlan()
        val xml = String(ScheduleExchange.write(ScheduleFormat.XML, "Plano", "en", plan, computed(plan)).bytes, Charsets.UTF_8)
        assertTrue(xml.startsWith("<?xml"), xml.take(40))
        assertTrue("<Project xmlns=\"http://schemas.microsoft.com/project\">" in xml)
        assertTrue("<MinutesPerDay>480</MinutesPerDay>" in xml)
        // Saturday (7) works in this plan, Sunday (1) does not.
        assertTrue(Regex("<DayType>7</DayType><DayWorking>1</DayWorking>").containsMatchIn(xml))
        assertTrue(Regex("<DayType>1</DayType><DayWorking>0</DayWorking>").containsMatchIn(xml))
        assertTrue("<FromDate>2026-12-25T00:00:00</FromDate>" in xml)
        // Betonagem follows the first activity finish to start with one day of lag: type 1, 480 minutes in tenths.
        assertTrue("<Type>1</Type><CrossProject>0</CrossProject><LinkLag>4800</LinkLag><LagFormat>7</LagFormat>" in xml)
        assertTrue("<Duration>PT24H0M0S</Duration>" in xml, "three days of eight hours")
        assertTrue("<Milestone>1</Milestone>" in xml)
        // Markup in names is escaped, not interpreted.
        assertTrue("Execução &lt;fase 1&gt; &amp; &quot;teste&quot;" in xml)
    }

    private val projectLikeFile = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <Project xmlns="http://schemas.microsoft.com/project">
          <SaveVersion>14</SaveVersion><Name>Edifício A</Name><StartDate>2026-10-05T08:00:00</StartDate>
          <CalendarUID>1</CalendarUID><MinutesPerDay>480</MinutesPerDay>
          <Calendars><Calendar><UID>1</UID><Name>Standard</Name><IsBaseCalendar>1</IsBaseCalendar>
            <WeekDays>
              <WeekDay><DayType>1</DayType><DayWorking>0</DayWorking></WeekDay>
              <WeekDay><DayType>2</DayType><DayWorking>1</DayWorking></WeekDay>
              <WeekDay><DayType>3</DayType><DayWorking>1</DayWorking></WeekDay>
              <WeekDay><DayType>4</DayType><DayWorking>1</DayWorking></WeekDay>
              <WeekDay><DayType>5</DayType><DayWorking>1</DayWorking></WeekDay>
              <WeekDay><DayType>6</DayType><DayWorking>1</DayWorking></WeekDay>
              <WeekDay><DayType>7</DayType><DayWorking>0</DayWorking></WeekDay>
              <WeekDay><DayType>0</DayType><TimePeriod><FromDate>2026-12-24T00:00:00</FromDate><ToDate>2026-12-25T23:59:00</ToDate></TimePeriod><DayWorking>0</DayWorking></WeekDay>
            </WeekDays>
            <Exceptions>
              <Exception><EnteredByOccurrences>0</EnteredByOccurrences><TimePeriod><FromDate>2026-11-02T00:00:00</FromDate><ToDate>2026-11-02T23:59:00</ToDate></TimePeriod><Occurrences>1</Occurrences><Name>Finados</Name><Type>1</Type><Period>1</Period><DayWorking>0</DayWorking></Exception>
              <Exception><EnteredByOccurrences>1</EnteredByOccurrences><TimePeriod><FromDate>2026-12-08T00:00:00</FromDate><ToDate>2030-12-08T23:59:00</ToDate></TimePeriod><Occurrences>5</Occurrences><Name>Anual</Name><Type>4</Type><Period>1</Period><DayWorking>0</DayWorking></Exception>
              <Exception><TimePeriod><FromDate>2026-10-10T00:00:00</FromDate><ToDate>2026-10-10T23:59:00</ToDate></TimePeriod><Type>1</Type><DayWorking>1</DayWorking></Exception>
            </Exceptions>
          </Calendar></Calendars>
          <Tasks>
            <Task><UID>0</UID><ID>0</ID><Name>Edifício A</Name><OutlineNumber>0</OutlineNumber><OutlineLevel>0</OutlineLevel><Summary>1</Summary></Task>
            <Task><UID>1</UID><ID>1</ID><Name>Estrutura</Name><WBS>1</WBS><OutlineNumber>1</OutlineNumber><OutlineLevel>1</OutlineLevel><Summary>1</Summary></Task>
            <Task><UID>2</UID><ID>2</ID><Name>Fundações</Name><WBS>1.1</WBS><OutlineNumber>1.1</OutlineNumber><OutlineLevel>2</OutlineLevel><Duration>PT40H0M0S</Duration>
              <PercentComplete>100</PercentComplete><ActualStart>2026-10-05T08:00:00</ActualStart><ActualFinish>2026-10-09T17:00:00</ActualFinish>
              <ConstraintType>4</ConstraintType><ConstraintDate>2026-10-05T08:00:00</ConstraintDate>
              <Baseline><Number>0</Number><Start>2026-10-05T08:00:00</Start><Finish>2026-10-09T17:00:00</Finish></Baseline></Task>
            <Task><UID>3</UID><ID>3</ID><Name>Pilares</Name><WBS>1.2</WBS><OutlineNumber>1.2</OutlineNumber><OutlineLevel>2</OutlineLevel><Duration>PT24H0M0S</Duration>
              <PredecessorLink><PredecessorUID>2</PredecessorUID><Type>1</Type><LinkLag>4800</LinkLag><LagFormat>7</LagFormat></PredecessorLink></Task>
            <Task><UID>4</UID><ID>4</ID><Name>Cofragem</Name><WBS>1.3</WBS><OutlineNumber>1.3</OutlineNumber><OutlineLevel>2</OutlineLevel><Duration>PT4H0M0S</Duration>
              <PredecessorLink><PredecessorUID>3</PredecessorUID><Type>3</Type><LinkLag>-4800</LinkLag><LagFormat>7</LagFormat></PredecessorLink></Task>
            <Task><UID>99</UID><ID>5</ID><IsNull>1</IsNull></Task>
            <Task><UID>5</UID><ID>6</ID><Name>Estrutura concluída</Name><WBS>2</WBS><OutlineNumber>2</OutlineNumber><OutlineLevel>1</OutlineLevel><Duration>PT0H0M0S</Duration><Milestone>1</Milestone>
              <PredecessorLink><PredecessorUID>1</PredecessorUID><Type>1</Type></PredecessorLink>
              <PredecessorLink><PredecessorUID>4</PredecessorUID><Type>0</Type></PredecessorLink></Task>
            <Task><UID>6</UID><ID>7</ID><Name>Acabamentos</Name><WBS>3</WBS><OutlineNumber>3</OutlineNumber><OutlineLevel>1</OutlineLevel><Summary>1</Summary></Task>
            <Task><UID>7</UID><ID>8</ID><Name>Pintura</Name><WBS>3.1</WBS><OutlineNumber>3.1</OutlineNumber><OutlineLevel>2</OutlineLevel><Duration>PT16H0M0S</Duration>
              <ConstraintType>3</ConstraintType><ConstraintDate>2026-12-01T08:00:00</ConstraintDate><Notes>Duas demãos</Notes>
              <PredecessorLink><PredecessorUID>5</PredecessorUID><Type>1</Type><LinkLag>14400</LinkLag><LagFormat>8</LagFormat></PredecessorLink>
              <PredecessorLink><PredecessorUID>3</PredecessorUID><Type>2</Type><LinkLag>500</LinkLag><LagFormat>19</LagFormat></PredecessorLink></Task>
          </Tasks>
        </Project>"""

    @Test
    fun `a file saved by a planner is read with its groups links calendar and progress`() {
        val imported = ScheduleExchange.read(projectLikeFile.toByteArray())
        assertEquals(day("2026-10-05"), imported.start)
        assertEquals(listOf("2", "3", "4", "6", "8"), imported.activities.map { it.code }, "the row numbers Project shows, with the blank and summary rows left out")
        val byCode = imported.activities.associateBy { it.code }

        val foundations = byCode.getValue("2")
        assertEquals("Fundações", foundations.name)
        assertEquals("Estrutura", foundations.group)
        assertEquals(5, foundations.durationDays)
        assertEquals(100, foundations.progressPct)
        assertEquals(day("2026-10-05"), foundations.actualStart)
        assertEquals(day("2026-10-09"), foundations.actualFinish)
        assertEquals(day("2026-10-05"), foundations.startNoEarlierThan)
        assertEquals(ActivityBaseline(day("2026-10-05"), day("2026-10-09")), foundations.baseline)

        assertEquals("2:FS:1", byCode.getValue("3").linkText(), "a day of lag, in the tenths of minutes Project stores")
        assertEquals(3, byCode.getValue("3").durationDays)
        assertEquals("3:SS:-1", byCode.getValue("4").linkText(), "a negative lag, start to start")
        assertEquals(1, byCode.getValue("4").durationDays, "half a day counts as a day")

        val milestone = byCode.getValue("6")
        assertEquals(0, milestone.durationDays)
        assertNull(milestone.group, "it sits outside the Estrutura summary")
        assertEquals("4:FF:0", milestone.linkText(), "the link to a summary row is left out")

        val painting = byCode.getValue("8")
        assertEquals("Acabamentos", painting.group)
        assertEquals(2, painting.durationDays)
        assertEquals("Duas demãos", painting.notes)
        assertNull(painting.startNoEarlierThan, "a must-finish-on constraint is not a start constraint")
        assertEquals("6:FS:1,3:SF:2", painting.linkText(), "an elapsed day, and half of a three day predecessor")

        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY), imported.calendar!!.workDays)
        assertEquals(setOf(day("2026-11-02"), day("2026-12-24"), day("2026-12-25")), imported.calendar!!.holidays, "both ways a file lists days off, one-day and ranged")
        assertEquals(
            setOf("summary_links_skipped", "constraints_skipped", "recurring_holidays_skipped", "working_exceptions_skipped"),
            imported.warnings.toSet(),
        )
    }

    @Test
    fun `a custom wbs is the code of an activity and an automatic one is not`() {
        fun file(wbs: (Int) -> String) = """<Project><Tasks>
            ${(1..3).joinToString("") { i -> "<Task><UID>$i</UID><ID>$i</ID><Name>T$i</Name><WBS>${wbs(i)}</WBS><OutlineNumber>$i</OutlineNumber><OutlineLevel>1</OutlineLevel><Duration>PT8H0M0S</Duration></Task>" }}
            </Tasks></Project>""".toByteArray()
        assertEquals(listOf("A.1", "A.2", "B"), ScheduleExchange.read(file { listOf("A.1", "A.2", "B")[it - 1] }).activities.map { it.code })
        assertEquals(listOf("1", "2", "3"), ScheduleExchange.read(file { "$it" }).activities.map { it.code }, "WBS equal to the outline number is Project's own numbering")
        assertEquals(listOf("1", "2", "3"), ScheduleExchange.read(file { "dup" }).activities.map { it.code }, "WBS that repeats can't name the activities")
    }

    @Test
    fun `a file that is not a project plan is refused`() {
        assertEquals("empty_file", assertFailsWith<ScheduleFileException> { ScheduleExchange.read(ByteArray(0)) }.error)
        assertEquals("not_a_plan_file", assertFailsWith<ScheduleFileException> { ScheduleExchange.read("hello".toByteArray()) }.error)
        assertEquals("not_a_plan_file", assertFailsWith<ScheduleFileException> { ScheduleExchange.read("<html><body/></html>".toByteArray()) }.error)
        assertEquals("empty_plan", assertFailsWith<ScheduleFileException> { ScheduleExchange.read("<Project><Tasks/></Project>".toByteArray()) }.error)
    }

    @Test
    fun `an xml file with a doctype is refused before anything in it is read`() {
        val external = """<?xml version="1.0"?><!DOCTYPE Project [<!ENTITY secret SYSTEM "file:///etc/hosts">]><Project><Tasks><Task><UID>1</UID><Name>&secret;</Name></Task></Tasks></Project>"""
        assertEquals("not_a_plan_file", assertFailsWith<ScheduleFileException> { ScheduleExchange.read(external.toByteArray()) }.error)
        val laughs = """<?xml version="1.0"?><!DOCTYPE Project [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "&a;&a;&a;&a;&a;&a;&a;&a;&a;&a;">]><Project><Tasks><Task><UID>1</UID><Name>&b;</Name></Task></Tasks></Project>"""
        assertEquals("not_a_plan_file", assertFailsWith<ScheduleFileException> { ScheduleExchange.read(laughs.toByteArray()) }.error)
    }

    // -- Excel

    @Test
    fun `a plan written as a workbook reads back as the same plan in each language`() {
        val plan = fullPlan()
        for (locale in listOf("en", "pt", "es")) {
            val file = ScheduleExchange.write(ScheduleFormat.XLSX, "Plano", locale, plan, computed(plan))
            assertEquals("schedule-plano.xlsx", file.fileName)
            val imported = ScheduleExchange.read(file.bytes)
            assertSamePlan(plan, imported)
            assertNull(imported.calendar, "a workbook has no calendar")
            assertNull(imported.start)
        }
    }

    @Test
    fun `the workbook names its columns in the language of the company`() {
        val plan = fullPlan()
        fun header(locale: String) = XlsxReader.read(ScheduleExchange.write(ScheduleFormat.XLSX, "Plano", locale, plan, computed(plan)).bytes).single().rows.first()
        assertEquals("Code", header("en")[0])
        assertEquals("Atividade", header("pt")[1])
        assertEquals("Predecesoras", header("es")[4])
        assertEquals("Início previsto", header("pt")[5])
    }

    @Test
    fun `the forecast columns of a workbook are results that an import does not take as input`() {
        val plan = fullPlan()
        val imported = ScheduleExchange.read(ScheduleExchange.write(ScheduleFormat.XLSX, "Plano", "en", plan, computed(plan)).bytes)
        // Betonagem's forecast start is a date in the file, but it follows another activity and has no "no earlier than" of its own.
        assertNull(imported.activities.first { it.code == "S-2" }.startNoEarlierThan)
        assertNull(imported.activities.first { it.code == "A" }.startNoEarlierThan)
    }

    private fun zip(vararg parts: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, content) in parts) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** A workbook as Excel stores one: shared strings, a date style, a percent style, rows with gaps. */
    private fun excelWorkbook(): ByteArray {
        val serial = monday.toEpochDays() + 25569
        val strings = listOf("N.º", "Designação", "Duração (dias)", "Predecessoras", "Início", "Fim", "% Concluído", "Observações", "Escavação", "Fundações", "Marco", "2FS+1", "nota & mais", "Total")
        fun s(text: String) = strings.indexOf(text)
        return zip(
            "xl/workbook.xml" to """<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Capa" sheetId="1" r:id="rId1"/><sheet name="Plano" sheetId="2" r:id="rId2"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="x" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="x" Target="worksheets/sheet2.xml"/></Relationships>""",
            "xl/sharedStrings.xml" to """<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">${strings.joinToString("") { "<si><t>${it.replace("&", "&amp;")}</t></si>" }}</sst>""",
            "xl/styles.xml" to """<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><numFmts count="1"><numFmt numFmtId="164" formatCode="dd/mm/yyyy"/></numFmts><cellXfs count="4"><xf numFmtId="0"/><xf numFmtId="14"/><xf numFmtId="9"/><xf numFmtId="164"/></cellXfs></styleSheet>""",
            "xl/worksheets/sheet1.xml" to """<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" t="s"><v>${s("Total")}</v></c></row></sheetData></worksheet>""",
            "xl/worksheets/sheet2.xml" to """<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>
              <row r="1"><c r="A1"/></row>
              <row r="2">${listOf("N.º", "Designação", "Duração (dias)", "Predecessoras", "Início", "Fim", "% Concluído", "Observações").mapIndexed { i, h -> """<c r="${'A' + i}2" t="s"><v>${s(h)}</v></c>""" }.joinToString("")}</row>
              <row r="3"><c r="A3"><v>1</v></c><c r="B3" t="s"><v>${s("Escavação")}</v></c><c r="C3"><v>5</v></c><c r="E3" s="1"><v>$serial</v></c><c r="G3" s="2"><v>1</v></c></row>
              <row r="4"><c r="A4"><v>2</v></c><c r="B4" t="s"><v>${s("Fundações")}</v></c><c r="G4" s="2"><v>0.25</v></c><c r="H4" t="s"><v>${s("nota & mais")}</v></c></row>
              <row r="6"><c r="A6"><v>3</v></c><c r="B6" t="s"><v>${s("Marco")}</v></c><c r="C6"><v>0</v></c><c r="D6" t="s"><v>${s("2FS+1")}</v></c></row>
              <row r="7"><c r="A7"><v>4</v></c><c r="B7" t="inlineStr"><is><t>Cobertura</t></is></c><c r="C7" t="inlineStr"><is><t>2,5 dias</t></is></c><c r="E7" t="inlineStr"><is><t>21/10/2026</t></is></c></row>
            </sheetData></worksheet>""",
        )
    }

    @Test
    fun `a workbook made in excel is read with its dates percentages and portuguese headings`() {
        val imported = ScheduleExchange.read(excelWorkbook())
        assertEquals(listOf("1", "2", "3", "4"), imported.activities.map { it.code }, "the cover sheet has no plan, the second sheet does")
        val byCode = imported.activities.associateBy { it.code }

        val dig = byCode.getValue("1")
        assertEquals("Escavação", dig.name)
        assertEquals(5, dig.durationDays)
        assertEquals(day("2026-10-05"), dig.startNoEarlierThan, "a start date pins an activity that follows nothing")
        assertEquals(100, dig.progressPct)

        val foundations = byCode.getValue("2")
        assertEquals(1, foundations.durationDays, "no duration is one day")
        assertEquals(25, foundations.progressPct)
        assertEquals("nota & mais", foundations.notes)

        assertEquals("2:FS:1", byCode.getValue("3").linkText())
        assertEquals(0, byCode.getValue("3").durationDays)

        val roof = byCode.getValue("4")
        assertEquals(3, roof.durationDays, "two and a half days is three")
        assertEquals(day("2026-10-21"), roof.startNoEarlierThan, "day first, as written in Portugal")
    }

    @Test
    fun `a workbook without codes numbers the rows and one with a gap keeps the codes it has`() {
        val bytes = XlsxWriter.write(
            listOf(
                XlsxSheetData(
                    "Plan",
                    listOf(
                        listOf("Activity", "Duration", "Predecessors").map { XlsxCell.Text(it) },
                        listOf(XlsxCell.Text("Dig"), XlsxCell.Number(2.0), XlsxCell.Blank),
                        listOf(XlsxCell.Text("Pour"), XlsxCell.Number(1.0), XlsxCell.Text("1")),
                        listOf(XlsxCell.Text("Cure"), XlsxCell.Text("3 days"), XlsxCell.Text("2SS+1, 1")),
                    ),
                ),
            ),
        )
        val imported = ScheduleExchange.read(bytes)
        assertEquals(listOf("1", "2", "3"), imported.activities.map { it.code })
        assertEquals("1:FS:0", imported.activities[1].linkText())
        assertEquals("2:SS:1,1:FS:0", imported.activities[2].linkText())
        assertEquals(3, imported.activities[2].durationDays)

        val gap = XlsxWriter.write(
            listOf(
                XlsxSheetData(
                    "Plan",
                    listOf(
                        listOf("Code", "Activity").map { XlsxCell.Text(it) },
                        listOf(XlsxCell.Text("2"), XlsxCell.Text("Dig")),
                        listOf(XlsxCell.Blank, XlsxCell.Text("Pour")),
                        listOf(XlsxCell.Text("A1"), XlsxCell.Text("Cure")),
                    ),
                ),
            ),
        )
        assertEquals(listOf("2", "1", "A1"), ScheduleExchange.read(gap).activities.map { it.code }, "a row without a code takes the first number nobody has")
    }

    @Test
    fun `the dates of a workbook without a duration give the working days between them`() {
        val bytes = XlsxWriter.write(
            listOf(
                XlsxSheetData(
                    "Plan",
                    listOf(
                        listOf("Activity", "Start", "End").map { XlsxCell.Text(it) },
                        listOf(XlsxCell.Text("Dig"), XlsxCell.Date(day("2026-10-05")), XlsxCell.Date(day("2026-10-12"))),
                        listOf(XlsxCell.Text("Same day"), XlsxCell.Date(day("2026-10-05")), XlsxCell.Date(day("2026-10-05"))),
                    ),
                ),
            ),
        )
        val rows = ScheduleExchange.read(bytes).activities
        assertEquals(6, rows[0].durationDays, "Monday to the next Monday: six working days")
        assertEquals(1, rows[1].durationDays)
    }

    @Test
    fun `a workbook with a cell the plan can't read says which row`() {
        fun file(vararg row: String) = XlsxWriter.write(
            listOf(XlsxSheetData("Plan", listOf(listOf("Activity", "Duration", "Progress", "Start", "Predecessors").map { XlsxCell.Text(it) }, row.map { XlsxCell.Text(it) }))),
        )
        fun failure(vararg row: String) = assertFailsWith<ScheduleFileException> { ScheduleExchange.read(file(*row)) }

        assertEquals("row_invalid_duration" to "2", failure("Dig", "two weeks").let { it.error to it.detail })
        assertEquals("row_invalid_progress" to "2", failure("Dig", "2", "150").let { it.error to it.detail })
        assertEquals("row_invalid_date" to "2", failure("Dig", "2", "10", "someday").let { it.error to it.detail })
        assertEquals("row_unknown_predecessor" to "2: 9", failure("Dig", "2", "10", "2026-10-05", "9").let { it.error to it.detail })
        assertEquals("row_invalid_links" to "2: ??", failure("Dig", "2", "10", "2026-10-05", "??").let { it.error to it.detail })
    }

    @Test
    fun `a workbook with no activity column is not a plan`() {
        val bytes = XlsxWriter.write(listOf(XlsxSheetData("Other", listOf(listOf("Colour", "Size").map { XlsxCell.Text(it) }, listOf(XlsxCell.Text("red"), XlsxCell.Text("big"))))))
        assertEquals("no_plan_found", assertFailsWith<ScheduleFileException> { ScheduleExchange.read(bytes) }.error)
    }

    @Test
    fun `a zip that is not a workbook or that expands without limit is refused`() {
        assertEquals("not_a_plan_file", assertFailsWith<ScheduleFileException> { ScheduleExchange.read("PK not really a zip".toByteArray()) }.error)
        assertEquals("not_a_plan_file", assertFailsWith<ScheduleFileException> { ScheduleExchange.read(zip("readme.txt" to "hello")) }.error)
        val bomb = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("xl/workbook.xml"))
                val chunk = ByteArray(1024 * 1024)
                repeat(65) { zip.write(chunk) }
                zip.closeEntry()
            }
        }.toByteArray()
        assertTrue(bomb.size < 1024 * 1024, "the bomb is small on the wire: ${bomb.size}")
        val failure = assertFailsWith<ScheduleFileException> { ScheduleExchange.read(bomb) }
        assertEquals("not_a_plan_file", failure.error)
        assertEquals("too_large", failure.detail)
    }

    @Test
    fun `text that looks like a formula is written as text`() {
        val bytes = XlsxWriter.write(listOf(XlsxSheetData("Plan", listOf(listOf(XlsxCell.Text("=1+1"), XlsxCell.Text("@SUM(A1)"))))))
        assertEquals(listOf("=1+1", "@SUM(A1)"), XlsxReader.read(bytes).single().rows.single())
        val xml = java.util.zip.ZipInputStream(bytes.inputStream()).use { z ->
            generateSequence { z.nextEntry }.first { it.name == "xl/worksheets/sheet1.xml" }
            String(z.readBytes())
        }
        assertTrue("<f>" !in xml, "no cell is a formula")
    }

    // -- the text staff type for what an activity follows

    private val codes = setOf("1", "2", "3", "4", "5", "6", "7", "A", "A-1", "B")

    private fun parsed(text: String): List<Triple<String, DependencyType, Int>> {
        val result = PredecessorText.parse(text, codes)
        assertIs<Parsed.Good<List<Triple<String, DependencyType, Int>>>>(result)
        return result.value
    }

    @Test
    fun `predecessors are typed with a code a type and a lag`() {
        assertEquals(
            listOf(Triple("3", DependencyType.FS, 0), Triple("5", DependencyType.SS, 2), Triple("7", DependencyType.FF, -1)),
            parsed("3, 5SS+2, 7FF-1"),
        )
        assertEquals(listOf(Triple("2", DependencyType.FS, 3)), parsed("2+3d"), "a lag alone means finish to start")
        assertEquals(listOf(Triple("1", DependencyType.SS, 0), Triple("2", DependencyType.FS, 0)), parsed("1ss ; 2"), "either separator, any case")
        assertEquals(emptyList(), parsed(" , ;"))
    }

    @Test
    fun `predecessors read the portuguese and spanish names of the types`() {
        assertEquals(DependencyType.FS, parsed("4TI").single().second)
        assertEquals(DependencyType.SS, parsed("4II+1").single().second)
        assertEquals(DependencyType.FF, parsed("4TT-2").single().second)
        assertEquals(DependencyType.SF, parsed("4IT").single().second)
        assertEquals(DependencyType.FS, parsed("4FC").single().second)
        assertEquals(DependencyType.SS, parsed("4cc+1").single().second)
        assertEquals(DependencyType.SF, parsed("4CF").single().second)
    }

    @Test
    fun `a code with a dash is read whole when it is a code and as a lag when it is not`() {
        assertEquals(listOf(Triple("A-1", DependencyType.FS, 0)), parsed("A-1"))
        assertEquals(listOf(Triple("A", DependencyType.FS, -1)), parsed("AFS-1"))
        assertEquals(listOf(Triple("B", DependencyType.FS, -2)), parsed("B-2"))
    }

    @Test
    fun `predecessors that name nothing or can't be read are refused with the token`() {
        assertEquals(Parsed.Bad("unknown_predecessor", "9"), PredecessorText.parse("9", codes))
        assertEquals(Parsed.Bad("invalid_links", "??"), PredecessorText.parse("1, ??", codes))
    }

    @Test
    fun `predecessors written for the file read back the same`() {
        val ids = mapOf("a" to "A", "a1" to "A-1", "b" to "B", "one" to "1")
        val links = listOf(
            ActivityLink("one"), ActivityLink("a", DependencyType.FS, -1), ActivityLink("a1", DependencyType.SS, 2), ActivityLink("b", DependencyType.FF, 0), ActivityLink("gone"),
        )
        val text = PredecessorText.format(links) { ids[it] }
        assertEquals("1, AFS-1, A-1SS+2, BFF", text, "a lag always carries its type, so a dash in a code can't be taken for it; a link to nothing is left out")
        assertEquals(
            listOf(Triple("1", DependencyType.FS, 0), Triple("A", DependencyType.FS, -1), Triple("A-1", DependencyType.SS, 2), Triple("B", DependencyType.FF, 0)),
            parsed(text),
        )
    }
}
