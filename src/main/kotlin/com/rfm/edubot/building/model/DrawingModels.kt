package com.rfm.edubot.building.model

import kotlinx.datetime.Instant
import org.bson.types.ObjectId

/** Whose drawing it is: the specialty that drew it. */
enum class DrawingDiscipline { ARCHITECTURE, STRUCTURE, MEP, SURVEY, OTHER }

/**
 * What a drawing's file is, read from its first bytes ([com.rfm.edubot.building.DrawingFiles]), never from its name.
 * The dashboard shows PDF, PNG, JPEG and DXF in two dimensions, IFC in two and three, and DXF in three when it has
 * heights; a DWG is kept and downloaded, not shown, because reading one needs a converter the platform doesn't have.
 * [inline] files open in the browser; the others download, as files no browser reads.
 */
enum class DrawingFormat(val extension: String, val contentType: String, val inline: Boolean) {
    PDF("pdf", "application/pdf", true),
    PNG("png", "image/png", true),
    JPEG("jpg", "image/jpeg", true),
    DXF("dxf", "application/octet-stream", false),
    DWG("dwg", "application/octet-stream", false),
    IFC("ifc", "application/octet-stream", false),
}

/** One revision of a drawing: the file as it was sent, under a label the team gives it (`0`, `A`, `B`…). */
data class DrawingRevision(
    val id: ObjectId = ObjectId(),
    val label: String,
    val format: DrawingFormat,
    val file: DocumentFile,
    val note: String? = null,
    val uploadedBy: String,
    val uploadedAt: Instant,
)

/**
 * A project's drawing (a plan, a section, a site survey, a model) and every revision of it, the first one sent and each
 * one after it, oldest first. The last one is the drawing as it stands; the others stay for the record.
 */
data class Drawing(
    val id: ObjectId = ObjectId(),
    val tenantId: ObjectId,
    val projectId: ObjectId,
    /** The drawing's number on the set, as the designer wrote it (`A-101`). */
    val code: String? = null,
    val title: String,
    val discipline: DrawingDiscipline = DrawingDiscipline.OTHER,
    val notes: String? = null,
    val revisions: List<DrawingRevision>,
    val createdBy: String,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    val current: DrawingRevision get() = revisions.last()
}
