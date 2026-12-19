package com.rfm.edubot.building

import com.rfm.edubot.building.model.ChangeOrder
import com.rfm.edubot.building.model.DocumentFile
import com.rfm.edubot.building.model.IssueStatus
import com.rfm.edubot.building.model.SiteIssue
import com.rfm.edubot.building.model.Walkthrough
import com.rfm.edubot.building.model.WalkthroughKind
import com.rfm.edubot.tenant.model.DocumentTemplate
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import org.bson.types.ObjectId
import java.io.OutputStream

/** A PDF Building wrote, and the name it downloads as. */
class BuildingDocument(val fileName: String, val bytes: ByteArray)

/**
 * Building's PDFs from its records, in the company's language and with its document template: a measurement, a
 * change order, a purchase order, a snag list (also as a workbook), and a project's diary for a period of at most
 * [MAX_DIARY_DAYS] days with some of each day's photos.
 */
class BuildingDocuments(private val records: BuildingRecords, private val store: PhotoStore) {
    suspend fun measurement(id: ObjectId, template: DocumentTemplate, locale: String, stamp: Stamp): BuildingDocument? {
        val measurement = records.measurements.findById(id) ?: return null
        val project = records.projects.findById(measurement.projectId) ?: return null
        val client = project.clientId?.let { records.clients.findById(it) }
        val invoice = measurement.invoiceId?.let { records.invoices.findById(it) }
        val sheet = MeasurementSheet(measurement, project, client, measurement.approvedAt?.let(stamp::day), invoice?.number)
        return BuildingDocument("measurement-${measurement.number}-${project.number}.pdf", BuildingPdf(template, locale).measurement(sheet))
    }

    suspend fun changeOrder(id: ObjectId, template: DocumentTemplate, locale: String, stamp: Stamp): BuildingDocument? =
        records.changes.findById(id)?.let { changeOrder(it, template, locale, stamp) }

    /** [change] with what it does to its project's contract and end, and who decided it, when and from where. */
    suspend fun changeOrder(change: ChangeOrder, template: DocumentTemplate, locale: String, stamp: Stamp): BuildingDocument? {
        val project = records.projects.findById(change.projectId) ?: return null
        val client = project.clientId?.let { records.clients.findById(it) }
        val budget = changeBudget(change, project, records.changes.list(project.id))
        val decidedOn = change.decidedAt?.let { BuildingCopy.dateTime(it.toLocalDateTime(stamp.zone)) }
        val sheet = ChangeSheet(change, project, client, budget, change.sentAt?.let(stamp::day), decidedOn)
        return BuildingDocument("change-${change.number}-${project.number}.pdf", BuildingPdf(template, locale).changeOrder(sheet))
    }

    /** A purchase order as the supplier receives it: the lines at the prices offered, what is expected when, and boxes for both signatures. */
    suspend fun purchaseOrder(id: ObjectId, template: DocumentTemplate, locale: String, stamp: Stamp): BuildingDocument? {
        val order = records.purchaseOrders.findById(id) ?: return null
        val pack = records.purchasePackages.findById(order.packageId) ?: return null
        val project = records.projects.findById(order.projectId) ?: return null
        val sheet = OrderSheet(order, pack, project, records.suppliers.findById(order.supplierId), stamp.day(order.issuedAt))
        return BuildingDocument("order-${order.number}-${project.number}.pdf", BuildingPdf(template, locale).purchaseOrder(sheet))
    }

    /**
     * A snag list as a PDF. An internal list says who is to fix each item; a joint list, which is handed to the client,
     * leaves that out, with how urgent the team thinks each item is.
     */
    suspend fun walkthrough(id: ObjectId, template: DocumentTemplate, locale: String, stamp: Stamp): BuildingDocument? {
        val walkthrough = records.walkthroughs.findById(id) ?: return null
        return walkthrough(walkthrough, template, locale, stamp)
    }

    suspend fun walkthrough(walkthrough: Walkthrough, template: DocumentTemplate, locale: String, stamp: Stamp): BuildingDocument? {
        val project = records.projects.findById(walkthrough.projectId) ?: return null
        val items = records.issues.forWalkthrough(walkthrough.id)
        val sheet = WalkthroughSheet(walkthrough, project, project.clientId?.let { records.clients.findById(it) }, items, assigneesOf(walkthrough, items), stamp.today)
        return BuildingDocument("snags-${walkthrough.number}-${project.number}.pdf", BuildingPdf(template, locale).walkthrough(sheet))
    }

    /** The same list as a workbook. */
    suspend fun walkthroughWorkbook(id: ObjectId, locale: String, stamp: Stamp): BuildingDocument? {
        val walkthrough = records.walkthroughs.findById(id) ?: return null
        val project = records.projects.findById(walkthrough.projectId) ?: return null
        val items = records.issues.forWalkthrough(walkthrough.id)
        return BuildingDocument("snags-${walkthrough.number}-${project.number}.xlsx", WalkthroughWorkbook.write(walkthrough, items, assigneesOf(walkthrough, items), locale, stamp))
    }

    /**
     * A handover as a PDF: a draft with empty boxes to sign on paper (and the pending items as they stand today), a signed
     * one with the drawn signatures, how they were made and the pending items the client agreed to.
     */
    suspend fun handover(id: ObjectId, template: DocumentTemplate, locale: String, stamp: Stamp): BuildingDocument? {
        val handover = records.handovers.findById(id) ?: return null
        val project = records.projects.findById(handover.projectId) ?: return null
        val pending = if (handover.isSigned) emptyList() else records.issues.forProjects(listOf(project.id), listOf(IssueStatus.OPEN, IssueStatus.IN_PROGRESS, IssueStatus.RESOLVED))
        val sheet = HandoverSheet(handover, project, project.clientId?.let { records.clients.findById(it) }, pending, stamp.zone)
        return BuildingDocument("handover-${handover.number}-${project.number}.pdf", BuildingPdf(template, locale).handover(sheet))
    }

    /** The index of a project's final dossier as a PDF: each paper, whether it was received and its file. */
    suspend fun dossierIndex(projectId: ObjectId, template: DocumentTemplate, locale: String, stamp: Stamp): BuildingDocument? {
        val sheet = dossierSheet(projectId, stamp) ?: return null
        return BuildingDocument("dossier-${sheet.project.number}.pdf", BuildingPdf(template, locale).dossierIndex(sheet))
    }

    /**
     * Writes a project's final dossier as a ZIP to [out]: the index PDF and each file kept, read through [read] one at a time.
     * False when the project is not there.
     */
    suspend fun dossierZip(projectId: ObjectId, template: DocumentTemplate, locale: String, stamp: Stamp, out: OutputStream, read: (DocumentFile) -> ByteArray?): Boolean {
        val sheet = dossierSheet(projectId, stamp) ?: return false
        DossierZip.write(out, BuildingPdf(template, locale).dossierIndex(sheet), DossierZip.entries(sheet.items, locale, read))
        return true
    }

    private suspend fun dossierSheet(projectId: ObjectId, stamp: Stamp): DossierSheet? {
        val project = records.projects.findById(projectId) ?: return null
        val items = records.dossier.forProject(project.id)
        val suppliers = records.suppliers.findByIds(items.mapNotNull { it.supplierId }).mapValues { it.value.name }
        return DossierSheet(project, project.clientId?.let { records.clients.findById(it) }, items, suppliers, stamp.today)
    }

    /** Who each item of an internal list is assigned to, by id; nobody on a joint list. */
    private suspend fun assigneesOf(walkthrough: Walkthrough, items: List<SiteIssue>): Map<ObjectId, String> {
        if (walkthrough.kind != WalkthroughKind.INTERNAL) return emptyMap()
        val staff = records.employees.findByIds(items.mapNotNull { it.employeeId }).mapValues { it.value.name }
        val vendors = records.suppliers.findByIds(items.mapNotNull { it.supplierId }).mapValues { it.value.name }
        return staff + vendors
    }

    /** The project's diary from [from] (30 days before [to] when null) to [to] (today when null). */
    suspend fun diary(projectId: ObjectId?, from: LocalDate?, to: LocalDate?, template: DocumentTemplate, locale: String, stamp: Stamp): Outcome<BuildingDocument> {
        val project = projectId?.let { records.projects.findById(it) } ?: return invalid("project_not_found")
        val end = to ?: stamp.today
        val start = from ?: end.minus(DEFAULT_DIARY_DAYS - 1, DateTimeUnit.DAY)
        if (end < start) return invalid("invalid_range")
        if (start.daysUntil(end) >= MAX_DIARY_DAYS) return invalid("range_too_long")
        val entries = records.logs.list(project.id, start, end).sortedBy { it.day }
        val photos = records.photos.forLogs(entries.map { it.id }).groupBy { it.logId }
        val days = entries.map { entry ->
            val all = photos[entry.id].orEmpty().sortedBy { it.takenAt ?: it.createdAt }
            val printed = all.take(BuildingPdf.DIARY_PHOTOS).mapNotNull { photo -> store.read(photo, thumb = true)?.let { DiaryPhoto(photo.caption, it) } }
            DiaryDay(entry, printed, (all.size - BuildingPdf.DIARY_PHOTOS).coerceAtLeast(0))
        }
        val sheet = DiarySheet(
            project = project,
            client = project.clientId?.let { records.clients.findById(it) },
            managerName = project.managerId?.let { records.employees.findById(it)?.name },
            from = start,
            to = end,
            days = days,
        )
        return Outcome.Done(BuildingDocument("diary-${project.number}-$start-$end.pdf", BuildingPdf(template, locale).diary(sheet)))
    }

    companion object {
        const val DEFAULT_DIARY_DAYS = 30
        const val MAX_DIARY_DAYS = 92
    }
}
