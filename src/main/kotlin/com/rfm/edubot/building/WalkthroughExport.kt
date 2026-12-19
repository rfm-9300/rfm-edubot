package com.rfm.edubot.building

import com.rfm.edubot.building.model.SiteIssue
import com.rfm.edubot.building.model.Walkthrough
import com.rfm.edubot.building.model.WalkthroughKind
import com.rfm.edubot.office.XlsxCell
import com.rfm.edubot.office.XlsxSheetData
import com.rfm.edubot.office.XlsxWriter
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import org.bson.types.ObjectId

/**
 * A snag list as a workbook other tools open, in the company's language: one row per item. An internal list says who
 * is to fix each item, how urgent it is and whether it is critical; a joint list, which is handed to the client,
 * has only what was agreed: what, where, by when and how it stands.
 */
internal object WalkthroughWorkbook {
    const val CONTENT_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

    fun write(walkthrough: Walkthrough, items: List<SiteIssue>, assignees: Map<ObjectId, String>, locale: String, stamp: Stamp): ByteArray {
        fun t(key: String) = BuildingCopy.t(locale, key)
        val full = walkthrough.kind == WalkthroughKind.INTERNAL
        fun day(at: Instant?): XlsxCell = at?.let { XlsxCell.Date(stamp.dayOf(it)) } ?: XlsxCell.Blank
        fun text(value: String?): XlsxCell = value?.takeIf { it.isNotBlank() }?.let { XlsxCell.Text(it) } ?: XlsxCell.Blank

        val heads = buildList<String> {
            add("snag.ref"); add("snag.location"); add("snag.item"); add("snag.description")
            if (full) { add("snag.kind"); add("snag.priority"); add("snag.critical"); add("snag.assignee") }
            add("snag.due"); add("snag.status"); add("snag.fixedOn"); add("snag.closedOn")
        }
        val widths = buildList<Int> {
            add(10); add(24); add(40); add(50)
            if (full) { add(14); add(12); add(10); add(24) }
            add(14); add(22); add(14); add(14)
        }
        val rows = mutableListOf<List<XlsxCell>>(heads.map { XlsxCell.Text(t(it), bold = true) })
        items.forEach { issue ->
            rows += buildList<XlsxCell> {
                add(XlsxCell.Text(issue.number))
                add(text(issue.location))
                add(XlsxCell.Text(issue.title))
                add(text(issue.description))
                if (full) {
                    add(XlsxCell.Text(t("snag.kind.${issue.kind.name}")))
                    add(XlsxCell.Text(t("pdf.priority.${issue.priority.name}")))
                    add(XlsxCell.Text(t(if (issue.critical) "snag.yes" else "snag.no")))
                    add(text((issue.employeeId ?: issue.supplierId)?.let { assignees[it] }))
                }
                add(issue.dueDate?.let { XlsxCell.Date(it) } ?: XlsxCell.Blank)
                add(XlsxCell.Text(t("pdf.snagStatus.${issue.status.name}")))
                add(day(issue.resolvedAt))
                add(day(issue.closedAt))
            }
        }
        return XlsxWriter.write(listOf(XlsxSheetData(t("snag.sheet"), rows, widths = widths)))
    }

    private fun Stamp.dayOf(at: Instant): LocalDate = at.toLocalDateTime(zone).date
}
