package com.rfm.edubot.building

import com.mongodb.client.model.Accumulators
import com.mongodb.MongoWriteException
import com.mongodb.ErrorCategory
import com.mongodb.client.model.Aggregates
import com.mongodb.client.model.CountOptions
import com.mongodb.client.model.Filters
import com.mongodb.client.model.ReplaceOptions
import com.mongodb.client.model.Updates
import com.rfm.edubot.building.model.AwardChoice
import com.rfm.edubot.building.model.AwardRejection
import com.rfm.edubot.building.model.AwardStatus
import com.rfm.edubot.building.model.DeadlineAlert
import com.rfm.edubot.building.model.Delivery
import com.rfm.edubot.building.model.DeliveryLine
import com.rfm.edubot.building.model.LinkProof
import com.rfm.edubot.building.model.Offer
import com.rfm.edubot.building.model.OfferLine
import com.rfm.edubot.building.model.OfferVia
import com.rfm.edubot.building.model.OrderInvoice
import com.rfm.edubot.building.model.OrderLine
import com.rfm.edubot.building.model.OrderStage
import com.rfm.edubot.building.model.OrderStatus
import com.rfm.edubot.building.model.PackageAward
import com.rfm.edubot.building.model.PackageItem
import com.rfm.edubot.building.model.PackageKind
import com.rfm.edubot.building.model.PriceRequest
import com.rfm.edubot.building.model.ProcurementSettings
import com.rfm.edubot.building.model.PurchaseOrder
import com.rfm.edubot.building.model.PurchasePackage
import com.rfm.edubot.building.model.RequestStatus
import com.rfm.edubot.crm.SequenceRepository
import com.rfm.edubot.crm.getDoubleValue
import com.rfm.edubot.crm.getInstant
import com.rfm.edubot.crm.getLongValue
import com.rfm.edubot.crm.toDate
import com.rfm.edubot.crm.toInstantValue
import com.rfm.edubot.persistence.MongoModule
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import org.bson.Document
import org.bson.conversions.Bson
import org.bson.types.ObjectId

/** The packages a company's projects buy by, numbered per company (`PC-001`). */
class PurchasePackageRepository(mongo: MongoModule, private val tenantId: ObjectId) {
    private val collection = mongo.database.getCollection<Document>(COLLECTION)
    private val sequences = SequenceRepository(mongo, tenantId)

    suspend fun nextNumber(): String = "PC-${sequences.next("purchase_package_number").toString().padStart(3, '0')}"

    /** Oldest first: the order the company wrote them in. */
    suspend fun forProject(projectId: ObjectId): List<PurchasePackage> =
        collection.find(scoped(Filters.eq("projectId", projectId))).sort(Document("createdAt", 1)).limit(MAX_LIST).toList().map { it.toPackage() }

    suspend fun findById(id: ObjectId): PurchasePackage? = collection.find(scoped(Filters.eq("_id", id))).firstOrNull()?.toPackage()

    suspend fun byIds(ids: Collection<ObjectId>): Map<ObjectId, PurchasePackage> {
        if (ids.isEmpty()) return emptyMap()
        return collection.find(scoped(Filters.`in`("_id", ids.distinct()))).toList().map { it.toPackage() }.associateBy { it.id }
    }

    suspend fun count(projectId: ObjectId): Long = collection.countDocuments(scoped(Filters.eq("projectId", projectId)))

    /** How many packages of each of [projectIds] still wait for an award; a project with none is left out. */
    suspend fun openCounts(projectIds: Collection<ObjectId>): Map<ObjectId, Int> {
        if (projectIds.isEmpty()) return emptyMap()
        val match = scoped(Filters.and(Filters.`in`("projectId", projectIds.distinct()), Filters.eq("award", null)))
        return collection.aggregate(listOf(Aggregates.match(match), Aggregates.group("\$projectId", Accumulators.sum("n", 1)))).toList()
            .associate { it.get("_id", ObjectId::class.java) to (it.get("n") as Number).toInt() }
    }

    /** The packages of [projectIds] that supply a plan activity and have no approved award: what the deadline watch looks at. */
    suspend fun awaitingAward(projectIds: Collection<ObjectId>): List<PurchasePackage> {
        if (projectIds.isEmpty()) return emptyList()
        val filter = Filters.and(
            Filters.`in`("projectId", projectIds.distinct()), Filters.ne("activityId", null), Filters.ne("award.status", AwardStatus.APPROVED.name),
        )
        return collection.find(scoped(filter)).toList().map { it.toPackage() }
    }

    /**
     * Records that the watch told the team about [pack]'s award deadline up to [level] for [key], only while it still
     * supplies the same activity, has no approved award and was not told that far for that day, so an edit made meanwhile
     * is not overwritten and two looks at once tell it once. It leaves `updatedAt` alone: a person editing the package
     * must not be refused because a watch ran. Whether it was written.
     */
    suspend fun markDeadline(pack: PurchasePackage, key: String, level: Int): Boolean {
        val activityId = pack.activityId ?: return false
        val guard = Filters.and(
            Filters.eq("_id", pack.id), Filters.eq("activityId", activityId), Filters.ne("award.status", AwardStatus.APPROVED.name),
            Filters.or(Filters.ne("deadlineAlert.key", key), Filters.lt("deadlineAlert.level", level)),
        )
        return collection.updateOne(scoped(guard), Updates.set("deadlineAlert", Document("key", key).append("level", level))).modifiedCount > 0
    }

    suspend fun insert(pack: PurchasePackage) {
        collection.insertOne(pack.toDocument())
    }

    /** Stores [next] only while the stored package is still the one [expected] was read from. */
    suspend fun replace(expected: PurchasePackage, next: PurchasePackage): PurchasePackage? {
        val guard = Filters.and(Filters.eq("_id", expected.id), Filters.eq("updatedAt", expected.updatedAt.toDate()))
        return next.takeIf { collection.replaceOne(scoped(guard), next.toDocument()).matchedCount > 0 }
    }

    suspend fun delete(id: ObjectId): Boolean = collection.deleteOne(scoped(Filters.eq("_id", id))).deletedCount > 0

    suspend fun deleteForProject(projectId: ObjectId) {
        collection.deleteMany(scoped(Filters.eq("projectId", projectId)))
    }

    private fun scoped(filter: Bson): Bson = Filters.and(Filters.eq("tenantId", tenantId), filter)

    companion object {
        const val COLLECTION = "building.purchase_packages"
        const val MAX_LIST = 1000
    }
}

/** The suppliers asked for a price on a package, one request each, with what they answered. */
class PriceRequestRepository(mongo: MongoModule, private val tenantId: ObjectId) {
    private val collection = mongo.database.getCollection<Document>(COLLECTION)

    suspend fun forPackage(packageId: ObjectId): List<PriceRequest> =
        collection.find(scoped(Filters.eq("packageId", packageId))).sort(Document("sentAt", 1)).limit(MAX_LIST).toList().map { it.toRequest() }

    suspend fun forPackages(packageIds: Collection<ObjectId>): List<PriceRequest> {
        if (packageIds.isEmpty()) return emptyList()
        return collection.find(scoped(Filters.`in`("packageId", packageIds.distinct()))).sort(Document("sentAt", 1)).toList().map { it.toRequest() }
    }

    suspend fun findById(id: ObjectId): PriceRequest? = collection.find(scoped(Filters.eq("_id", id))).firstOrNull()?.toRequest()

    /** What a supplier was asked, the latest first: the list their own page shows (`(company, supplier)` is indexed). */
    suspend fun forSupplier(supplierId: ObjectId): List<PriceRequest> =
        collection.find(scoped(Filters.eq("supplierId", supplierId))).sort(Document("sentAt", -1)).limit(MAX_LIST).toList().map { it.toRequest() }

    suspend fun byIds(ids: Collection<ObjectId>): Map<ObjectId, PriceRequest> {
        if (ids.isEmpty()) return emptyMap()
        return collection.find(scoped(Filters.`in`("_id", ids.distinct()))).toList().map { it.toRequest() }.associateBy { it.id }
    }

    suspend fun count(packageId: ObjectId): Long = collection.countDocuments(scoped(Filters.eq("packageId", packageId)))

    suspend fun existsForSupplier(supplierId: ObjectId): Boolean = collection.countDocuments(scoped(Filters.eq("supplierId", supplierId)), CountOptions().limit(1)) > 0

    /** The unique index on (company, package, supplier) is what keeps two people from asking the same supplier twice. */
    suspend fun insert(request: PriceRequest): Boolean = try {
        collection.insertOne(request.toDocument())
        true
    } catch (e: MongoWriteException) {
        if (e.error.category != ErrorCategory.DUPLICATE_KEY) throw e
        false
    }

    /** Stores [next] only while the stored request is still the one [expected] was read from. */
    suspend fun replace(expected: PriceRequest, next: PriceRequest): PriceRequest? {
        val guard = Filters.and(Filters.eq("_id", expected.id), Filters.eq("updatedAt", expected.updatedAt.toDate()))
        return next.takeIf { collection.replaceOne(scoped(guard), next.toDocument()).matchedCount > 0 }
    }

    suspend fun delete(id: ObjectId): Boolean = collection.deleteOne(scoped(Filters.eq("_id", id))).deletedCount > 0

    suspend fun deleteForPackage(packageId: ObjectId) {
        collection.deleteMany(scoped(Filters.eq("packageId", packageId)))
    }

    suspend fun deleteForProject(projectId: ObjectId) {
        collection.deleteMany(scoped(Filters.eq("projectId", projectId)))
    }

    private fun scoped(filter: Bson): Bson = Filters.and(Filters.eq("tenantId", tenantId), filter)

    companion object {
        const val COLLECTION = "building.price_requests"
        const val MAX_LIST = 5000
    }
}

/** The orders a company placed, numbered per company (`EC-001`). */
class PurchaseOrderRepository(mongo: MongoModule, private val tenantId: ObjectId) {
    private val collection = mongo.database.getCollection<Document>(COLLECTION)
    private val sequences = SequenceRepository(mongo, tenantId)

    suspend fun nextNumber(): String = "EC-${sequences.next("purchase_order_number").toString().padStart(3, '0')}"

    /** Newest first. */
    suspend fun forProject(projectId: ObjectId): List<PurchaseOrder> =
        collection.find(scoped(Filters.eq("projectId", projectId))).sort(Document("issuedAt", -1)).limit(MAX_LIST).toList().map { it.toOrder() }

    suspend fun forPackage(packageId: ObjectId): List<PurchaseOrder> =
        collection.find(scoped(Filters.eq("packageId", packageId))).sort(Document("issuedAt", 1)).toList().map { it.toOrder() }

    suspend fun findById(id: ObjectId): PurchaseOrder? = collection.find(scoped(Filters.eq("_id", id))).firstOrNull()?.toOrder()

    suspend fun byIds(ids: Collection<ObjectId>): Map<ObjectId, PurchaseOrder> {
        if (ids.isEmpty()) return emptyMap()
        return collection.find(scoped(Filters.`in`("_id", ids.distinct()))).toList().map { it.toOrder() }.associateBy { it.id }
    }

    suspend fun existsForSupplier(supplierId: ObjectId): Boolean = collection.countDocuments(scoped(Filters.eq("supplierId", supplierId)), CountOptions().limit(1)) > 0

    /** The order of [supplierId] that already holds an invoice with this [key], if any: the same invoice twice is how a bill gets paid twice. */
    suspend fun withInvoice(supplierId: ObjectId, key: String): PurchaseOrder? =
        collection.find(scoped(Filters.and(Filters.eq("supplierId", supplierId), Filters.eq("invoices.key", key)))).firstOrNull()?.toOrder()

    /** How many orders each of [projectIds] has that are neither closed nor cancelled; a project with none is left out. */
    suspend fun openCounts(projectIds: Collection<ObjectId>): Map<ObjectId, Int> {
        if (projectIds.isEmpty()) return emptyMap()
        val match = scoped(Filters.and(Filters.`in`("projectId", projectIds.distinct()), Filters.eq("status", OrderStatus.OPEN.name)))
        return collection.aggregate(listOf(Aggregates.match(match), Aggregates.group("\$projectId", Accumulators.sum("n", 1)))).toList()
            .associate { it.get("_id", ObjectId::class.java) to (it.get("n") as Number).toInt() }
    }

    /** The open orders of [projectIds] that were expected before [today]: the hourly watch's candidates, which it narrows by what arrived. */
    suspend fun expectedBefore(projectIds: Collection<ObjectId>, today: LocalDate): List<PurchaseOrder> {
        if (projectIds.isEmpty()) return emptyList()
        val filter = Filters.and(
            Filters.`in`("projectId", projectIds.distinct()), Filters.eq("status", OrderStatus.OPEN.name), Filters.lt("expectedOn", today.toString()),
        )
        return collection.find(scoped(filter)).toList().map { it.toOrder() }
    }

    /**
     * Records that the watch told the team [order] is late for its expected day, only if it is still open, still expected
     * that day and not told for it yet, so an edit made meanwhile (a new day, closed) is not overwritten and two looks at
     * once tell it once. It leaves `updatedAt` alone: a person editing the order must not be refused because a watch ran.
     * Whether it was written.
     */
    suspend fun markLate(order: PurchaseOrder): Boolean {
        val day = order.expectedOn?.toString() ?: return false
        val guard = Filters.and(
            Filters.eq("_id", order.id), Filters.eq("status", OrderStatus.OPEN.name), Filters.eq("expectedOn", day), Filters.ne("lateAlertedFor", day),
        )
        return collection.updateOne(scoped(guard), Updates.set("lateAlertedFor", day)).modifiedCount > 0
    }

    suspend fun insert(order: PurchaseOrder) {
        collection.insertOne(order.toDocument())
    }

    /** Stores [next] only while the stored order is still the one [expected] was read from. */
    suspend fun replace(expected: PurchaseOrder, next: PurchaseOrder): PurchaseOrder? {
        val guard = Filters.and(Filters.eq("_id", expected.id), Filters.eq("updatedAt", expected.updatedAt.toDate()))
        return next.takeIf { collection.replaceOne(scoped(guard), next.toDocument()).matchedCount > 0 }
    }

    /** Takes back an order that was just inserted, when what was to go with it could not be stored. */
    suspend fun delete(id: ObjectId): Boolean = collection.deleteOne(scoped(Filters.eq("_id", id))).deletedCount > 0

    /** Whether the project has an order that was not cancelled: orders are what the company owes and was invoiced. */
    suspend fun hasLive(projectId: ObjectId): Boolean =
        collection.countDocuments(scoped(Filters.and(Filters.eq("projectId", projectId), Filters.ne("status", OrderStatus.CANCELLED.name))), CountOptions().limit(1)) > 0

    suspend fun deleteForProject(projectId: ObjectId) {
        collection.deleteMany(scoped(Filters.eq("projectId", projectId)))
    }

    private fun scoped(filter: Bson): Bson = Filters.and(Filters.eq("tenantId", tenantId), filter)

    companion object {
        const val COLLECTION = "building.purchase_orders"
        const val MAX_LIST = 2000
    }
}

/** A company's rules for buying; a company that never set any has none. */
class ProcurementSettingsRepository(mongo: MongoModule, private val tenantId: ObjectId) {
    private val collection = mongo.database.getCollection<Document>(COLLECTION)

    suspend fun get(): ProcurementSettings =
        collection.find(Filters.eq("tenantId", tenantId)).firstOrNull()?.let { doc ->
            ProcurementSettings(
                tenantId = tenantId,
                approvalLimitCents = (doc.get("approvalLimitCents") as? Number)?.toLong(),
                blockExpiredDocuments = doc.getBoolean("blockExpiredDocuments") ?: false,
                updatedAt = doc.getDate("updatedAt")?.toInstantValue(),
                updatedBy = doc.getString("updatedBy"),
            )
        } ?: ProcurementSettings(tenantId)

    suspend fun save(settings: ProcurementSettings) {
        val doc = Document("tenantId", tenantId)
            .append("approvalLimitCents", settings.approvalLimitCents)
            .append("blockExpiredDocuments", settings.blockExpiredDocuments)
            .append("updatedAt", settings.updatedAt?.toDate())
            .append("updatedBy", settings.updatedBy)
        collection.replaceOne(Filters.eq("tenantId", tenantId), doc, ReplaceOptions().upsert(true))
    }

    companion object {
        const val COLLECTION = "building.procurement_settings"
    }
}

// ── Documents ────────────────────────────────────────────────────────────────────────────────────

private fun Document.day(field: String): LocalDate? = getString(field)?.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

private fun Document.docs(field: String): List<Document> = getList(field, Document::class.java).orEmpty()

private fun Document.objectId(field: String): ObjectId? = get(field, ObjectId::class.java)

private fun Document.long(field: String): Long? = (get(field) as? Number)?.toLong()

private fun Document.instantOrNull(field: String): Instant? = getDate(field)?.toInstantValue()

private inline fun <reified E : Enum<E>> enumOr(value: String?, default: E): E =
    value?.let { raw -> enumValues<E>().firstOrNull { it.name == raw } } ?: default

private fun LinkProof.toDocument(): Document = Document("ip", ip).append("userAgent", userAgent)

private fun Document.proof(field: String): LinkProof? = get(field, Document::class.java)?.let { LinkProof(it.getString("ip"), it.getString("userAgent")) }

private fun PurchasePackage.toDocument(): Document = Document("_id", id)
    .append("tenantId", tenantId)
    .append("projectId", projectId)
    .append("number", number)
    .append("name", name)
    .append("kind", kind.name)
    .append("needBy", needBy?.toString())
    .append("notes", notes)
    .append(
        "items",
        items.map {
            Document("id", it.id).append("description", it.description).append("unit", it.unit).append("quantity", it.quantity)
                .append("budgetUnitCents", it.budgetUnitCents).append("contractLineId", it.contractLineId)
        },
    )
    .append(
        "award",
        award?.let { a ->
            Document("status", a.status.name)
                .append("choices", a.choices.map { Document("itemId", it.itemId).append("requestId", it.requestId) })
                .append("totalCents", a.totalCents)
                .append("proposedBy", a.proposedBy)
                .append("proposedAt", a.proposedAt.toDate())
                .append("note", a.note)
                .append("acknowledged", a.acknowledged)
                .append("decidedBy", a.decidedBy)
                .append("decidedAt", a.decidedAt?.toDate())
        },
    )
    .append(
        "rejection",
        rejection?.let { r ->
            Document("by", r.by).append("at", r.at.toDate()).append("reason", r.reason).append("proposedBy", r.proposedBy).append("totalCents", r.totalCents)
        },
    )
    .append("activityId", activityId)
    .append("deadlineAlert", deadlineAlert?.let { Document("key", it.key).append("level", it.level) })
    .append("createdBy", createdBy)
    .append("createdAt", createdAt.toDate())
    .append("updatedAt", updatedAt.toDate())

private fun Document.toPackage() = PurchasePackage(
    id = getObjectId("_id"),
    tenantId = getObjectId("tenantId"),
    projectId = getObjectId("projectId"),
    number = getString("number").orEmpty(),
    name = getString("name").orEmpty(),
    kind = enumOr(getString("kind"), PackageKind.PURCHASE),
    needBy = day("needBy"),
    notes = getString("notes"),
    items = docs("items").map {
        PackageItem(
            id = it.getString("id").orEmpty(),
            description = it.getString("description").orEmpty(),
            unit = it.getString("unit").orEmpty(),
            quantity = it.getDoubleValue("quantity"),
            budgetUnitCents = it.long("budgetUnitCents"),
            contractLineId = it.getString("contractLineId"),
        )
    },
    award = get("award", Document::class.java)?.let { a ->
        PackageAward(
            status = enumOr(a.getString("status"), AwardStatus.PROPOSED),
            choices = a.docs("choices").map { AwardChoice(it.getString("itemId").orEmpty(), it.getObjectId("requestId")) },
            totalCents = a.getLongValue("totalCents"),
            proposedBy = a.getString("proposedBy").orEmpty(),
            proposedAt = a.getInstant("proposedAt"),
            note = a.getString("note"),
            acknowledged = a.getList("acknowledged", ObjectId::class.java).orEmpty(),
            decidedBy = a.getString("decidedBy"),
            decidedAt = a.instantOrNull("decidedAt"),
        )
    },
    rejection = get("rejection", Document::class.java)?.let { r ->
        AwardRejection(
            by = r.getString("by").orEmpty(),
            at = r.getInstant("at"),
            reason = r.getString("reason"),
            proposedBy = r.getString("proposedBy").orEmpty(),
            totalCents = r.getLongValue("totalCents"),
        )
    },
    activityId = getString("activityId"),
    deadlineAlert = get("deadlineAlert", Document::class.java)?.let { DeadlineAlert(it.getString("key").orEmpty(), (it.get("level") as? Number)?.toInt() ?: 0) },
    createdBy = getString("createdBy").orEmpty(),
    createdAt = getInstant("createdAt"),
    updatedAt = getInstant("updatedAt"),
)

private fun PriceRequest.toDocument(): Document = Document("_id", id)
    .append("tenantId", tenantId)
    .append("projectId", projectId)
    .append("packageId", packageId)
    .append("supplierId", supplierId)
    .append("status", status.name)
    .append("replyBy", replyBy?.toString())
    .append(
        "offer",
        offer?.let { o ->
            Document("lines", o.lines.map { Document("itemId", it.itemId).append("unitPriceCents", it.unitPriceCents) })
                .append("leadTimeDays", o.leadTimeDays)
                .append("validUntil", o.validUntil?.toString())
                .append("exclusions", o.exclusions)
                .append("notes", o.notes)
                .append("receivedAt", o.receivedAt.toDate())
                .append("receivedBy", o.receivedBy)
                .append("via", o.via.name)
                .append("proof", o.proof?.toDocument())
        },
    )
    .append("declinedNote", declinedNote)
    .append("declinedBy", declinedBy)
    .append("declinedVia", declinedVia.name)
    .append("declinedProof", declinedProof?.toDocument())
    .append("sentBy", sentBy)
    .append("sentAt", sentAt.toDate())
    .append("updatedAt", updatedAt.toDate())

private fun Document.toRequest() = PriceRequest(
    id = getObjectId("_id"),
    tenantId = getObjectId("tenantId"),
    projectId = getObjectId("projectId"),
    packageId = getObjectId("packageId"),
    supplierId = getObjectId("supplierId"),
    status = enumOr(getString("status"), RequestStatus.SENT),
    replyBy = day("replyBy"),
    offer = get("offer", Document::class.java)?.let { o ->
        Offer(
            lines = o.docs("lines").map { OfferLine(it.getString("itemId").orEmpty(), it.getLongValue("unitPriceCents")) },
            leadTimeDays = (o.get("leadTimeDays") as? Number)?.toInt(),
            validUntil = o.day("validUntil"),
            exclusions = o.getString("exclusions"),
            notes = o.getString("notes"),
            receivedAt = o.getInstant("receivedAt"),
            receivedBy = o.getString("receivedBy").orEmpty(),
            via = enumOr(o.getString("via"), OfferVia.TEAM),
            proof = o.proof("proof"),
        )
    },
    declinedNote = getString("declinedNote"),
    declinedBy = getString("declinedBy"),
    declinedVia = enumOr(getString("declinedVia"), OfferVia.TEAM),
    declinedProof = proof("declinedProof"),
    sentBy = getString("sentBy").orEmpty(),
    sentAt = getInstant("sentAt"),
    updatedAt = getInstant("updatedAt"),
)

/** The key an invoice number is looked up by: the same number written with other capitals or spaces is the same invoice. */
internal fun invoiceKey(number: String): String = number.trim().lowercase().replace(Regex("\\s+"), " ")

private fun PurchaseOrder.toDocument(): Document = Document("_id", id)
    .append("tenantId", tenantId)
    .append("projectId", projectId)
    .append("packageId", packageId)
    .append("number", number)
    .append("supplierId", supplierId)
    .append("kind", kind.name)
    .append(
        "lines",
        lines.map {
            Document("id", it.id).append("itemId", it.itemId).append("description", it.description).append("unit", it.unit)
                .append("quantity", it.quantity).append("unitPriceCents", it.unitPriceCents)
        },
    )
    .append("notes", notes)
    .append("expectedOn", expectedOn?.toString())
    .append("stage", stage.name)
    .append("status", status.name)
    .append("installedOn", installedOn?.toString())
    .append(
        "deliveries",
        deliveries.map { d ->
            Document("id", d.id).append("date", d.date.toString()).append("reference", d.reference)
                .append("lines", d.lines.map { Document("lineId", it.lineId).append("quantity", it.quantity) })
                .append("notes", d.notes).append("by", d.by).append("at", d.at.toDate())
        },
    )
    .append(
        "invoices",
        invoices.map {
            Document("id", it.id).append("number", it.number).append("key", invoiceKey(it.number)).append("date", it.date.toString())
                .append("amountCents", it.amountCents).append("notes", it.notes).append("by", it.by).append("at", it.at.toDate())
        },
    )
    .append("lateAlertedFor", lateAlertedFor?.toString())
    .append("issuedBy", issuedBy)
    .append("issuedAt", issuedAt.toDate())
    .append("closedAt", closedAt?.toDate())
    .append("cancelledAt", cancelledAt?.toDate())
    .append("updatedAt", updatedAt.toDate())

private fun Document.toOrder() = PurchaseOrder(
    id = getObjectId("_id"),
    tenantId = getObjectId("tenantId"),
    projectId = getObjectId("projectId"),
    packageId = getObjectId("packageId"),
    number = getString("number").orEmpty(),
    supplierId = getObjectId("supplierId"),
    kind = enumOr(getString("kind"), PackageKind.PURCHASE),
    lines = docs("lines").map {
        OrderLine(
            id = it.getString("id").orEmpty(),
            itemId = it.getString("itemId").orEmpty(),
            description = it.getString("description").orEmpty(),
            unit = it.getString("unit").orEmpty(),
            quantity = it.getDoubleValue("quantity"),
            unitPriceCents = it.getLongValue("unitPriceCents"),
        )
    },
    notes = getString("notes"),
    expectedOn = day("expectedOn"),
    stage = enumOr(getString("stage"), OrderStage.ORDERED),
    status = enumOr(getString("status"), OrderStatus.OPEN),
    installedOn = day("installedOn"),
    deliveries = docs("deliveries").map { d ->
        Delivery(
            id = d.getString("id").orEmpty(),
            date = d.day("date") ?: LocalDate.parse("1970-01-01"),
            reference = d.getString("reference"),
            lines = d.docs("lines").map { DeliveryLine(it.getString("lineId").orEmpty(), it.getDoubleValue("quantity")) },
            notes = d.getString("notes"),
            by = d.getString("by").orEmpty(),
            at = d.getInstant("at"),
        )
    },
    invoices = docs("invoices").map {
        OrderInvoice(
            id = it.getString("id").orEmpty(),
            number = it.getString("number").orEmpty(),
            date = it.day("date") ?: LocalDate.parse("1970-01-01"),
            amountCents = it.getLongValue("amountCents"),
            notes = it.getString("notes"),
            by = it.getString("by").orEmpty(),
            at = it.getInstant("at"),
        )
    },
    lateAlertedFor = day("lateAlertedFor"),
    issuedBy = getString("issuedBy").orEmpty(),
    issuedAt = getInstant("issuedAt"),
    closedAt = instantOrNull("closedAt"),
    cancelledAt = instantOrNull("cancelledAt"),
    updatedAt = getInstant("updatedAt"),
)
