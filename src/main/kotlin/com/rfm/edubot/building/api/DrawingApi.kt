package com.rfm.edubot.building.api

import com.rfm.edubot.building.DrawingDraft
import com.rfm.edubot.building.DrawingStore
import com.rfm.edubot.building.model.Drawing
import com.rfm.edubot.building.model.DrawingRevision
import kotlinx.serialization.Serializable

// A project's drawings over HTTP. A new drawing and a new revision travel as a multipart form with their file (see the
// routes); editing a drawing's own fields is JSON.

/** The edit of a drawing's own fields: null keeps a field, blank clears the number and the notes. */
@Serializable
internal data class DrawingRequest(
    val code: String? = null,
    val title: String? = null,
    val discipline: String? = null,
    val notes: String? = null,
) {
    fun toDraft() = DrawingDraft(code, title, discipline, notes)
}

@Serializable
internal data class DrawingRevisionDto(
    val id: String,
    val label: String,
    val format: String,
    val fileName: String,
    val fileBytes: Long,
    val note: String?,
    val uploadedBy: String,
    val uploadedAt: String,
)

@Serializable
internal data class DrawingDto(
    val id: String,
    val projectId: String,
    val code: String?,
    val title: String,
    val discipline: String,
    val notes: String?,
    /** The revision that stands: the last one sent. */
    val current: DrawingRevisionDto,
    /** Every revision, newest first. */
    val revisions: List<DrawingRevisionDto>,
    val createdBy: String,
    val createdAt: String,
    val updatedAt: String,
)

/** A project's drawings, and what one file may weigh, so the page can say so before sending it. */
@Serializable
internal data class DrawingsDto(val items: List<DrawingDto>, val maxBytes: Long)

private fun DrawingRevision.dto() = DrawingRevisionDto(
    id = id.toHexString(),
    label = label,
    format = format.name,
    fileName = file.name,
    fileBytes = file.bytes,
    note = note,
    uploadedBy = uploadedBy,
    uploadedAt = uploadedAt.toString(),
)

internal fun Drawing.dto() = DrawingDto(
    id = id.toHexString(),
    projectId = projectId.toHexString(),
    code = code,
    title = title,
    discipline = discipline.name,
    notes = notes,
    current = current.dto(),
    revisions = revisions.asReversed().map { it.dto() },
    createdBy = createdBy,
    createdAt = createdAt.toString(),
    updatedAt = updatedAt.toString(),
)

internal fun drawingsDto(drawings: List<Drawing>) = DrawingsDto(drawings.map { it.dto() }, DrawingStore.MAX_BYTES)
