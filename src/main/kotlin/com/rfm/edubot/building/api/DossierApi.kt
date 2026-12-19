package com.rfm.edubot.building.api

import com.rfm.edubot.building.BuildingRecords
import com.rfm.edubot.building.DossierCounts
import com.rfm.edubot.building.model.DossierItem
import kotlinx.serialization.Serializable
import org.bson.types.ObjectId

// The final dossier over HTTP. A paper's fields travel as a multipart form with its optional file (see the routes), so a
// request type is not needed here.

@Serializable
internal data class DossierCountsDto(val total: Int, val required: Int, val received: Int, val requiredReceived: Int, val missing: Int, val complete: Boolean)

@Serializable
internal data class DossierItemDto(
    val id: String,
    val projectId: String,
    val title: String,
    val category: String,
    val required: Boolean,
    val supplierId: String?,
    val supplierName: String?,
    val receivedOn: String?,
    val received: Boolean,
    val hasFile: Boolean,
    val fileName: String?,
    val fileType: String?,
    val fileBytes: Long?,
    val notes: String?,
    val createdBy: String,
    val createdAt: String,
    val updatedAt: String,
)

@Serializable
internal data class DossierDto(val items: List<DossierItemDto>, val counts: DossierCountsDto)

/** What `POST …/dossier/usual` did: how many of the usual papers it added, and the list as it is now. */
@Serializable
internal data class DossierAddedDto(val added: Int, val dossier: DossierDto)

private fun DossierCounts.dto() = DossierCountsDto(total, required, received, requiredReceived, missing, isComplete)

internal fun DossierItem.dto(supplierName: String?) = DossierItemDto(
    id = id.toHexString(),
    projectId = projectId.toHexString(),
    title = title,
    category = category.name,
    required = required,
    supplierId = supplierId?.toHexString(),
    supplierName = supplierName,
    receivedOn = receivedOn?.toString(),
    received = isReceived,
    hasFile = file != null,
    fileName = file?.name,
    fileType = file?.contentType,
    fileBytes = file?.bytes,
    notes = notes,
    createdBy = createdBy,
    createdAt = createdAt.toString(),
    updatedAt = updatedAt.toString(),
)

internal suspend fun BuildingRecords.dossierItemDtos(items: List<DossierItem>): List<DossierItemDto> {
    val names = suppliers.findByIds(items.mapNotNull { it.supplierId }).mapValues { it.value.name }
    return items.map { it.dto(it.supplierId?.let(names::get)) }
}

internal suspend fun BuildingRecords.dossierDto(projectId: ObjectId): DossierDto {
    val items = dossier.forProject(projectId)
    return DossierDto(dossierItemDtos(items), DossierCounts.of(items).dto())
}
