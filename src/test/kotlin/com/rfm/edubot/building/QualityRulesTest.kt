package com.rfm.edubot.building

import com.rfm.edubot.building.model.CheckItem
import com.rfm.edubot.building.model.CheckResult
import com.rfm.edubot.building.model.CheckStatus
import com.rfm.edubot.building.model.QualityCheck
import com.rfm.edubot.building.model.QualityKind
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import org.bson.types.ObjectId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What stands between a quality check and its signature, point by point, without a database. */
class QualityRulesTest {
    private val issue = ObjectId()

    private fun point(id: String, result: CheckResult, photo: Boolean = false, issueId: ObjectId? = null) =
        CheckItem(id = id, text = "Ponto $id", requirePhoto = photo, result = result, issueId = issueId)

    private fun check(kind: QualityKind = QualityKind.CHECKLIST, vararg items: CheckItem) = QualityCheck(
        tenantId = ObjectId(), projectId = ObjectId(), number = "FV-001", title = "Armaduras", kind = kind, date = LocalDate.parse("2030-06-15"),
        items = items.toList(), createdBy = "x", createdAt = Instant.fromEpochMilliseconds(0), updatedAt = Instant.fromEpochMilliseconds(0),
    )

    private fun blockers(check: QualityCheck, photoItems: Set<String> = emptySet(), photos: Int = 0, issues: Set<ObjectId> = emptySet(), corrected: Boolean = false) =
        QualityRules.blockers(check, photoItems, photos, issues, corrected)

    @Test
    fun `a check with no points, or a point still unanswered, can't be signed`() {
        assertEquals(listOf("no_items"), blockers(check()))
        assertEquals(listOf("pending_items"), blockers(check(items = arrayOf(point("a", CheckResult.CONFORM), point("b", CheckResult.PENDING)))))
        assertEquals(emptyList(), blockers(check(items = arrayOf(point("a", CheckResult.CONFORM), point("b", CheckResult.NOT_APPLICABLE)))), "answered, or not applicable, is complete")
    }

    @Test
    fun `a non-conform point needs an issue that still exists`() {
        val withIssue = check(items = arrayOf(point("a", CheckResult.NON_CONFORM, issueId = issue)))
        assertEquals(emptyList(), blockers(withIssue, issues = setOf(issue)))
        assertEquals(listOf("non_conformity_missing"), blockers(withIssue), "an issue that was deleted is no follow-up")
        assertEquals(listOf("non_conformity_missing"), blockers(check(items = arrayOf(point("a", CheckResult.NON_CONFORM))), issues = setOf(issue)), "and neither is none")
    }

    @Test
    fun `a photo is asked for where the point asks, and for the whole check when it is hidden work`() {
        val needsPhoto = check(items = arrayOf(point("a", CheckResult.CONFORM, photo = true), point("b", CheckResult.CONFORM)))
        assertEquals(listOf("photo_missing"), blockers(needsPhoto))
        assertEquals(listOf("photo_missing"), blockers(needsPhoto, photoItems = setOf("b"), photos = 1), "a photo of another point doesn't count")
        assertEquals(emptyList(), blockers(needsPhoto, photoItems = setOf("a"), photos = 1))
        assertEquals(emptyList(), blockers(check(items = arrayOf(point("a", CheckResult.NOT_APPLICABLE, photo = true)))), "a point that doesn't apply needs no photo")

        val hidden = check(QualityKind.HIDDEN_WORK, point("a", CheckResult.CONFORM))
        assertEquals(listOf("photo_missing"), blockers(hidden), "covered work is photographed even when no point asks")
        assertEquals(emptyList(), blockers(hidden, photos = 1), "a photo of the check as a whole is enough")
    }

    @Test
    fun `work about to be covered is signed only when it is conform, and a correction keeps to the photo and covered-work rules only`() {
        val faulty = check(QualityKind.HIDDEN_WORK, point("a", CheckResult.NON_CONFORM, issueId = issue))
        assertEquals(listOf("hidden_work_not_conform"), blockers(faulty, photos = 1, issues = setOf(issue)), "an issue doesn't make it fit to cover")

        val checklist = check(items = arrayOf(point("a", CheckResult.NON_CONFORM), point("b", CheckResult.PENDING)))
        assertEquals(listOf("pending_items", "non_conformity_missing"), blockers(checklist))
        assertEquals(emptyList(), blockers(checklist, corrected = true), "a correction may leave a point to be followed up, and is never pending")
        assertEquals(listOf("hidden_work_not_conform"), blockers(faulty.copy(items = faulty.items.map { it.copy(issueId = null) }), photos = 1, corrected = true))

        assertTrue(QualityRules.canSign(check()))
        assertFalse(QualityRules.canSign(check().copy(status = CheckStatus.SIGNED_OFF)))
    }
}
