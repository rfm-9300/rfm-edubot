package com.rfm.edubot.building.model

import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import org.bson.types.ObjectId

/** What a supplier's paper is for; the dashboard names each in the company's language. */
enum class SupplierDocumentKind { INSURANCE, LICENCE, CERTIFICATE, TAX_CLEARANCE, SOCIAL_SECURITY_CLEARANCE, SAFETY, CONTRACT, OTHER }

/** Where a document stands against its expiry day. */
enum class SupplierDocumentState {
    /** Nothing says when it ends: a contract, a licence for life. */
    NO_EXPIRY,
    VALID,

    /** Inside the first alert window: [ExpiryAlerts.STEPS] days or fewer to go, today's last day included. */
    EXPIRING,
    EXPIRED,
}

/** The file behind a document, on the PDF volume: the name it was uploaded under and what it is. */
data class DocumentFile(val path: String, val name: String, val contentType: String, val bytes: Long)

/**
 * A paper a supplier gave the company (an insurance, a licence, a certificate) and the day it stops being valid. It is
 * valid through [expiresOn]; the day after, it has expired. [alerted] says how far the watch has told the team,
 * so each line it crosses is said once (see [ExpiryAlerts]).
 */
data class SupplierDocument(
    val id: ObjectId = ObjectId(),
    val tenantId: ObjectId,
    val supplierId: ObjectId,
    val kind: SupplierDocumentKind,
    val title: String,
    val reference: String? = null,
    val issuer: String? = null,
    val issuedOn: LocalDate? = null,
    val expiresOn: LocalDate? = null,
    val notes: String? = null,
    val file: DocumentFile? = null,
    val alerted: Int = 0,
    val createdBy: String,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    /** Days from [today] to the last valid day: 0 on it, negative once it has passed; null when it doesn't expire. */
    fun daysLeft(today: LocalDate): Int? = expiresOn?.let { today.daysUntil(it) }

    fun state(today: LocalDate): SupplierDocumentState {
        val left = daysLeft(today) ?: return SupplierDocumentState.NO_EXPIRY
        return when {
            left < 0 -> SupplierDocumentState.EXPIRED
            left <= ExpiryAlerts.STEPS.first() -> SupplierDocumentState.EXPIRING
            else -> SupplierDocumentState.VALID
        }
    }

    /** The line of the alerts it has crossed on [today]; see [ExpiryAlerts.step]. */
    fun step(today: LocalDate): Int = ExpiryAlerts.step(daysLeft(today))
}

/**
 * The company is told as a document nears its end: at 60 days, at 30, at 15, and the day after it ends. A *step* is the
 * number of those lines crossed: 0 before the first, 1 to 3 for the three windows, [EXPIRED] after the end. The watch
 * tells the step a document has reached once; saving a new expiry day (or a new document) counts as having seen where it
 * stands, so only the next line is announced.
 */
object ExpiryAlerts {
    /** Days before the last valid day at which the team is told, farthest first. */
    val STEPS = listOf(60, 30, 15)

    /** The step of a document that has ended. */
    val EXPIRED = STEPS.size + 1

    /** The step of a document with [daysLeft] to go (null: it doesn't expire). */
    fun step(daysLeft: Int?): Int = when {
        daysLeft == null -> 0
        daysLeft < 0 -> EXPIRED
        else -> STEPS.count { daysLeft <= it }
    }

    /** The window ([STEPS] value) a step from 1 to 3 stands for. */
    fun windowOf(step: Int): Int = STEPS[step - 1]
}
