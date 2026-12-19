package com.rfm.edubot.building

import com.rfm.edubot.building.model.ChangeOrder
import com.rfm.edubot.building.model.ChangeOrderStatus
import com.rfm.edubot.building.model.DossierItem
import com.rfm.edubot.building.model.Handover
import com.rfm.edubot.building.model.HandoverOpenItem
import com.rfm.edubot.building.model.Measurement
import com.rfm.edubot.building.model.Project
import com.rfm.edubot.building.model.PurchaseOrder
import com.rfm.edubot.building.model.PurchasePackage
import com.rfm.edubot.building.model.SiteIssue
import com.rfm.edubot.building.model.SiteLogEntry
import com.rfm.edubot.building.model.Walkthrough
import com.rfm.edubot.building.model.WalkthroughKind
import com.rfm.edubot.crm.PdfGenerator
import com.rfm.edubot.crm.model.Client
import com.rfm.edubot.crm.model.Supplier
import com.rfm.edubot.tenant.model.DocumentLayouts
import com.rfm.edubot.tenant.model.DocumentTemplate
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDFont
import org.apache.pdfbox.pdmodel.font.PDType0Font
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.bson.types.ObjectId
import java.awt.Color
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.min

/** What a measurement's PDF prints: the measurement, its project and client, the company's day it was approved, and its invoice. */
class MeasurementSheet(val measurement: Measurement, val project: Project, val client: Client?, val approvedOn: LocalDate?, val invoiceNumber: String?)

/**
 * What a change order's PDF prints: the change, its project and client, what it does to the contract and the
 * planned end ([budget]), the company's day it was sent, and when it was decided in the company's time.
 */
class ChangeSheet(val change: ChangeOrder, val project: Project, val client: Client?, val budget: ChangeBudget, val sentOn: LocalDate?, val decidedOn: String?)

/** What a purchase order's PDF prints: the order, its package, project and supplier, and the company's day it was issued. */
class OrderSheet(val order: PurchaseOrder, val pack: PurchasePackage, val project: Project, val supplier: Supplier?, val issuedOn: LocalDate)

/** One diary day, with some of its photos (thumbnail JPEGs) and how many more it has. */
class DiaryDay(val entry: SiteLogEntry, val photos: List<DiaryPhoto>, val morePhotos: Int)

class DiaryPhoto(val caption: String?, val jpeg: ByteArray)

/** What the diary's PDF prints: the project's days from [from] to [to], oldest first. */
class DiarySheet(val project: Project, val client: Client?, val managerName: String?, val from: LocalDate, val to: LocalDate, val days: List<DiaryDay>)

/**
 * What a snag list's PDF prints: the walkthrough, its project and client, its items in the order they were listed and,
 * on an internal list, who each is assigned to ([assignees]), how urgent it is and whether it is critical. A joint list
 * is the one agreed with the client, so it prints only what was agreed: what, where, by when and how it stands.
 */
class WalkthroughSheet(
    val walkthrough: Walkthrough,
    val project: Project,
    val client: Client?,
    val items: List<SiteIssue>,
    val assignees: Map<ObjectId, String>,
    val today: LocalDate,
)

/**
 * What a handover's PDF prints: the record with its project and client, the pending items and, once it is signed, the
 * signatures and how they were made. A draft has no signature to take the pending items from, so it prints [pending],
 * the project's items not closed as they stand today; [zone] is the company's time zone, for the time of the signature.
 */
class HandoverSheet(val handover: Handover, val project: Project, val client: Client?, val pending: List<SiteIssue>, val zone: TimeZone)

/** What the final dossier's index prints: the project, its client and the papers in the dossier's order, with who is to give each ([suppliers]). */
class DossierSheet(val project: Project, val client: Client?, val items: List<DossierItem>, val suppliers: Map<ObjectId, String>, val today: LocalDate)

/**
 * Building's PDFs, in the company's [locale] and with its logo, name and colour: a measurement (auto de medição)
 * with its lines, totals and signature boxes, a change order with what it does to the contract and who decided it,
 * and the site diary of a period. Apart from the quotes' and invoices'
 * generator, whose page the company designs block by block; these flow from page to page.
 */
class BuildingPdf(private val template: DocumentTemplate, private val locale: String) {
    private fun t(key: String, vararg params: Pair<String, String>) = BuildingCopy.t(locale, key, *params)

    private val accent = DocumentLayouts.sanitizeAccent(template.accentColor).takeIf { it.isNotEmpty() }?.let { hex ->
        Color(hex.substring(1, 3).toInt(16), hex.substring(3, 5).toInt(16), hex.substring(5, 7).toInt(16))
    } ?: DEFAULT_ACCENT
    private val accentText = PdfGenerator.readableOnWhite(accent)
    private val onAccent = PdfGenerator.onFill(accent)

    fun measurement(sheet: MeasurementSheet): ByteArray {
        val m = sheet.measurement
        val title = t("pdf.measurementTitle", "n" to m.number.toString())
        return write("$title · ${sheet.project.number}") { w ->
            header(
                w, title, t("pdf.status.${m.status.name}"),
                listOfNotNull(
                    t("pdf.project") to "${sheet.project.number} · ${sheet.project.name}",
                    sheet.client?.let { t("pdf.client") to clientLine(it) },
                    sheet.project.address?.takeIf { it.isNotBlank() }?.let { t("pdf.site") to it },
                    t("pdf.periodEnd") to BuildingCopy.date(m.periodEnd),
                    sheet.approvedOn?.let { t("pdf.approved") to BuildingCopy.date(it) },
                    sheet.invoiceNumber?.let { t("pdf.invoice") to it },
                ),
            )
            measurementLines(w, m)
            measurementTotals(w, m)
            m.notes?.takeIf { it.isNotBlank() }?.let { paragraphBlock(w, t("pdf.notes"), it) }
            signatures(w)
        }
    }

    fun changeOrder(sheet: ChangeSheet): ByteArray {
        val c = sheet.change
        val title = t("pdf.changeTitle", "n" to c.number)
        return write("$title · ${sheet.project.number}") { w ->
            header(
                w, title, t("pdf.changeStatus.${c.status.name}"),
                listOfNotNull(
                    t("pdf.project") to "${sheet.project.number} · ${sheet.project.name}",
                    sheet.client?.let { t("pdf.client") to clientLine(it) },
                    sheet.project.address?.takeIf { it.isNotBlank() }?.let { t("pdf.site") to it },
                    t("pdf.kind") to t("pdf.kind.${c.kind.name}"),
                    sheet.sentOn?.let { t("pdf.sent") to BuildingCopy.date(it) },
                ),
            )
            w.room(30f)
            w.wrap(c.title, w.bold, 12f, WIDTH).take(3).forEach { line ->
                w.text(line, LEFT, w.y - 12f, 12f, w.bold, INK)
                w.y -= 16f
            }
            w.y -= 8f
            c.description?.takeIf { it.isNotBlank() }?.let { paragraphBlock(w, t("pdf.description"), it) }
            changeLines(w, c)
            changeTotals(w, c)
            changeEffect(w, sheet)
            changeDecision(w, sheet)
        }
    }

    fun purchaseOrder(sheet: OrderSheet): ByteArray {
        val o = sheet.order
        val title = t("pdf.orderTitle", "n" to o.number)
        return write("$title · ${sheet.project.number}") { w ->
            header(
                w, title, t("pdf.orderStatus.${o.status.name}"),
                listOfNotNull(
                    t("pdf.project") to "${sheet.project.number} · ${sheet.project.name}",
                    sheet.project.address?.takeIf { it.isNotBlank() }?.let { t("pdf.site") to it },
                    t("pdf.supplier") to sheet.supplier?.name.orEmpty(),
                    sheet.supplier?.let { s -> listOfNotNull(s.contactPerson, s.phone).filter { it.isNotBlank() }.joinToString(" · ").takeIf { it.isNotBlank() } }
                        ?.let { t("pdf.contact") to it },
                    sheet.supplier?.address?.takeIf { it.isNotBlank() }?.let { t("pdf.supplierAddress") to it },
                    t("pdf.package") to "${sheet.pack.number} · ${sheet.pack.name}",
                    t("pdf.kind") to t("pdf.packageKind.${o.kind.name}"),
                    t("pdf.issued") to BuildingCopy.date(sheet.issuedOn),
                    o.expectedOn?.let { t("pdf.expectedOn") to BuildingCopy.date(it) },
                    sheet.pack.needBy?.let { t("pdf.needBy") to BuildingCopy.date(it) },
                ),
            )
            priceLines(w, o.lines.map { PriceRow(it.description, it.quantity, it.unit, it.unitPriceCents, it.totalCents) })
            w.room(30f)
            val x = RIGHT - 250f
            w.fill(accent, x - 8f, w.y - 22f, 258f, 22f)
            w.text(t("pdf.orderTotal"), x, w.y - 15f, 9.5f, w.bold, onAccent)
            w.textRight(BuildingCopy.money(locale, o.totalCents), RIGHT - 4f, w.y - 15f, 10f, w.bold, onAccent)
            w.y -= 40f
            o.notes?.takeIf { it.isNotBlank() }?.let { paragraphBlock(w, t("pdf.notes"), it) }
            signatures(w, t("pdf.orderCompany"), t("pdf.orderSupplier"))
        }
    }

    fun diary(sheet: DiarySheet): ByteArray {
        val title = t("pdf.diaryTitle")
        val period = "${BuildingCopy.date(sheet.from)} – ${BuildingCopy.date(sheet.to)}"
        return write("$title · ${sheet.project.number} · $period") { w ->
            header(
                w, title, null,
                listOfNotNull(
                    t("pdf.project") to "${sheet.project.number} · ${sheet.project.name}",
                    sheet.client?.let { t("pdf.client") to clientLine(it) },
                    sheet.project.address?.takeIf { it.isNotBlank() }?.let { t("pdf.site") to it },
                    t("pdf.period") to period,
                    sheet.managerName?.let { t("pdf.manager") to it },
                ),
            )
            if (sheet.days.isEmpty()) {
                w.text(t("pdf.noEntries"), LEFT, w.y - 10f, 9.5f, w.regular, SOFT)
                w.y -= 24f
            }
            sheet.days.forEach { diaryDay(w, it) }
        }
    }

    fun walkthrough(sheet: WalkthroughSheet): ByteArray {
        val w0 = sheet.walkthrough
        val title = t("pdf.walkthroughTitle", "n" to w0.number)
        val counts = WalkthroughCounts.of(sheet.items, sheet.today)
        return write("$title · ${sheet.project.number}") { w ->
            header(
                w, title, t("pdf.walkthroughKind.${w0.kind.name}"),
                listOfNotNull(
                    t("pdf.project") to "${sheet.project.number} · ${sheet.project.name}",
                    sheet.client?.let { t("pdf.client") to clientLine(it) },
                    sheet.project.address?.takeIf { it.isNotBlank() }?.let { t("pdf.site") to it },
                    t("pdf.walkthroughDate") to BuildingCopy.date(w0.date),
                    w0.title.takeIf { it.isNotBlank() }?.let { t("pdf.walkthroughName") to it },
                    w0.participants?.takeIf { it.isNotBlank() }?.let { t("pdf.participants") to it },
                ),
            )
            w.text(
                t("pdf.snagSummary", "total" to counts.total.toString(), "open" to counts.open.toString(), "fixed" to counts.fixed.toString(), "closed" to counts.closed.toString()),
                LEFT, w.y - 10f, 9f, w.bold, INK,
            )
            w.y -= 26f
            if (sheet.items.isEmpty()) {
                w.text(t("pdf.noSnags"), LEFT, w.y - 10f, 9.5f, w.regular, SOFT)
                w.y -= 24f
            } else {
                snagLines(w, sheet)
            }
            w0.notes?.takeIf { it.isNotBlank() }?.let { paragraphBlock(w, t("pdf.notes"), it) }
            if (w0.kind == WalkthroughKind.JOINT) signatures(w)
        }
    }

    // ── The snag list ─────────────────────────────────────────────────────────────────────────────

    private fun snagLines(w: Writer, sheet: WalkthroughSheet) {
        val full = sheet.walkthrough.kind == WalkthroughKind.INTERNAL
        val columns = if (full) {
            listOf(
                Column(t("pdf.thRef"), 50f, false), Column(t("pdf.thItem"), 175f, false), Column(t("pdf.thAssignee"), 80f, false),
                Column(t("pdf.thPriority"), 52f, false), Column(t("pdf.thDue"), 58f, false), Column(t("pdf.thStatus"), 100f, false),
            )
        } else {
            listOf(Column(t("pdf.thRef"), 50f, false), Column(t("pdf.thItem"), 275f, false), Column(t("pdf.thDue"), 80f, false), Column(t("pdf.thStatus"), 110f, false))
        }
        val xs = columns.runningFold(LEFT) { x, col -> x + col.width }
        fun head() {
            w.fill(SURFACE, LEFT, w.y - 20f, WIDTH, 20f)
            columns.forEachIndexed { i, col -> w.text(w.fit(col.label, w.bold, 7f, col.width - CELL_PAD * 2), xs[i] + CELL_PAD, w.y - 13f, 7f, w.bold, SOFT) }
            w.y -= 20f
        }
        w.room(52f)
        head()
        sheet.items.forEach { issue ->
            val itemWidth = columns[1].width - CELL_PAD * 2
            val title = w.wrap(issue.title, w.bold, 8.5f, itemWidth)
            val place = issue.location?.takeIf { it.isNotBlank() }?.let { w.wrap(it, w.regular, 7.5f, itemWidth).take(2) }.orEmpty()
            val detail = issue.description?.takeIf { it.isNotBlank() }?.let { w.wrap(it, w.regular, 7.5f, itemWidth).take(3) }.orEmpty()
            val rowH = (title.size * 11f + (place.size + detail.size) * 9.5f).coerceAtLeast(20f) + 8f
            if (w.y - rowH < BOTTOM) {
                w.newPage()
                head()
            }
            val baseline = w.y - 12f
            var x = 0
            w.text(w.fit(issue.number, w.regular, 8f, columns[x].width - CELL_PAD * 2), xs[x] + CELL_PAD, baseline, 8f, w.regular, SOFT)
            x++
            title.forEachIndexed { i, text -> w.text(text, xs[x] + CELL_PAD, baseline - i * 11f, 8.5f, w.bold, INK) }
            (place + detail).forEachIndexed { i, text -> w.text(text, xs[x] + CELL_PAD, baseline - title.size * 11f - i * 9.5f + 1f, 7.5f, w.regular, SOFT) }
            x++
            if (full) {
                val who = (issue.employeeId ?: issue.supplierId)?.let { sheet.assignees[it] }.orEmpty()
                w.text(w.fit(who, w.regular, 8f, columns[x].width - CELL_PAD * 2), xs[x] + CELL_PAD, baseline, 8f, w.regular, INK)
                x++
                val priority = t("pdf.priority.${issue.priority.name}")
                w.text(w.fit(priority, w.regular, 8f, columns[x].width - CELL_PAD * 2), xs[x] + CELL_PAD, baseline, 8f, w.regular, INK)
                if (issue.critical) w.text(w.fit(t("pdf.critical"), w.bold, 7f, columns[x].width - CELL_PAD * 2), xs[x] + CELL_PAD, baseline - 11f, 7f, w.bold, accentText)
                x++
            }
            w.text(w.fit(issue.dueDate?.let(BuildingCopy::date).orEmpty(), w.regular, 8f, columns[x].width - CELL_PAD * 2), xs[x] + CELL_PAD, baseline, 8f, w.regular, INK)
            x++
            w.text(w.fit(t("pdf.snagStatus.${issue.status.name}"), w.regular, 8f, columns[x].width - CELL_PAD * 2), xs[x] + CELL_PAD, baseline, 8f, w.bold, INK)
            w.y -= rowH
            w.line(RULE, LEFT, w.y, RIGHT, w.y, 0.5f)
        }
        w.y -= 16f
    }

    // ── The handover ──────────────────────────────────────────────────────────────────────────────

    fun handover(sheet: HandoverSheet): ByteArray {
        val h = sheet.handover
        val signature = h.signature
        val title = t("pdf.handoverTitle", "n" to h.number)
        val status = listOfNotNull(t("pdf.handoverKind.${h.kind.name}"), t("pdf.handoverDraft").takeIf { signature == null }).joinToString(" · ")
        return write("$title · ${sheet.project.number}") { w ->
            header(
                w, title, status,
                listOfNotNull(
                    t("pdf.project") to "${sheet.project.number} · ${sheet.project.name}",
                    sheet.client?.let { t("pdf.client") to clientLine(it) },
                    sheet.project.address?.takeIf { it.isNotBlank() }?.let { t("pdf.site") to it },
                    t("pdf.handoverDate") to BuildingCopy.date(h.date),
                    h.clientRepName?.takeIf { it.isNotBlank() }?.let { name ->
                        t("pdf.handoverClientRep") to listOfNotNull(name, h.clientRepRole?.takeIf { it.isNotBlank() }).joinToString(", ")
                    },
                    h.companyRepName?.takeIf { it.isNotBlank() }?.let { t("pdf.handoverCompanyRep") to it },
                    h.warrantyEnds?.let { ends -> t("pdf.handoverWarranty") to warrantyText(h.warrantyMonths, ends) },
                ),
            )
            handoverLines(w, t("pdf.handoverReservations"), h.reservations, t("pdf.handoverNoReservations"))
            handoverPending(w, sheet)
            handoverLines(w, t("pdf.handoverDelivered"), h.delivered, t("pdf.handoverNoDelivered"))
            h.notes?.takeIf { it.isNotBlank() }?.let { paragraphBlock(w, t("pdf.notes"), it) }
            signature?.override?.let { paragraphBlock(w, t("pdf.handoverOverride"), t("pdf.handoverOverrideText", "n" to it.count.toString(), "reason" to it.reason)) }
            handoverSignatures(w, sheet)
        }
    }

    /** How long the warranty runs and the day it ends: "24 months, until 18/12/2028". */
    private fun warrantyText(months: Int?, ends: LocalDate): String =
        if (months == 1) t("pdf.handoverWarrantyValueOne", "date" to BuildingCopy.date(ends))
        else t("pdf.handoverWarrantyValue", "months" to months.toString(), "date" to BuildingCopy.date(ends))

    /** A heading and its lines, one bullet each; [none] says so when there are none. */
    private fun handoverLines(w: Writer, label: String, lines: List<String>, none: String) {
        w.room(40f)
        w.text(label.uppercase(), LEFT, w.y - 8f, 6.8f, w.bold, MUTED)
        w.y -= 14f
        if (lines.isEmpty()) {
            w.text(none, LEFT, w.y - 9f, 9f, w.regular, SOFT)
            w.y -= 22f
            return
        }
        lines.forEach { line ->
            w.wrap(line, w.regular, 9f, WIDTH - 12f).forEachIndexed { i, text ->
                w.room(12f)
                if (i == 0) w.text("•", LEFT, w.y - 9f, 9f, w.regular, SOFT)
                w.text(text, LEFT + 12f, w.y - 9f, 9f, w.regular, INK)
                w.y -= 12f
            }
        }
        w.y -= 10f
    }

    /** The pending items the client agreed to: the signature's own list once signed, else the project's items not closed as they stand. */
    private fun handoverPending(w: Writer, sheet: HandoverSheet) {
        val signature = sheet.handover.signature
        val items = signature?.openItems ?: sheet.pending.map { HandoverOpenItem(it.number, it.title, it.location, it.priority, it.critical, it.dueDate, it.status) }
        val total = signature?.openTotal ?: items.size
        w.room(70f)
        w.text(t(if (signature != null) "pdf.handoverPending" else "pdf.handoverPendingNow").uppercase(), LEFT, w.y - 8f, 6.8f, w.bold, MUTED)
        w.y -= 14f
        if (items.isEmpty()) {
            w.text(t("pdf.handoverNoPending"), LEFT, w.y - 9f, 9f, w.regular, SOFT)
            w.y -= 22f
            return
        }
        val columns = listOf(Column(t("pdf.thRef"), 50f, false), Column(t("pdf.thItem"), 275f, false), Column(t("pdf.thDue"), 80f, false), Column(t("pdf.thStatus"), 110f, false))
        val xs = columns.runningFold(LEFT) { x, col -> x + col.width }
        fun head() {
            w.fill(SURFACE, LEFT, w.y - 20f, WIDTH, 20f)
            columns.forEachIndexed { i, col -> w.text(w.fit(col.label, w.bold, 7f, col.width - CELL_PAD * 2), xs[i] + CELL_PAD, w.y - 13f, 7f, w.bold, SOFT) }
            w.y -= 20f
        }
        head()
        items.forEach { item ->
            val itemWidth = columns[1].width - CELL_PAD * 2
            val title = w.wrap(item.title, w.bold, 8.5f, itemWidth)
            val place = item.location?.takeIf { it.isNotBlank() }?.let { w.wrap(it, w.regular, 7.5f, itemWidth).take(2) }.orEmpty()
            val rowH = (title.size * 11f + place.size * 9.5f).coerceAtLeast(20f) + 8f
            if (w.y - rowH < BOTTOM) {
                w.newPage()
                head()
            }
            val baseline = w.y - 12f
            w.text(w.fit(item.number, w.regular, 8f, columns[0].width - CELL_PAD * 2), xs[0] + CELL_PAD, baseline, 8f, w.regular, SOFT)
            title.forEachIndexed { i, text -> w.text(text, xs[1] + CELL_PAD, baseline - i * 11f, 8.5f, w.bold, INK) }
            place.forEachIndexed { i, text -> w.text(text, xs[1] + CELL_PAD, baseline - title.size * 11f - i * 9.5f + 1f, 7.5f, w.regular, SOFT) }
            w.text(w.fit(item.dueDate?.let(BuildingCopy::date).orEmpty(), w.regular, 8f, columns[2].width - CELL_PAD * 2), xs[2] + CELL_PAD, baseline, 8f, w.regular, INK)
            w.text(w.fit(t("pdf.snagStatus.${item.status.name}"), w.regular, 8f, columns[3].width - CELL_PAD * 2), xs[3] + CELL_PAD, baseline, 8f, w.bold, INK)
            if (item.critical) w.text(w.fit(t("pdf.critical"), w.bold, 7f, columns[3].width - CELL_PAD * 2), xs[3] + CELL_PAD, baseline - 11f, 7f, w.bold, accentText)
            w.y -= rowH
            w.line(RULE, LEFT, w.y, RIGHT, w.y, 0.5f)
        }
        if (total > items.size) {
            w.room(20f)
            w.text(t("pdf.handoverMorePending", "n" to (total - items.size).toString()), LEFT, w.y - 12f, 8f, w.regular, SOFT)
            w.y -= 18f
        }
        w.y -= 14f
    }

    /** Both signatures: drawn above the line once signed, an empty box to sign on paper before. Under them, how the signing was made. */
    private fun handoverSignatures(w: Writer, sheet: HandoverSheet) {
        val h = sheet.handover
        val signature = h.signature
        w.room(150f)
        val boxW = (WIDTH - 24f) / 2
        val signedDay = signature?.let { BuildingCopy.date(it.at.toLocalDateTime(sheet.zone).date) }
        listOf(
            Triple(t("pdf.contractor"), signature?.companyName ?: h.companyRepName, signature?.companyImage),
            Triple(t("pdf.owner"), signature?.clientName ?: h.clientRepName, signature?.clientImage),
        ).forEachIndexed { i, (label, name, image) ->
            val x = LEFT + i * (boxW + 24f)
            w.text(label, x, w.y - 10f, 8.5f, w.bold, SOFT)
            image?.let { w.image(it.png) }?.let { picture ->
                val scale = min((boxW - 8f) / picture.width, 44f / picture.height)
                w.cs.drawImage(picture, x + 4f, w.y - 60f, picture.width * scale, picture.height * scale)
            }
            w.line(INK, x, w.y - 62f, x + boxW, w.y - 62f, 0.6f)
            name?.takeIf { it.isNotBlank() }?.let { w.text(w.fit(it, w.regular, 9f, boxW), x, w.y - 74f, 9f, w.regular, INK) }
            w.text(if (signedDay != null) "${t("pdf.signDate")}: $signedDay" else "${t("pdf.signDate")}: ____ / ____ / ________", x, w.y - 87f, 8f, w.regular, MUTED)
        }
        w.y -= 104f
        if (signature == null) return
        w.room(44f)
        w.text(t("pdf.handoverSignedOn", "at" to BuildingCopy.dateTime(signature.at.toLocalDateTime(sheet.zone))), LEFT, w.y - 8f, 8f, w.bold, SOFT)
        val device = DeviceLabel.of(signature.proof?.userAgent)
        val address = signature.proof?.ip
        if (device != null || address != null) {
            w.text(w.fit(t("pdf.handoverProof", "device" to (device ?: "—"), "ip" to (address ?: "—")), w.regular, 7.5f, WIDTH), LEFT, w.y - 19f, 7.5f, w.regular, MUTED)
        }
        w.text(t("pdf.handoverNotQualified"), LEFT, w.y - 30f, 7.5f, w.regular, MUTED)
        w.y -= 40f
    }

    // ── The final dossier ─────────────────────────────────────────────────────────────────────────

    /** The index of the final dossier: every paper by kind, whether it has been received and the file kept for it. */
    fun dossierIndex(sheet: DossierSheet): ByteArray {
        val counts = DossierCounts.of(sheet.items)
        val title = t("pdf.dossierTitle")
        val status = when {
            counts.isComplete -> t("pdf.dossierComplete")
            counts.missing > 0 -> t("pdf.dossierIncomplete", "n" to counts.missing.toString())
            else -> null
        }
        return write("$title · ${sheet.project.number}") { w ->
            header(
                w, title, status,
                listOfNotNull(
                    t("pdf.project") to "${sheet.project.number} · ${sheet.project.name}",
                    sheet.client?.let { t("pdf.client") to clientLine(it) },
                    sheet.project.address?.takeIf { it.isNotBlank() }?.let { t("pdf.site") to it },
                    t("pdf.dossierIssued") to BuildingCopy.date(sheet.today),
                ),
            )
            w.text(
                t("pdf.dossierSummary", "required" to counts.required.toString(), "received" to counts.requiredReceived.toString(), "missing" to counts.missing.toString()),
                LEFT, w.y - 10f, 9f, w.bold, INK,
            )
            w.y -= 26f
            if (sheet.items.isEmpty()) {
                w.text(t("pdf.dossierEmpty"), LEFT, w.y - 10f, 9.5f, w.regular, SOFT)
                w.y -= 24f
                return@write
            }
            dossierLines(w, sheet)
        }
    }

    private fun dossierLines(w: Writer, sheet: DossierSheet) {
        val columns = listOf(Column(t("pdf.thPaper"), 185f, false), Column(t("pdf.thSupplier"), 105f, false), Column(t("pdf.thStatus"), 95f, false), Column(t("pdf.thFile"), 130f, false))
        val xs = columns.runningFold(LEFT) { x, col -> x + col.width }
        fun head() {
            w.fill(SURFACE, LEFT, w.y - 20f, WIDTH, 20f)
            columns.forEachIndexed { i, col -> w.text(w.fit(col.label, w.bold, 7f, col.width - CELL_PAD * 2), xs[i] + CELL_PAD, w.y - 13f, 7f, w.bold, SOFT) }
            w.y -= 20f
        }
        w.room(70f)
        head()
        sheet.items.groupBy { it.category }.forEach { (category, items) ->
            if (w.y - 44f < BOTTOM) {
                w.newPage()
                head()
            }
            w.text(t("pdf.dossierCategory.${category.name}").uppercase(), LEFT + CELL_PAD, w.y - 14f, 7.5f, w.bold, accentText)
            w.y -= 20f
            items.forEach { item ->
                val titleLines = w.wrap(item.title, w.bold, 8.5f, columns[0].width - CELL_PAD * 2).take(3)
                val rowH = titleLines.size * 11f + 12f
                if (w.y - rowH < BOTTOM) {
                    w.newPage()
                    head()
                }
                val baseline = w.y - 12f
                titleLines.forEachIndexed { i, text -> w.text(text, xs[0] + CELL_PAD, baseline - i * 11f, 8.5f, w.bold, INK) }
                item.supplierId?.let { sheet.suppliers[it] }?.let { w.text(w.fit(it, w.regular, 8f, columns[1].width - CELL_PAD * 2), xs[1] + CELL_PAD, baseline, 8f, w.regular, SOFT) }
                val received = item.receivedOn
                val (status, color, font) = when {
                    received != null -> Triple(t("pdf.dossierReceived", "date" to BuildingCopy.date(received)), INK, w.regular)
                    item.required -> Triple(t("pdf.dossierMissing"), accentText, w.bold)
                    else -> Triple(t("pdf.dossierOptional"), MUTED, w.regular)
                }
                w.text(w.fit(status, font, 8f, columns[2].width - CELL_PAD * 2), xs[2] + CELL_PAD, baseline, 8f, font, color)
                item.file?.name?.let { w.text(w.fit(it, w.regular, 7.5f, columns[3].width - CELL_PAD * 2), xs[3] + CELL_PAD, baseline, 7.5f, w.regular, SOFT) }
                w.y -= rowH
                w.line(RULE, LEFT, w.y, RIGHT, w.y, 0.5f)
            }
        }
        w.y -= 16f
    }

    // ── The measurement ───────────────────────────────────────────────────────────────────────────

    private class Column(val label: String, val width: Float, val right: Boolean)

    private fun measurementLines(w: Writer, m: Measurement) {
        val columns = listOf(
            Column(t("pdf.thLine"), 171f, false), Column(t("pdf.thUnit"), 32f, false),
            Column(t("pdf.thContract"), 50f, true), Column(t("pdf.thPrevious"), 50f, true), Column(t("pdf.thPeriod"), 50f, true),
            Column(t("pdf.thToDate"), 50f, true), Column("%", 36f, true), Column(t("pdf.thValue"), 76f, true),
        )
        val xs = columns.runningFold(LEFT) { x, c -> x + c.width }
        fun head() {
            w.fill(SURFACE, LEFT, w.y - 20f, WIDTH, 20f)
            columns.forEachIndexed { i, c ->
                if (c.right) w.textRight(c.label, xs[i + 1] - CELL_PAD, w.y - 13f, 7f, w.bold, SOFT)
                else w.text(w.fit(c.label, w.bold, 7f, c.width - CELL_PAD * 2), xs[i] + CELL_PAD, w.y - 13f, 7f, w.bold, SOFT)
            }
            w.y -= 20f
        }
        w.room(44f)
        head()
        m.lines.forEach { line ->
            val description = w.wrap(line.description, w.regular, 8f, columns[0].width - CELL_PAD * 2)
            val rowH = description.size * 10.5f + 8f
            if (w.y - rowH < BOTTOM) {
                w.newPage()
                head()
            }
            val baseline = w.y - 12f
            description.forEachIndexed { i, text -> w.text(text, LEFT + CELL_PAD, baseline - i * 10.5f, 8f, w.regular, INK) }
            w.text(w.fit(line.unit, w.regular, 8f, columns[1].width - CELL_PAD * 2), xs[1] + CELL_PAD, baseline, 8f, w.regular, SOFT)
            val cells = listOf(
                BuildingCopy.decimal(locale, line.quantity), BuildingCopy.decimal(locale, line.previousQty),
                BuildingCopy.decimal(locale, MeasurementMath.periodQty(line)), BuildingCopy.decimal(locale, line.toDateQty),
                BuildingCopy.pct(locale, MeasurementMath.pctToDate(line)), BuildingCopy.money(locale, MeasurementMath.periodCents(line)),
            )
            cells.forEachIndexed { i, value ->
                val font = if (i == cells.lastIndex) w.bold else w.regular
                w.textRight(value, xs[i + 3] - CELL_PAD, baseline, 8f, font, INK)
            }
            w.y -= rowH
            w.line(RULE, LEFT, w.y, RIGHT, w.y, 0.5f)
        }
        w.y -= 16f
    }

    private fun measurementTotals(w: Writer, m: Measurement) {
        val totals = MeasurementMath.totals(m.lines, m.retentionPct)
        val rows = listOfNotNull(
            t("pdf.totalContract") to BuildingCopy.money(locale, totals.contractCents),
            t("pdf.totalPrevious") to BuildingCopy.money(locale, totals.previousCents),
            t("pdf.totalToDate") to BuildingCopy.money(locale, totals.toDateCents),
            t("pdf.totalPeriod") to BuildingCopy.money(locale, totals.grossCents),
            if (m.retentionPct > 0) t("retention", "pct" to BuildingCopy.percent(locale, m.retentionPct)) to BuildingCopy.money(locale, -totals.retentionCents) else null,
        )
        w.room(rows.size * 16f + 34f)
        val x = RIGHT - 250f
        val top = w.y
        val done = if (totals.contractCents > 0) (totals.toDateCents.toDouble() / totals.contractCents * 100).coerceIn(0.0, 100.0) else 0.0
        w.text(t("pdf.done", "pct" to BuildingCopy.pct(locale, done)), LEFT, top - 11f, 9.5f, w.bold, INK)
        w.fill(RULE, LEFT, top - 26f, 200f, 5f)
        w.fill(accent, LEFT, top - 26f, (200 * done / 100).toFloat(), 5f)
        rows.forEach { (label, value) ->
            w.text(label, x, w.y - 11f, 8.5f, w.regular, SOFT)
            w.textRight(value, RIGHT, w.y - 11f, 8.5f, w.regular, INK)
            w.y -= 16f
        }
        w.fill(accent, x - 8f, w.y - 22f, 258f, 22f)
        w.text(t("pdf.totalNet"), x, w.y - 15f, 9.5f, w.bold, onAccent)
        w.textRight(BuildingCopy.money(locale, totals.netCents), RIGHT - 4f, w.y - 15f, 10f, w.bold, onAccent)
        w.y -= 40f
    }

    private fun signatures(w: Writer, left: String = t("pdf.contractor"), right: String = t("pdf.owner")) {
        w.room(96f)
        val boxW = (WIDTH - 24f) / 2
        listOf(left, right).forEachIndexed { i, label ->
            val x = LEFT + i * (boxW + 24f)
            w.text(label, x, w.y - 10f, 8.5f, w.bold, SOFT)
            w.line(INK, x, w.y - 58f, x + boxW, w.y - 58f, 0.6f)
            w.text("${t("pdf.signDate")}: ____ / ____ / ________", x, w.y - 74f, 8f, w.regular, MUTED)
        }
        w.y -= 92f
    }

    // ── The change order ──────────────────────────────────────────────────────────────────────────

    /** One priced line of a change order or a purchase order. */
    private class PriceRow(val description: String, val quantity: Double, val unit: String, val unitPriceCents: Long, val totalCents: Long)

    private fun changeLines(w: Writer, c: ChangeOrder) =
        priceLines(w, c.items.map { PriceRow(it.description, it.quantity, it.unit, it.unitPriceCents, it.totalCents) })

    private fun priceLines(w: Writer, rows: List<PriceRow>) {
        val columns = listOf(
            Column(t("pdf.thLine"), 255f, false), Column(t("pdf.thQty"), 55f, true), Column(t("pdf.thUnit"), 40f, false),
            Column(t("pdf.thUnitPrice"), 80f, true), Column(t("pdf.thTotal"), 85f, true),
        )
        val xs = columns.runningFold(LEFT) { x, col -> x + col.width }
        fun head() {
            w.fill(SURFACE, LEFT, w.y - 20f, WIDTH, 20f)
            columns.forEachIndexed { i, col ->
                if (col.right) w.textRight(col.label, xs[i + 1] - CELL_PAD, w.y - 13f, 7f, w.bold, SOFT)
                else w.text(w.fit(col.label, w.bold, 7f, col.width - CELL_PAD * 2), xs[i] + CELL_PAD, w.y - 13f, 7f, w.bold, SOFT)
            }
            w.y -= 20f
        }
        w.room(44f)
        head()
        rows.forEach { item ->
            val description = w.wrap(item.description, w.regular, 8.5f, columns[0].width - CELL_PAD * 2)
            val rowH = description.size * 11f + 8f
            if (w.y - rowH < BOTTOM) {
                w.newPage()
                head()
            }
            val baseline = w.y - 12f
            description.forEachIndexed { i, text -> w.text(text, LEFT + CELL_PAD, baseline - i * 11f, 8.5f, w.regular, INK) }
            w.textRight(BuildingCopy.decimal(locale, item.quantity), xs[2] - CELL_PAD, baseline, 8.5f, w.regular, INK)
            w.text(w.fit(item.unit, w.regular, 8.5f, columns[2].width - CELL_PAD * 2), xs[2] + CELL_PAD, baseline, 8.5f, w.regular, SOFT)
            w.textRight(BuildingCopy.money(locale, item.unitPriceCents), xs[4] - CELL_PAD, baseline, 8.5f, w.regular, INK)
            w.textRight(BuildingCopy.money(locale, item.totalCents), xs[5] - CELL_PAD, baseline, 8.5f, w.bold, INK)
            w.y -= rowH
            w.line(RULE, LEFT, w.y, RIGHT, w.y, 0.5f)
        }
        w.y -= 16f
    }

    private fun changeTotals(w: Writer, c: ChangeOrder) {
        w.room(48f)
        val x = RIGHT - 250f
        w.text(t("pdf.days"), LEFT, w.y - 11f, 8.5f, w.regular, SOFT)
        w.text(days(c.daysImpact), LEFT, w.y - 25f, 9.5f, w.bold, INK)
        w.fill(accent, x - 8f, w.y - 22f, 258f, 22f)
        w.text(t("pdf.changeTotal.${c.kind.name}"), x, w.y - 15f, 9.5f, w.bold, onAccent)
        w.textRight(BuildingCopy.money(locale, c.signedCents), RIGHT - 4f, w.y - 15f, 10f, w.bold, onAccent)
        w.y -= 44f
    }

    private fun days(n: Int): String = when {
        n == 0 -> t("pdf.daysNone")
        n == 1 -> t("pdf.daysMore1")
        n == -1 -> t("pdf.daysLess1")
        n > 0 -> t("pdf.daysMore", "n" to n.toString())
        else -> t("pdf.daysLess", "n" to (-n).toString())
    }

    /** The contract and the planned end without this change and with it. */
    private fun changeEffect(w: Writer, sheet: ChangeSheet) {
        val b = sheet.budget
        val rows = listOfNotNull(
            t("pdf.contractBefore") to BuildingCopy.money(locale, b.beforeCents),
            t("pdf.contractAfter") to BuildingCopy.money(locale, b.afterCents),
            b.endBefore?.let { t("pdf.endBefore") to BuildingCopy.date(it) },
            b.endAfter?.let { t("pdf.endAfter") to BuildingCopy.date(it) },
        )
        w.room(rows.size * 16f + 30f)
        w.text(t("pdf.effectTitle").uppercase(), LEFT, w.y - 8f, 6.8f, w.bold, MUTED)
        w.y -= 16f
        rows.forEachIndexed { i, (label, value) ->
            val strong = i == 1 || i == 3
            w.text(label, LEFT, w.y - 11f, 9f, if (strong) w.bold else w.regular, if (strong) INK else SOFT)
            w.textRight(value, LEFT + 330f, w.y - 11f, 9f, if (strong) w.bold else w.regular, INK)
            w.y -= 16f
        }
        w.y -= 14f
    }

    /** Who decided and when, how and from where; signature boxes while nobody has. */
    private fun changeDecision(w: Writer, sheet: ChangeSheet) {
        val c = sheet.change
        w.room(40f)
        w.text(t("pdf.decisionTitle").uppercase(), LEFT, w.y - 8f, 6.8f, w.bold, MUTED)
        w.y -= 16f
        if (c.status != ChangeOrderStatus.APPROVED && c.status != ChangeOrderStatus.REJECTED) {
            w.text(t("pdf.awaiting"), LEFT, w.y - 10f, 9.5f, w.regular, INK)
            w.y -= 30f
            signatures(w)
            return
        }
        val line = t("pdf.decided.${c.status.name}", "name" to c.decidedBy.orEmpty(), "when" to sheet.decidedOn.orEmpty())
        w.wrap(line, w.bold, 10f, WIDTH).forEach {
            w.room(14f)
            w.text(it, LEFT, w.y - 10f, 10f, w.bold, INK)
            w.y -= 14f
        }
        c.decidedVia?.let {
            w.text(t("pdf.via.${it.name}"), LEFT, w.y - 9f, 8.5f, w.regular, SOFT)
            w.y -= 14f
        }
        c.decisionProof?.let { proof ->
            val text = t("pdf.proof", "ip" to (proof.ip ?: "—"), "device" to (proof.userAgent ?: "—"))
            w.wrap(text, w.regular, 7.5f, WIDTH).take(3).forEach {
                w.room(11f)
                w.text(it, LEFT, w.y - 8f, 7.5f, w.regular, MUTED)
                w.y -= 11f
            }
        }
        w.y -= 6f
        c.decisionNote?.takeIf { it.isNotBlank() }?.let { paragraphBlock(w, t("pdf.notes"), it) }
    }

    // ── The diary ─────────────────────────────────────────────────────────────────────────────────

    private fun diaryDay(w: Writer, day: DiaryDay) {
        val e = day.entry
        w.room(64f)
        w.fill(SURFACE, LEFT, w.y - 22f, WIDTH, 22f)
        w.text(BuildingCopy.longDate(locale, e.day), LEFT + 8f, w.y - 15f, 10f, w.bold, INK)
        val facts = listOfNotNull(
            e.weather?.let { t("pdf.weather.${it.name}") },
            e.temperatureC?.let { "$it °C" },
            e.workers?.let { t("pdf.workers", "n" to it.toString()) },
            e.lostHours?.takeIf { it > 0 }?.let { t("pdf.lostHours", "n" to BuildingCopy.decimal(locale, it, 1)) },
        ).joinToString("  ·  ")
        if (facts.isNotEmpty()) w.textRight(facts, RIGHT - 8f, w.y - 15f, 8f, w.regular, SOFT)
        w.y -= 32f
        listOf(
            t("pdf.workDone") to e.workDone, t("pdf.equipment") to e.equipment, t("pdf.materials") to e.materials,
            t("pdf.visitors") to e.visitors, t("pdf.incidents") to e.incidents,
        ).forEach { (label, text) -> text?.takeIf { it.isNotBlank() }?.let { paragraphBlock(w, label, it) } }
        if (e.progress.isNotEmpty()) {
            val moved = e.progress.joinToString("  ·  ") { t("pdf.phaseMoved", "name" to it.phaseName, "from" to it.fromPct.toString(), "to" to it.toPct.toString()) }
            paragraphBlock(w, t("pdf.progress"), moved)
        }
        photoGrid(w, day.photos)
        if (day.morePhotos > 0) {
            w.room(14f)
            w.text(t("pdf.morePhotos", "n" to day.morePhotos.toString()), LEFT, w.y - 9f, 7.5f, w.regular, MUTED)
            w.y -= 16f
        }
        w.y -= 10f
    }

    private fun photoGrid(w: Writer, photos: List<DiaryPhoto>) {
        val cellW = (WIDTH - PHOTO_GAP * (PHOTO_COLUMNS - 1)) / PHOTO_COLUMNS
        photos.mapNotNull { photo -> w.image(photo.jpeg)?.let { it to photo.caption } }.chunked(PHOTO_COLUMNS).forEach { row ->
            val sized = row.map { (image, caption) ->
                val scale = min(cellW / image.width, PHOTO_MAX_H / image.height)
                Triple(image, image.width * scale to image.height * scale, caption?.takeIf { it.isNotBlank() }?.let { w.wrap(it, w.regular, 7f, cellW).take(2) }.orEmpty())
            }
            val rowH = sized.maxOf { it.second.second + it.third.size * 9f } + 12f
            w.room(rowH)
            sized.forEachIndexed { i, (image, size, caption) ->
                val x = LEFT + i * (cellW + PHOTO_GAP)
                w.cs.drawImage(image, x, w.y - size.second, size.first, size.second)
                caption.forEachIndexed { line, text -> w.text(text, x, w.y - size.second - 9f - line * 9f, 7f, w.regular, MUTED) }
            }
            w.y -= rowH
        }
    }

    // ── Shared blocks ─────────────────────────────────────────────────────────────────────────────

    /** The company (its logo, or its name in its colour, and its details), the title, and the record's facts. */
    private fun header(w: Writer, title: String, status: String?, facts: List<Pair<String, String>>) {
        val company = template.companyName
        val logo = logoBytes()?.let { w.image(it) }
        if (logo != null) {
            val scale = min(LOGO_W / logo.width, LOGO_H / logo.height)
            w.cs.drawImage(logo, LEFT, w.y - logo.height * scale, logo.width * scale, logo.height * scale)
        } else {
            w.text(w.fit(company, w.bold, 15f, 260f), LEFT, w.y - 16f, 15f, w.bold, accentText)
            template.tagline.takeIf { it.isNotBlank() }?.let { w.text(w.fit(it, w.regular, 8f, 260f), LEFT, w.y - 30f, 8f, w.regular, MUTED) }
        }
        val details = listOfNotNull(
            company.takeIf { logo != null && it.isNotBlank() },
            template.taxId.takeIf { it.isNotBlank() }?.let { t("pdf.taxId", "id" to it) },
            template.address.takeIf { it.isNotBlank() },
            listOf(template.phone, template.email).filter { it.isNotBlank() }.joinToString("  ·  ").takeIf { it.isNotBlank() },
        )
        details.forEachIndexed { i, line ->
            val font = if (i == 0 && logo != null) w.bold else w.regular
            w.textRight(w.fit(line, font, 8f, 240f), RIGHT, w.y - 10f - i * 11f, 8f, font, if (i == 0 && logo != null) INK else SOFT)
        }
        w.y -= LOGO_H + 12f
        w.line(accent, LEFT, w.y, RIGHT, w.y, 1.2f)
        w.y -= 30f
        w.text(w.fit(title, w.bold, 18f, WIDTH - 120f), LEFT, w.y, 18f, w.bold, INK)
        status?.let { w.textRight(it.uppercase(), RIGHT, w.y + 3f, 8f, w.bold, accentText) }
        w.y -= 22f
        val colW = WIDTH / 2
        facts.chunked(2).forEach { pair ->
            val lines = pair.map { (_, value) -> w.wrap(value, w.regular, 9.5f, colW - 14f).take(2) }
            pair.forEachIndexed { i, (label, _) ->
                val x = LEFT + i * colW
                w.text(label.uppercase(), x, w.y - 8f, 6.8f, w.bold, MUTED)
                lines[i].forEachIndexed { line, text -> w.text(text, x, w.y - 21f - line * 12f, 9.5f, w.regular, INK) }
            }
            w.y -= 16f + lines.maxOf { it.size } * 12f + 4f
        }
        w.y -= 12f
    }

    /** A small uppercase label and its text, wrapped, breaking across pages line by line. */
    private fun paragraphBlock(w: Writer, label: String, text: String) {
        w.room(30f)
        w.text(label.uppercase(), LEFT, w.y - 8f, 6.8f, w.bold, MUTED)
        w.y -= 14f
        text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.forEach { paragraph ->
            w.wrap(paragraph, w.regular, 9f, WIDTH).forEach { line ->
                w.room(12f)
                w.text(line, LEFT, w.y - 9f, 9f, w.regular, INK)
                w.y -= 12f
            }
        }
        w.y -= 8f
    }

    private fun clientLine(client: Client) =
        listOfNotNull(client.name, client.taxId?.takeIf { it.isNotBlank() }?.let { t("pdf.taxId", "id" to it) }).joinToString(" · ")

    private fun logoBytes(): ByteArray? =
        template.logoPath?.takeIf { it.isNotBlank() }?.let { path -> runCatching { Files.readAllBytes(Path.of(path)) }.getOrNull() }

    /** Lays [content] out from page to page, then numbers the pages and writes the footer on each. */
    private fun write(runningHead: String, content: (Writer) -> Unit): ByteArray = PDDocument().use { doc ->
        val w = Writer(doc, font(doc, "pdf/Montserrat-Regular.ttf", Standard14Fonts.FontName.HELVETICA), font(doc, "pdf/Montserrat-Bold.ttf", Standard14Fonts.FontName.HELVETICA_BOLD), runningHead)
        w.newPage()
        content(w)
        w.cs.close()
        val footer = template.footerText.ifBlank { template.companyName }
        w.pages.forEachIndexed { i, page ->
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                w.cs = cs
                w.line(RULE, LEFT, 42f, RIGHT, 42f, 0.5f)
                w.text(w.fit(footer, w.regular, 7.5f, 360f), LEFT, 30f, 7.5f, w.regular, MUTED)
                w.textRight(t("pdf.page", "n" to (i + 1).toString(), "total" to w.pages.size.toString()), RIGHT, 30f, 7.5f, w.regular, MUTED)
            }
        }
        ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
    }

    private fun font(doc: PDDocument, resource: String, fallback: Standard14Fonts.FontName): PDFont =
        javaClass.classLoader.getResourceAsStream(resource)?.use { stream -> runCatching { PDType0Font.load(doc, stream, true) }.getOrNull() }
            ?: PDType1Font(fallback)

    /** A page cursor: [y] is where the next block starts, and [room] turns the page when a block wouldn't fit. */
    private class Writer(val doc: PDDocument, val regular: PDFont, val bold: PDFont, val runningHead: String) {
        lateinit var cs: PDPageContentStream
        val pages = mutableListOf<PDPage>()
        var y = TOP

        fun newPage() {
            if (pages.isNotEmpty()) cs.close()
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            pages += page
            cs = PDPageContentStream(doc, page)
            y = TOP
            if (pages.size > 1) {
                text(fit(runningHead, regular, 8f, WIDTH), LEFT, y - 8f, 8f, regular, MUTED)
                y -= 24f
            }
        }

        fun room(height: Float) {
            if (y - height < BOTTOM) newPage()
        }

        fun text(value: String, x: Float, y: Float, size: Float, font: PDFont, color: Color) {
            val safe = printable(value, font).ifBlank { return }
            cs.beginText()
            cs.setNonStrokingColor(color)
            cs.setFont(font, size)
            cs.newLineAtOffset(x, y)
            cs.showText(safe)
            cs.endText()
        }

        fun textRight(value: String, right: Float, y: Float, size: Float, font: PDFont, color: Color) =
            text(value, right - width(value, font, size), y, size, font, color)

        fun width(value: String, font: PDFont, size: Float): Float = font.getStringWidth(printable(value, font)) / 1000f * size

        /** [value] cut with an ellipsis so it fits [max] on one line. */
        fun fit(value: String, font: PDFont, size: Float, max: Float): String {
            val clean = printable(value, font)
            if (width(clean, font, size) <= max) return clean
            var cut = clean
            while (cut.isNotEmpty() && width("$cut…", font, size) > max) cut = cut.dropLast(1)
            return "${cut.trimEnd()}…"
        }

        /** [value] in lines no wider than [max]; a word longer than a line is cut to fit. */
        fun wrap(value: String, font: PDFont, size: Float, max: Float): List<String> {
            val lines = mutableListOf<String>()
            var current = ""
            printable(value, font).split(Regex("\\s+")).filter { it.isNotEmpty() }.forEach { word ->
                val candidate = if (current.isEmpty()) word else "$current $word"
                if (width(candidate, font, size) <= max) {
                    current = candidate
                } else {
                    if (current.isNotEmpty()) lines += current
                    current = word
                    if (width(word, font, size) > max) {
                        lines += fit(word, font, size, max)
                        current = ""
                    }
                }
            }
            if (current.isNotEmpty()) lines += current
            return lines.ifEmpty { listOf("") }
        }

        fun fill(color: Color, x: Float, y: Float, w: Float, h: Float) {
            if (w <= 0f || h <= 0f) return
            cs.setNonStrokingColor(color)
            cs.addRect(x, y, w, h)
            cs.fill()
        }

        fun line(color: Color, x1: Float, y1: Float, x2: Float, y2: Float, width: Float) {
            cs.setStrokingColor(color)
            cs.setLineWidth(width)
            cs.moveTo(x1, y1)
            cs.lineTo(x2, y2)
            cs.stroke()
        }

        /** A photo or logo PDFBox can read; null otherwise (a WebP), which then just isn't printed. */
        fun image(bytes: ByteArray): PDImageXObject? = runCatching { PDImageXObject.createFromByteArray(doc, bytes, "image") }.getOrNull()

        /** [value] on one line, with the characters [font] has no glyph for swapped for a plain one or left out. */
        private fun printable(value: String, font: PDFont): String {
            val clean = value.replace(Regex("[\\r\\n\\t]+"), " ").filter { it.code >= 0x20 }
            if (encodes(font, clean)) return clean
            val out = StringBuilder()
            var i = 0
            while (i < clean.length) {
                val glyph = String(Character.toChars(clean.codePointAt(i)))
                when {
                    encodes(font, glyph) -> out.append(glyph)
                    glyph == "–" || glyph == "—" -> out.append('-')
                    glyph == "’" -> out.append('\'')
                }
                i += glyph.length
            }
            return out.toString()
        }

        private fun encodes(font: PDFont, value: String): Boolean = runCatching { font.encode(value) }.isSuccess
    }

    companion object {
        /** Photos printed with each diary day. */
        const val DIARY_PHOTOS = 6

        private const val LEFT = 40f
        private const val RIGHT = 555f
        private const val WIDTH = RIGHT - LEFT
        private const val TOP = 802f
        private const val BOTTOM = 58f
        private const val CELL_PAD = 4f
        private const val LOGO_W = 150f
        private const val LOGO_H = 46f
        private const val PHOTO_COLUMNS = 3
        private const val PHOTO_GAP = 10f
        private const val PHOTO_MAX_H = 118f

        private val INK = Color(17, 19, 24)
        private val SOFT = Color(71, 84, 103)
        private val MUTED = Color(102, 112, 133)
        private val RULE = Color(228, 231, 236)
        private val SURFACE = Color(244, 246, 248)
        private val DEFAULT_ACCENT = Color(150, 170, 182)
    }
}