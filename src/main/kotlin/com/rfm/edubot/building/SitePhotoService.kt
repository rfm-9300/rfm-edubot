package com.rfm.edubot.building

import com.rfm.edubot.building.model.CheckStatus
import com.rfm.edubot.building.model.SitePhoto
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.plus
import org.bson.types.ObjectId

/** A project's photos: uploaded from the gallery, a diary day or an issue, captioned, shared with the client or not. */
class SitePhotoService(private val records: BuildingRecords, private val store: PhotoStore) {
    /**
     * An upload as the browser sends it, already shrunk: [image] and its [thumb], both JPEG. [logId], [issueId],
     * [checkId] (with the point, [checkItemId]) and [phaseId] say what it is of; without [shared] a photo of an issue
     * or of a quality check stays inside the team. [name] is who took it, when it comes from a supplier's link.
     */
    class Upload(
        val image: ByteArray,
        val thumb: ByteArray,
        val logId: String? = null,
        val issueId: String? = null,
        val checkId: String? = null,
        val checkItemId: String? = null,
        val phaseId: String? = null,
        val caption: String? = null,
        val shared: Boolean? = null,
        val takenAt: String? = null,
        val name: String? = null,
    )

    suspend fun add(projectId: ObjectId, upload: Upload, companySlug: String, stamp: Stamp): Outcome<SitePhoto> {
        val project = records.projects.findById(projectId) ?: return Outcome.NotFound
        if (records.photos.count(project.id) >= SitePhotoRepository.MAX_PER_PROJECT) return conflict("too_many_photos")
        val log = upload.logId?.takeIf { it.isNotBlank() }?.let { raw ->
            objectIdOrNull(raw)?.let { records.logs.findById(it) }?.takeIf { it.projectId == project.id } ?: return invalid("log_not_found")
        }
        val issue = upload.issueId?.takeIf { it.isNotBlank() }?.let { raw ->
            objectIdOrNull(raw)?.let { records.issues.findById(it) }?.takeIf { it.projectId == project.id } ?: return invalid("issue_not_found")
        }
        val check = upload.checkId?.takeIf { it.isNotBlank() }?.let { raw ->
            objectIdOrNull(raw)?.let { records.qualityChecks.findById(it) }?.takeIf { it.projectId == project.id } ?: return invalid("check_not_found")
        }
        val checkItemId = upload.checkItemId?.takeIf { it.isNotBlank() }?.also { item ->
            if (check == null || check.items.none { it.id == item }) return invalid("check_item_not_found")
        }
        val phaseId = upload.phaseId?.takeIf { it.isNotBlank() }?.also { phase ->
            if (project.phases.none { it.id == phase }) return invalid("phase_not_found")
        }
        // A camera's clock may be off; a date more than a day ahead is ignored.
        val takenAt = upload.takenAt?.let { runCatching { Instant.parse(it.trim()) }.getOrNull() }
            ?.takeIf { it <= stamp.now.plus(1, DateTimeUnit.DAY, stamp.zone) }
        val id = ObjectId()
        val (fullPath, thumbPath) = store.write(companySlug, project.id, id, upload.image, upload.thumb)
        val photo = SitePhoto(
            id = id,
            tenantId = records.tenantId,
            projectId = project.id,
            logId = log?.id,
            issueId = issue?.id,
            checkId = check?.id,
            checkItemId = checkItemId,
            phaseId = phaseId,
            caption = upload.caption?.trim()?.take(BuildingLimits.CAPTION)?.ifEmpty { null },
            day = log?.day ?: takenAt?.let(stamp::day) ?: stamp.today,
            takenAt = takenAt,
            shared = upload.shared ?: (issue == null && check == null),
            path = fullPath,
            thumbPath = thumbPath,
            bytes = upload.image.size.toLong(),
            uploadedBy = stamp.who,
            createdAt = stamp.now,
        )
        records.photos.insert(photo)
        records.events.photoAdded(photo, project)
        return Outcome.Done(photo)
    }

    /** A blank caption clears it; null keeps either. */
    suspend fun edit(id: ObjectId, caption: String?, shared: Boolean?): SitePhoto? {
        val photo = records.photos.update(id, caption?.trim()?.take(BuildingLimits.CAPTION), shared) ?: return null
        records.projects.findById(photo.projectId)?.let { records.events.photoUpdated(photo, it) }
        return photo
    }

    /** A photo that is evidence for a signed-off check stays: taking it away would change what the signature stood on. */
    suspend fun delete(id: ObjectId): Outcome<SitePhoto> {
        val current = records.photos.findById(id) ?: return Outcome.NotFound
        val signed = current.checkId?.let { records.qualityChecks.findById(it) }?.status == CheckStatus.SIGNED_OFF
        if (signed) return conflict("check_signed_off")
        val photo = records.photos.delete(id)?.also(store::delete) ?: return Outcome.NotFound
        records.projects.findById(photo.projectId)?.let { records.events.photoDeleted(photo, it) }
        return Outcome.Done(photo)
    }

    fun bytes(photo: SitePhoto, thumb: Boolean): ByteArray? = store.read(photo, thumb)
}
