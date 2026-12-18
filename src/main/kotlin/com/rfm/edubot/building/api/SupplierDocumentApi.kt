package com.rfm.edubot.building.api

import com.rfm.edubot.building.BuildingRecords
import com.rfm.edubot.building.SupplierDocumentSummary
import com.rfm.edubot.building.model.SupplierDocument
import com.rfm.edubot.building.model.SupplierDocumentState
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import org.bson.types.ObjectId

// Supplier documents over HTTP. The fields travel as a multipart form beside the file, so the request type is the form
// the route reads (see `receiveDocumentForm`); an omitted field keeps what is stored and an empty one clears it.

@Serializable
internal data class SupplierDocumentDto(
    val id: String,
    val supplierId: String,
    val supplierNumber: String,
    val supplierName: String,
    val kind: String,
    val title: String,
    val reference: String?,
    val issuer: String?,
    val issuedOn: String?,
    /** The last valid day; null when the document doesn't expire. */
    val expiresOn: String?,
    /** NO_EXPIRY, VALID, EXPIRING (60 days or fewer to go) or EXPIRED. */
    val state: String,
    /** Days to the last valid day: 0 on it, negative once it has ended; null when it doesn't expire. */
    val daysLeft: Int?,
    val notes: String?,
    val hasFile: Boolean,
    val fileName: String?,
    val fileType: String?,
    val fileBytes: Long?,
    val createdBy: String,
    val createdAt: String,
    val updatedAt: String,
)

/** A supplier's documents, those that end first on top, and how many are in each state worth acting on. */
@Serializable
internal data class SupplierDocumentListDto(val documents: List<SupplierDocumentDto>, val total: Int, val expiring: Int, val expired: Int)

/** What one supplier's documents add up to: the suppliers' list shows it as a pill. */
@Serializable
internal data class SupplierDocumentSummaryDto(val supplierId: String, val total: Int, val expired: Int, val expiring: Int, val nextExpiry: String?)

internal suspend fun BuildingRecords.supplierDocumentDtos(list: List<SupplierDocument>, today: LocalDate): List<SupplierDocumentDto> {
    if (list.isEmpty()) return emptyList()
    val suppliersById = suppliers.findByIds(list.map { it.supplierId })
    return list.map { document ->
        val supplier = suppliersById[document.supplierId]
        SupplierDocumentDto(
            id = document.id.toHexString(),
            supplierId = document.supplierId.toHexString(),
            supplierNumber = supplier?.number.orEmpty(),
            supplierName = supplier?.name.orEmpty(),
            kind = document.kind.name,
            title = document.title,
            reference = document.reference,
            issuer = document.issuer,
            issuedOn = document.issuedOn?.toString(),
            expiresOn = document.expiresOn?.toString(),
            state = document.state(today).name,
            daysLeft = document.daysLeft(today),
            notes = document.notes,
            hasFile = document.file != null,
            fileName = document.file?.name,
            fileType = document.file?.contentType,
            fileBytes = document.file?.bytes,
            createdBy = document.createdBy,
            createdAt = document.createdAt.toString(),
            updatedAt = document.updatedAt.toString(),
        )
    }
}

internal suspend fun BuildingRecords.supplierDocumentList(supplierId: ObjectId, today: LocalDate): SupplierDocumentListDto {
    val documents = supplierDocuments.forSupplier(supplierId)
    val dtos = supplierDocumentDtos(documents, today)
    return SupplierDocumentListDto(
        dtos, total = dtos.size,
        expiring = dtos.count { it.state == SupplierDocumentState.EXPIRING.name },
        expired = dtos.count { it.state == SupplierDocumentState.EXPIRED.name },
    )
}

internal fun Map<ObjectId, SupplierDocumentSummary>.dtos(): List<SupplierDocumentSummaryDto> =
    map { (supplierId, s) -> SupplierDocumentSummaryDto(supplierId.toHexString(), s.total, s.expired, s.expiring, s.nextExpiry?.toString()) }
        .sortedBy { it.supplierId }
