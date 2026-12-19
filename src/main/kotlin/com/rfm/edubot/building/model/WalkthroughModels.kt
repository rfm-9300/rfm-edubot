package com.rfm.edubot.building.model

import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import org.bson.types.ObjectId

/**
 * Whose list a walkthrough is. An [INTERNAL] one is the team's own: the site director walks the work and writes down
 * everything that is left, and it is never shown to the client. A [JOINT] one is the list agreed with the client on
 * a visit they made together, and the only kind the team can put on a page for the client to follow.
 */
enum class WalkthroughKind { INTERNAL, JOINT }

/**
 * A visit of a project's finished work to list what is left to fix, with the people who took part. The items of
 * the list are the project's issues (punch items) that name this walkthrough: they keep their own number, status
 * history, assignee and photos, so a supplier fixes one from the link they already have.
 *
 * Whether a walkthrough is finished is not stored: it is when it has items and every one of them is closed.
 */
data class Walkthrough(
    val id: ObjectId = ObjectId(),
    val tenantId: ObjectId,
    val projectId: ObjectId,
    /** Per company: `VS-001`. */
    val number: String,
    val kind: WalkthroughKind,
    val title: String,
    /** The company's day the visit took place. */
    val date: LocalDate,
    /** Who took part, as the team wrote it: names and roles, free text. */
    val participants: String? = null,
    val notes: String? = null,
    /** The address of the client's page for a joint list while the team shares it; changing it closes the old one. */
    val clientToken: String? = null,
    val sharedAt: Instant? = null,
    val sharedBy: String? = null,
    val createdBy: String,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    val isShared: Boolean get() = clientToken != null
}
