package com.rfm.edubot.building

import com.rfm.edubot.building.model.AwardChoice
import com.rfm.edubot.building.model.AwardRejection
import com.rfm.edubot.building.model.AwardStatus
import com.rfm.edubot.building.model.LinkProof
import com.rfm.edubot.building.model.OfferVia
import com.rfm.edubot.building.model.OrderLine
import com.rfm.edubot.building.model.OrderStatus
import com.rfm.edubot.building.model.PackageAward
import com.rfm.edubot.building.model.PackageItem
import com.rfm.edubot.building.model.PackageKind
import com.rfm.edubot.building.model.PriceRequest
import com.rfm.edubot.building.model.ProcurementSettings
import com.rfm.edubot.building.model.Project
import com.rfm.edubot.building.model.PurchaseOrder
import com.rfm.edubot.building.model.PurchasePackage
import com.rfm.edubot.building.model.RequestStatus
import com.rfm.edubot.building.model.SupplierDocumentState
import com.rfm.edubot.crm.eurToCents
import com.rfm.edubot.crm.model.Supplier
import com.rfm.edubot.dashboard.DashboardModules
import com.rfm.edubot.events.SubjectRef
import com.rfm.edubot.events.SubjectTypes
import com.rfm.edubot.notifications.NotificationAudience
import com.rfm.edubot.notifications.NotificationKinds
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus
import org.bson.types.ObjectId

/**
 * Buying for a project: packages of lines (a chapter of the budget), the suppliers asked for a price on each and what
 * they offered, the award that says who supplies which line, the orders that award issues, and what is delivered and
 * invoiced against each order.
 *
 * - A package's lines can change until it is awarded; an award needs a received price for every line.
 * - Above the company's approval limit only an admin's award is final: anyone else's waits for an admin ([approve] or
 *   [reject]). An expired paper of a chosen supplier blocks the award (when the company turned that on) or has to be
 *   acknowledged, and the acknowledgement is kept on the award.
 * - An approved award issues one order per supplier it chose, at the offered prices. Deliveries can't exceed what was
 *   ordered; an invoice number can't be entered twice for the same supplier; an order with a delivery or an invoice
 *   can't be cancelled.
 * - Where a package or an order stands is told from what is stored ([ProcurementRules]), never kept next to it.
 */
class ProcurementService(private val records: BuildingRecords) {
    // ── Packages ─────────────────────────────────────────────────────────────────────────────────

    suspend fun create(projectId: ObjectId?, draft: PackageDraft, stamp: Stamp): Outcome<PurchasePackage> {
        val project = projectId?.let { records.projects.findById(it) } ?: return invalid("project_not_found")
        if (records.purchasePackages.count(project.id) >= ProcurementLimits.PACKAGES) return conflict("too_many_packages")
        val base = PurchasePackage(
            tenantId = records.tenantId, projectId = project.id, number = "", name = "",
            createdBy = stamp.who, createdAt = stamp.now, updatedAt = stamp.now,
        )
        val parsed = packageFrom(draft, base).orElse { return it.refused() }
        if (parsed.name.isBlank()) return invalid("name_required", "name")
        if (parsed.items.isEmpty()) return invalid("items_required", "items")
        if (!planHas(project.id, parsed.activityId, null)) return invalid("activity_not_found", "activityId")
        return Outcome.Done(store(parsed, project))
    }

    /**
     * A package made of lines of the project's contract: each becomes one of its lines, remembering which contract line
     * it buys. A contract line goes in one package only, so what is left over is told from what is covered.
     */
    suspend fun createFromContract(projectId: ObjectId?, draft: FromContractDraft, stamp: Stamp): Outcome<PurchasePackage> {
        val project = projectId?.let { records.projects.findById(it) } ?: return invalid("project_not_found")
        if (records.purchasePackages.count(project.id) >= ProcurementLimits.PACKAGES) return conflict("too_many_packages")
        val wanted = draft.lineIds.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (wanted.isEmpty()) return invalid("lines_required", "lineIds")
        if (wanted.size > ProcurementLimits.ITEMS) return invalid("too_many_items", "lineIds")
        val lines = wanted.map { id -> project.contract.firstOrNull { it.id == id } ?: return invalid("line_not_found", "lineIds") }
        val covered = records.purchasePackages.forProject(project.id).flatMap { pack -> pack.items.mapNotNull { it.contractLineId } }.toSet()
        lines.firstOrNull { it.id in covered }?.let { return conflict("line_already_in_package", it.id) }
        val kind = draft.kind?.let { enumOf<PackageKind>(it) ?: return invalid("invalid_kind", "kind") } ?: PackageKind.PURCHASE
        val name = draft.name?.trim()?.takeIf { it.isNotEmpty() } ?: lines.first().description.take(BuildingLimits.NAME).trim()
        if (name.length > BuildingLimits.NAME) return invalid("name_too_long", "name")
        val pack = PurchasePackage(
            tenantId = records.tenantId, projectId = project.id, number = "", name = name, kind = kind,
            items = lines.map { PackageItem(newLineId(), it.description, it.unit, it.quantity, null, it.id) },
            createdBy = stamp.who, createdAt = stamp.now, updatedAt = stamp.now,
        )
        return Outcome.Done(store(pack, project))
    }

    /** Whether [wanted] is no new link or an activity of the project's plan: a link already there may outlive its activity, a new one may not. */
    private suspend fun planHas(projectId: ObjectId, wanted: String?, current: String?): Boolean =
        wanted == null || wanted == current || records.schedules.forProject(projectId)?.activities?.any { it.id == wanted } == true

    private suspend fun store(pack: PurchasePackage, project: Project): PurchasePackage {
        val stored = pack.copy(number = records.purchasePackages.nextNumber())
        records.purchasePackages.insert(stored)
        records.events.packageCreated(stored, project)
        return stored
    }

    /** A package's words and lines; its lines and kind are fixed once it is awarded. An edit that changes nothing writes nothing. */
    suspend fun update(id: ObjectId, draft: PackageDraft, stamp: Stamp): Outcome<PurchasePackage> {
        val pack = records.purchasePackages.findById(id) ?: return Outcome.NotFound
        val project = records.projects.findById(pack.projectId) ?: return Outcome.NotFound
        val edited = packageFrom(draft, pack).orElse { return it.refused() }
        if (edited.name.isBlank()) return invalid("name_required", "name")
        if (edited.items.isEmpty()) return invalid("items_required", "items")
        if (!planHas(project.id, edited.activityId, pack.activityId)) return invalid("activity_not_found", "activityId")
        if (pack.award != null && (edited.items != pack.items || edited.kind != pack.kind)) return conflict("package_locked")
        if (edited == pack) return Outcome.Done(pack)
        val stored = records.purchasePackages.replace(pack, edited.copy(updatedAt = stamp.now)) ?: return conflict("conflict")
        records.events.packageUpdated(stored, project)
        return Outcome.Done(stored)
    }

    /** A package with orders is the record of what was bought, and stays; one without goes with the requests made for it. */
    suspend fun delete(id: ObjectId): Outcome<Unit> {
        val pack = records.purchasePackages.findById(id) ?: return Outcome.NotFound
        val project = records.projects.findById(pack.projectId) ?: return Outcome.NotFound
        if (records.purchaseOrders.forPackage(pack.id).isNotEmpty()) return conflict("has_orders")
        records.priceRequests.deleteForPackage(pack.id)
        records.purchasePackages.delete(pack.id)
        records.events.packageDeleted(pack, project)
        return Outcome.Done(Unit)
    }

    // ── Asking for prices ────────────────────────────────────────────────────────────────────────

    /** Asks each supplier of the draft for a price (one that was already asked is left as it is); the new requests are returned. */
    suspend fun ask(packageId: ObjectId, draft: AskDraft, stamp: Stamp): Outcome<List<PriceRequest>> {
        val pack = records.purchasePackages.findById(packageId) ?: return Outcome.NotFound
        val project = records.projects.findById(pack.projectId) ?: return Outcome.NotFound
        if (pack.award != null) return conflict("already_awarded")
        val ids = draft.supplierIds.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (ids.isEmpty()) return invalid("suppliers_required", "supplierIds")
        val replyBy = date(draft.replyBy, null, "replyBy").orElse { return it.refused() }
        val wanted = ids.map { raw -> objectIdOrNull(raw) ?: return invalid("supplier_not_found", "supplierIds") }
        val suppliers = records.suppliers.findByIds(wanted)
        for (id in wanted) {
            val supplier = suppliers[id] ?: return invalid("supplier_not_found", "supplierIds")
            if (supplier.archivedAt != null) return invalid("supplier_archived", "supplierIds")
        }
        val asked = records.priceRequests.forPackage(pack.id).map { it.supplierId }.toSet()
        if (asked.size + wanted.count { it !in asked } > ProcurementLimits.SUPPLIERS_PER_PACKAGE) return conflict("too_many_suppliers")
        val created = ArrayList<PriceRequest>()
        for (supplierId in wanted) {
            val request = PriceRequest(
                tenantId = records.tenantId, projectId = pack.projectId, packageId = pack.id, supplierId = supplierId,
                replyBy = replyBy, sentBy = stamp.who, sentAt = stamp.now, updatedAt = stamp.now,
            )
            if (records.priceRequests.insert(request)) created += request
        }
        if (created.isEmpty()) return conflict("already_asked")
        records.events.packageConsulted(pack, project, created.mapNotNull { suppliers[it.supplierId] })
        return Outcome.Done(created)
    }

    /** What the supplier offered, typed by the team (it came by email or by phone); an offer given before is replaced whole. */
    suspend fun recordOffer(requestId: ObjectId, draft: OfferDraft, stamp: Stamp): Outcome<PriceRequest> {
        val request = records.priceRequests.findById(requestId) ?: return Outcome.NotFound
        return storeOffer(request, draft, stamp, OfferVia.TEAM, null)
    }

    /**
     * What a supplier typed in their own link: the same offer the team can type for them, kept as theirs, with the [name]
     * they gave (already in [stamp]) and [proof] of where it came from. Only on a request addressed to that supplier, and
     * only while the package is still being decided.
     */
    suspend fun answerFromLink(requestId: ObjectId, supplierId: ObjectId, name: String, draft: OfferDraft, proof: LinkProof?, stamp: Stamp): Outcome<PriceRequest> {
        val request = records.priceRequests.findById(requestId)?.takeIf { it.supplierId == supplierId } ?: return Outcome.NotFound
        when (val typed = linkWords(name, null)) {
            is Outcome.Refused -> return typed
            Outcome.NotFound -> return Outcome.NotFound
            is Outcome.Done -> Unit
        }
        return storeOffer(request, draft, stamp, OfferVia.SUPPLIER_LINK, proof)
    }

    private suspend fun storeOffer(request: PriceRequest, draft: OfferDraft, stamp: Stamp, via: OfferVia, proof: LinkProof?): Outcome<PriceRequest> {
        val pack = records.purchasePackages.findById(request.packageId) ?: return Outcome.NotFound
        val project = records.projects.findById(pack.projectId) ?: return Outcome.NotFound
        val supplier = records.suppliers.findById(request.supplierId) ?: return Outcome.NotFound
        if (pack.award != null) return conflict("already_awarded")
        val offer = offerFrom(draft, pack, stamp.who, stamp.now, via, proof).orElse { return it.refused() }
        val next = request.copy(
            status = RequestStatus.RECEIVED, offer = offer, declinedNote = null, declinedBy = null, declinedVia = OfferVia.TEAM, declinedProof = null,
            updatedAt = stamp.now,
        )
        val stored = records.priceRequests.replace(request, next) ?: return conflict("conflict")
        val totals = ProcurementRules.totals(pack, offer)
        records.events.offerReceived(pack, project, supplier, totals.totalCents, totals.complete, via)
        if (via == OfferVia.SUPPLIER_LINK) {
            tellTeam(NotificationKinds.PROCUREMENT_OFFER_RECEIVED, pack, project, supplier, stamp.who, mapOf("totalCents" to totals.totalCents.toString(), "complete" to totals.complete.toString()))
        }
        return Outcome.Done(stored)
    }

    /** The supplier said no: an offer they gave before is dropped with the note they gave. */
    suspend fun decline(requestId: ObjectId, draft: DeclineDraft, stamp: Stamp): Outcome<PriceRequest> {
        val request = records.priceRequests.findById(requestId) ?: return Outcome.NotFound
        return storeDecline(request, draft, stamp, OfferVia.TEAM, null)
    }

    /** The supplier said no from their own link, in the name they gave and with proof of where it came from. */
    suspend fun declineFromLink(requestId: ObjectId, supplierId: ObjectId, name: String, draft: DeclineDraft, proof: LinkProof?, stamp: Stamp): Outcome<PriceRequest> {
        val request = records.priceRequests.findById(requestId)?.takeIf { it.supplierId == supplierId } ?: return Outcome.NotFound
        when (val typed = linkWords(name, null)) {
            is Outcome.Refused -> return typed
            Outcome.NotFound -> return Outcome.NotFound
            is Outcome.Done -> Unit
        }
        return storeDecline(request, draft, stamp, OfferVia.SUPPLIER_LINK, proof)
    }

    private suspend fun storeDecline(request: PriceRequest, draft: DeclineDraft, stamp: Stamp, via: OfferVia, proof: LinkProof?): Outcome<PriceRequest> {
        val pack = records.purchasePackages.findById(request.packageId) ?: return Outcome.NotFound
        if (pack.award != null) return conflict("already_awarded")
        val note = text(draft.note, null, BuildingLimits.NOTE, "note_too_long").orElse { return it.refused() }
        val next = request.copy(
            status = RequestStatus.DECLINED, offer = null, declinedNote = note, declinedBy = stamp.who, declinedVia = via, declinedProof = proof,
            updatedAt = stamp.now,
        )
        val stored = records.priceRequests.replace(request, next) ?: return conflict("conflict")
        val project = records.projects.findById(pack.projectId)
        val supplier = records.suppliers.findById(request.supplierId)
        if (project != null && supplier != null) {
            records.events.offerDeclined(pack, project, supplier, via)
            if (via == OfferVia.SUPPLIER_LINK) tellTeam(NotificationKinds.PROCUREMENT_OFFER_DECLINED, pack, project, supplier, stamp.who, emptyMap())
        }
        return Outcome.Done(stored)
    }

    /** The bell for the whole team: a supplier answered a price request from their link. Best effort, like the other bells. */
    private suspend fun tellTeam(kind: String, pack: PurchasePackage, project: Project, supplier: Supplier, by: String, more: Map<String, String>) {
        runCatching {
            records.notifications.notify(
                tenantId = records.tenantId,
                kind = kind,
                audience = NotificationAudience.ALL,
                params = mapOf("number" to pack.number, "name" to pack.name, "project" to project.number, "supplier" to supplier.name, "by" to by) + more,
                link = DashboardModules.PROJECTS,
                subject = SubjectRef.of(SubjectTypes.PURCHASE_PACKAGE, pack.id),
            )
        }
    }

    /** Takes a supplier off the list again (a mistake, or nobody there will answer); not once the package is awarded. */
    suspend fun removeRequest(requestId: ObjectId): Outcome<Unit> {
        val request = records.priceRequests.findById(requestId) ?: return Outcome.NotFound
        val pack = records.purchasePackages.findById(request.packageId) ?: return Outcome.NotFound
        if (pack.award != null) return conflict("already_awarded")
        records.priceRequests.delete(request.id)
        return Outcome.Done(Unit)
    }

    // ── The award ────────────────────────────────────────────────────────────────────────────────

    /**
     * Chooses a received offer for every line of the package. An award within the company's approval limit, or by an
     * admin ([isAdmin]), is final and issues the orders; a larger one by anyone else is proposed and waits for an admin.
     */
    suspend fun award(packageId: ObjectId, draft: AwardDraft, isAdmin: Boolean, stamp: Stamp): Outcome<PurchasePackage> {
        val pack = records.purchasePackages.findById(packageId) ?: return Outcome.NotFound
        val project = records.projects.findById(pack.projectId) ?: return Outcome.NotFound
        if (pack.award != null) return conflict("already_awarded")
        val requests = records.priceRequests.forPackage(pack.id)
        val byRequest = requests.associateBy { it.id }
        val chosen = LinkedHashMap<String, AwardChoice>()
        for (pick in draft.choices.orEmpty()) {
            val itemId = pick.itemId?.trim().orEmpty()
            if (pack.items.none { it.id == itemId }) return invalid("item_not_found", "choices")
            val requestId = pick.requestId?.let(::objectIdOrNull)?.takeIf { it in byRequest } ?: return invalid("request_not_found", "choices")
            if (itemId in chosen) return invalid("duplicate_item", "choices")
            if (ProcurementRules.priceOf(byRequest.getValue(requestId), itemId) == null) return invalid("offer_not_priced", itemId)
            chosen[itemId] = AwardChoice(itemId, requestId)
        }
        pack.items.firstOrNull { it.id !in chosen }?.let { return invalid("item_not_chosen", it.id) }
        val choices = chosen.values.toList()
        val total = ProcurementRules.awardTotal(pack, requests, choices)
        val supplierIds = choices.map { byRequest.getValue(it.requestId).supplierId }.distinct()
        val settings = records.procurementSettings.get()
        val expired = supplierIds.filter { id -> records.supplierDocuments.forSupplier(id).any { it.state(stamp.today) == SupplierDocumentState.EXPIRED } }
        if (expired.isNotEmpty()) {
            val who = expired.joinToString(",") { it.toHexString() }
            if (settings.blockExpiredDocuments) return conflict("supplier_documents_blocked", who)
            if (draft.acknowledgeExpired != true) return conflict("supplier_documents_expired", who)
        }
        val note = text(draft.note, null, BuildingLimits.NOTE, "note_too_long").orElse { return it.refused() }
        val limit = settings.approvalLimitCents
        val waits = !isAdmin && limit != null && total > limit
        val award = PackageAward(
            status = if (waits) AwardStatus.PROPOSED else AwardStatus.APPROVED,
            choices = choices, totalCents = total, proposedBy = stamp.who, proposedAt = stamp.now, note = note, acknowledged = expired,
            decidedBy = if (waits) null else stamp.who, decidedAt = if (waits) null else stamp.now,
        )
        val stored = records.purchasePackages.replace(pack, pack.copy(award = award, rejection = null, updatedAt = stamp.now)) ?: return conflict("conflict")
        if (waits) {
            records.events.awardProposed(stored, project, total, stamp.who)
            askApprovers(stored, project, total, stamp.who)
            return Outcome.Done(stored)
        }
        return issueOrders(stored, project, requests, pack, stamp)
    }

    /** An admin approves a proposed award, which issues its orders. */
    suspend fun approve(packageId: ObjectId, stamp: Stamp): Outcome<PurchasePackage> {
        val pack = records.purchasePackages.findById(packageId) ?: return Outcome.NotFound
        val project = records.projects.findById(pack.projectId) ?: return Outcome.NotFound
        val award = pack.award?.takeIf { it.status == AwardStatus.PROPOSED } ?: return conflict("not_proposed")
        val approved = pack.copy(award = award.copy(status = AwardStatus.APPROVED, decidedBy = stamp.who, decidedAt = stamp.now), updatedAt = stamp.now)
        val stored = records.purchasePackages.replace(pack, approved) ?: return conflict("conflict")
        return issueOrders(stored, project, records.priceRequests.forPackage(pack.id), pack, stamp)
    }

    /** An admin sends a proposed award back, with why; the package is open for another award, and remembers this one's rejection. */
    suspend fun reject(packageId: ObjectId, draft: RejectDraft, stamp: Stamp): Outcome<PurchasePackage> {
        val pack = records.purchasePackages.findById(packageId) ?: return Outcome.NotFound
        val project = records.projects.findById(pack.projectId) ?: return Outcome.NotFound
        val award = pack.award?.takeIf { it.status == AwardStatus.PROPOSED } ?: return conflict("not_proposed")
        val reason = text(draft.reason, null, BuildingLimits.CORRECTION_REASON, "reason_too_long").orElse { return it.refused() }
        val rejection = AwardRejection(stamp.who, stamp.now, reason, award.proposedBy, award.totalCents)
        val stored = records.purchasePackages.replace(pack, pack.copy(award = null, rejection = rejection, updatedAt = stamp.now)) ?: return conflict("conflict")
        records.events.awardRejected(stored, project, reason)
        return Outcome.Done(stored)
    }

    /**
     * One order per supplier the award chose, with the lines it won at the prices it offered and, when its offer
     * gave a lead time, the day it is expected. If an order can't be stored, the ones made are taken back and the
     * package goes back to [before], so the award can be made again.
     */
    private suspend fun issueOrders(awarded: PurchasePackage, project: Project, requests: List<PriceRequest>, before: PurchasePackage, stamp: Stamp): Outcome<PurchasePackage> {
        val award = awarded.award ?: return conflict("not_awarded")
        val byRequest = requests.associateBy { it.id }
        val items = awarded.items.associateBy { it.id }
        val plans = LinkedHashMap<ObjectId, Pair<PriceRequest, List<OrderLine>>>()
        for ((supplierId, picks) in award.choices.groupBy { byRequest.getValue(it.requestId).supplierId }) {
            val request = byRequest.getValue(picks.first().requestId)
            val lines = picks.map { pick ->
                val item = items[pick.itemId] ?: return conflict("item_not_found")
                val price = ProcurementRules.priceOf(byRequest.getValue(pick.requestId), item.id) ?: return conflict("offer_not_priced", item.id)
                OrderLine(newLineId(), item.id, item.description, item.unit, item.quantity, price)
            }
            plans[supplierId] = request to lines
        }
        val made = ArrayList<PurchaseOrder>()
        try {
            for ((supplierId, plan) in plans) {
                val (request, lines) = plan
                val order = PurchaseOrder(
                    tenantId = records.tenantId, projectId = awarded.projectId, packageId = awarded.id, number = records.purchaseOrders.nextNumber(),
                    supplierId = supplierId, kind = awarded.kind, lines = lines,
                    expectedOn = request.offer?.leadTimeDays?.let { stamp.today.plus(it, DateTimeUnit.DAY) },
                    issuedBy = stamp.who, issuedAt = stamp.now, updatedAt = stamp.now,
                )
                records.purchaseOrders.insert(order)
                made += order
            }
        } catch (e: Exception) {
            made.forEach { records.purchaseOrders.delete(it.id) }
            records.purchasePackages.replace(awarded, before.copy(updatedAt = stamp.now))
            throw e
        }
        val suppliers = records.suppliers.findByIds(plans.keys)
        records.events.packageAwarded(awarded, project, award.totalCents, made, suppliers.values.toList())
        made.forEach { order -> suppliers[order.supplierId]?.let { records.events.orderIssued(order, awarded, project, it) } }
        return Outcome.Done(awarded)
    }

    /** The bell for the company's admins: an award is waiting for them. Best effort, like the other bells. */
    private suspend fun askApprovers(pack: PurchasePackage, project: Project, totalCents: Long, by: String) {
        runCatching {
            records.notifications.notify(
                tenantId = records.tenantId,
                kind = NotificationKinds.PROCUREMENT_APPROVAL_NEEDED,
                audience = NotificationAudience.ADMINS,
                params = mapOf("number" to pack.number, "name" to pack.name, "project" to project.number, "totalCents" to totalCents.toString(), "by" to by),
                link = DashboardModules.PROJECTS,
                subject = SubjectRef.of(SubjectTypes.PURCHASE_PACKAGE, pack.id),
            )
        }
    }

    // ── Orders ───────────────────────────────────────────────────────────────────────────────────

    /** An order with what its events and views name: its package, project and supplier. */
    private class Held(val order: PurchaseOrder, val pack: PurchasePackage, val project: Project, val supplier: Supplier)

    private suspend fun held(id: ObjectId): Held? {
        val order = records.purchaseOrders.findById(id) ?: return null
        val pack = records.purchasePackages.findById(order.packageId) ?: return null
        val project = records.projects.findById(order.projectId) ?: return null
        val supplier = records.suppliers.findById(order.supplierId) ?: return null
        return Held(order, pack, project, supplier)
    }

    /** The stage, the day it is expected, the notes and the day it was put to use; only while the order is open. */
    suspend fun updateOrder(id: ObjectId, draft: OrderDraft, stamp: Stamp): Outcome<PurchaseOrder> {
        val h = held(id) ?: return Outcome.NotFound
        if (!h.order.isOpen) return conflict("order_not_open")
        val edit = orderFrom(draft, h.order).orElse { return it.refused() }
        if (edit.installedOn != null) {
            if (h.order.deliveries.isEmpty()) return invalid("not_delivered", "installedOn")
            if (edit.installedOn > stamp.today) return invalid("date_in_future", "installedOn")
        }
        val next = h.order.copy(stage = edit.stage, expectedOn = edit.expectedOn, notes = edit.notes, installedOn = edit.installedOn)
        if (next == h.order) return Outcome.Done(h.order)
        val stored = records.purchaseOrders.replace(h.order, next.copy(updatedAt = stamp.now)) ?: return conflict("conflict")
        records.events.orderUpdated(stored, h.pack, h.project, h.supplier)
        return Outcome.Done(stored)
    }

    /** Goods arrived, in whole or in part. A line can't receive more than is still to come. */
    suspend fun recordDelivery(id: ObjectId, draft: DeliveryDraft, stamp: Stamp): Outcome<PurchaseOrder> {
        val h = held(id) ?: return Outcome.NotFound
        if (!h.order.isOpen) return conflict("order_not_open")
        if (h.order.deliveries.size >= ProcurementLimits.DELIVERIES) return conflict("too_many_deliveries")
        val delivery = deliveryFrom(draft, h.order, stamp.who, stamp.now, stamp.today).orElse { return it.refused() }
        delivery.lines.firstOrNull { it.quantity > ProcurementRules.pending(h.order, it.lineId) + QUANTITY_SLACK }?.let { return conflict("over_delivery", it.lineId) }
        val next = h.order.copy(deliveries = h.order.deliveries + delivery, updatedAt = stamp.now)
        val stored = records.purchaseOrders.replace(h.order, next) ?: return conflict("conflict")
        records.events.deliveryRecorded(stored, h.pack, h.project, h.supplier)
        if (ProcurementRules.deliveryState(h.order) != DeliveryState.FULL && ProcurementRules.deliveryState(stored) == DeliveryState.FULL) {
            records.events.orderDelivered(stored, h.pack, h.project, h.supplier)
        }
        return Outcome.Done(stored)
    }

    /** A delivery entered by mistake; the day the goods were put to use goes too when no delivery is left. */
    suspend fun deleteDelivery(id: ObjectId, deliveryId: String, stamp: Stamp): Outcome<PurchaseOrder> {
        val h = held(id) ?: return Outcome.NotFound
        if (!h.order.isOpen) return conflict("order_not_open")
        if (h.order.deliveries.none { it.id == deliveryId }) return Outcome.NotFound
        val left = h.order.deliveries.filter { it.id != deliveryId }
        val next = h.order.copy(deliveries = left, installedOn = h.order.installedOn.takeIf { left.isNotEmpty() }, updatedAt = stamp.now)
        val stored = records.purchaseOrders.replace(h.order, next) ?: return conflict("conflict")
        records.events.orderUpdated(stored, h.pack, h.project, h.supplier)
        return Outcome.Done(stored)
    }

    /**
     * An invoice the supplier sent. The same number (whatever its capitals and spaces) of the same supplier can be
     * entered once: a second time is how a bill gets paid twice, so it is refused, naming the order that has it.
     */
    suspend fun addInvoice(id: ObjectId, draft: InvoiceDraft, stamp: Stamp): Outcome<PurchaseOrder> {
        val h = held(id) ?: return Outcome.NotFound
        if (h.order.status == OrderStatus.CANCELLED) return conflict("order_cancelled")
        if (h.order.invoices.size >= ProcurementLimits.INVOICES) return conflict("too_many_invoices")
        val invoice = invoiceFrom(draft, stamp.who, stamp.now).orElse { return it.refused() }
        records.purchaseOrders.withInvoice(h.order.supplierId, invoiceKey(invoice.number))?.let { return conflict("duplicate_invoice", it.number) }
        val next = h.order.copy(invoices = h.order.invoices + invoice, updatedAt = stamp.now)
        val stored = records.purchaseOrders.replace(h.order, next) ?: return conflict("conflict")
        records.events.invoiceAdded(stored, h.pack, h.project, h.supplier)
        return Outcome.Done(stored)
    }

    suspend fun deleteInvoice(id: ObjectId, invoiceId: String, stamp: Stamp): Outcome<PurchaseOrder> {
        val h = held(id) ?: return Outcome.NotFound
        if (h.order.status == OrderStatus.CANCELLED) return conflict("order_cancelled")
        if (h.order.invoices.none { it.id == invoiceId }) return Outcome.NotFound
        val next = h.order.copy(invoices = h.order.invoices.filter { it.id != invoiceId }, updatedAt = stamp.now)
        val stored = records.purchaseOrders.replace(h.order, next) ?: return conflict("conflict")
        records.events.orderUpdated(stored, h.pack, h.project, h.supplier)
        return Outcome.Done(stored)
    }

    /** Done with the order. Whatever has not arrived stays told in its figures; an order nothing arrived of is cancelled instead. */
    suspend fun close(id: ObjectId, stamp: Stamp): Outcome<PurchaseOrder> {
        val h = held(id) ?: return Outcome.NotFound
        if (!h.order.isOpen) return conflict("order_not_open")
        if (h.order.deliveries.isEmpty()) return conflict("nothing_delivered")
        val stored = records.purchaseOrders.replace(h.order, h.order.copy(status = OrderStatus.CLOSED, closedAt = stamp.now, updatedAt = stamp.now)) ?: return conflict("conflict")
        records.events.orderClosed(stored, h.pack, h.project, h.supplier)
        return Outcome.Done(stored)
    }

    suspend fun reopen(id: ObjectId, stamp: Stamp): Outcome<PurchaseOrder> {
        val h = held(id) ?: return Outcome.NotFound
        if (h.order.status != OrderStatus.CLOSED) return conflict("order_not_closed")
        val stored = records.purchaseOrders.replace(h.order, h.order.copy(status = OrderStatus.OPEN, closedAt = null, updatedAt = stamp.now)) ?: return conflict("conflict")
        records.events.orderUpdated(stored, h.pack, h.project, h.supplier)
        return Outcome.Done(stored)
    }

    /**
     * An order nothing has arrived of and nobody invoiced can be cancelled. When the package then has no order left that
     * counts, its award is withdrawn, so another supplier can be chosen from the offers already in.
     */
    suspend fun cancel(id: ObjectId, stamp: Stamp): Outcome<PurchaseOrder> {
        val h = held(id) ?: return Outcome.NotFound
        if (!h.order.isOpen) return conflict("order_not_open")
        if (h.order.deliveries.isNotEmpty() || h.order.invoices.isNotEmpty()) return conflict("order_in_use")
        val stored = records.purchaseOrders.replace(h.order, h.order.copy(status = OrderStatus.CANCELLED, cancelledAt = stamp.now, updatedAt = stamp.now)) ?: return conflict("conflict")
        if (records.purchaseOrders.forPackage(h.pack.id).none { it.status != OrderStatus.CANCELLED }) {
            records.purchasePackages.findById(h.pack.id)?.let { current -> records.purchasePackages.replace(current, current.copy(award = null, updatedAt = stamp.now)) }
        }
        records.events.orderCancelled(stored, h.pack, h.project, h.supplier)
        return Outcome.Done(stored)
    }

    // ── The company's rules ──────────────────────────────────────────────────────────────────────

    suspend fun settings(): ProcurementSettings = records.procurementSettings.get()

    /** The approval limit (zero takes it away) and whether an expired paper blocks an award; what is left out stays. */
    suspend fun updateSettings(draft: ProcurementSettingsDraft, stamp: Stamp): Outcome<ProcurementSettings> {
        val current = records.procurementSettings.get()
        val limit = when (val eur = draft.approvalLimitEur) {
            null -> current.approvalLimitCents
            else -> {
                if (!eur.isFinite() || eur < 0 || eur > ProcurementLimits.APPROVAL_LIMIT_EUR) return invalid("invalid_limit", "approvalLimitEur")
                eur.takeIf { it > 0 }?.let(::eurToCents)
            }
        }
        val next = current.copy(approvalLimitCents = limit, blockExpiredDocuments = draft.blockExpiredDocuments ?: current.blockExpiredDocuments)
        if (next.approvalLimitCents == current.approvalLimitCents && next.blockExpiredDocuments == current.blockExpiredDocuments) return Outcome.Done(current)
        val saved = next.copy(updatedAt = stamp.now, updatedBy = stamp.who)
        records.procurementSettings.save(saved)
        return Outcome.Done(saved)
    }

    private companion object {
        /** A delivery may be this much over what is left: quantities are typed, and a decimal needn't add up to the last digit. */
        const val QUANTITY_SLACK = 1e-6
    }
}
