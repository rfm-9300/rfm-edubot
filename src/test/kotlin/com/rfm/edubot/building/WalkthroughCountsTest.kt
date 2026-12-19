package com.rfm.edubot.building

import com.rfm.edubot.building.model.IssueStatus
import com.rfm.edubot.building.model.SiteIssue
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import org.bson.types.ObjectId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What a snag list counts: where its items are, which ones stand in the way of the handover, and when it is done, without a database. */
class WalkthroughCountsTest {
    private val today = LocalDate.parse("2030-06-15")

    private fun item(status: IssueStatus, critical: Boolean = false, due: String? = null) = SiteIssue(
        tenantId = ObjectId(), projectId = ObjectId(), number = "PD-001", title = "Item", status = status, critical = critical,
        dueDate = due?.let(LocalDate::parse), createdBy = "x", createdAt = Instant.fromEpochMilliseconds(0), updatedAt = Instant.fromEpochMilliseconds(0),
    )

    private fun counts(vararg items: SiteIssue) = WalkthroughCounts.of(items.toList(), today)

    @Test
    fun `an empty list counts nothing and is not done`() {
        assertEquals(WalkthroughCounts(total = 0, open = 0, fixed = 0, closed = 0, criticalOpen = 0, overdue = 0), counts())
        assertFalse(counts().isDone, "a list with nothing on it has nothing to be done")
    }

    @Test
    fun `items are counted by where they are, open covering those being fixed`() {
        val all = counts(item(IssueStatus.OPEN), item(IssueStatus.IN_PROGRESS), item(IssueStatus.RESOLVED), item(IssueStatus.CLOSED), item(IssueStatus.CLOSED))
        assertEquals(WalkthroughCounts(total = 5, open = 2, fixed = 1, closed = 2, criticalOpen = 0, overdue = 0), all)
    }

    @Test
    fun `a critical item stands in the way until it is closed, even once it is said to be fixed`() {
        val all = counts(
            item(IssueStatus.OPEN, critical = true), item(IssueStatus.IN_PROGRESS, critical = true), item(IssueStatus.RESOLVED, critical = true),
            item(IssueStatus.CLOSED, critical = true), item(IssueStatus.OPEN, critical = false),
        )
        assertEquals(3, all.criticalOpen, "a fixed item still waits for someone to check it")
        assertEquals(0, counts(item(IssueStatus.CLOSED, critical = true), item(IssueStatus.OPEN)).criticalOpen)
    }

    @Test
    fun `only an open item past its day is overdue`() {
        val all = counts(
            item(IssueStatus.OPEN, due = "2030-06-14"), item(IssueStatus.IN_PROGRESS, due = "2030-01-01"),
            item(IssueStatus.OPEN, due = "2030-06-15"), item(IssueStatus.OPEN, due = "2030-06-16"), item(IssueStatus.OPEN),
            item(IssueStatus.RESOLVED, due = "2030-06-01"), item(IssueStatus.CLOSED, due = "2030-06-01"),
        )
        assertEquals(2, all.overdue, "today is not late, and a fixed or closed item is no longer waiting for anyone to act")
    }

    @Test
    fun `a list is done once it has items and every one is closed`() {
        assertTrue(counts(item(IssueStatus.CLOSED)).isDone)
        assertTrue(counts(item(IssueStatus.CLOSED), item(IssueStatus.CLOSED)).isDone)
        assertFalse(counts(item(IssueStatus.CLOSED), item(IssueStatus.RESOLVED)).isDone, "fixed is not yet checked")
        assertFalse(counts(item(IssueStatus.CLOSED), item(IssueStatus.OPEN)).isDone)
    }
}
