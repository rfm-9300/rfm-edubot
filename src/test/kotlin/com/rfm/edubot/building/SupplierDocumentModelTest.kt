package com.rfm.edubot.building

import com.rfm.edubot.building.model.ExpiryAlerts
import com.rfm.edubot.building.model.SupplierDocument
import com.rfm.edubot.building.model.SupplierDocumentKind
import com.rfm.edubot.building.model.SupplierDocumentState
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import org.bson.types.ObjectId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The lines a supplier's document crosses as its last valid day comes near, and what a file is by its first bytes. */
class SupplierDocumentModelTest {
    private val today = LocalDate.parse("2030-06-15")

    private fun document(expiresOn: String?) = SupplierDocument(
        tenantId = ObjectId(), supplierId = ObjectId(), kind = SupplierDocumentKind.INSURANCE, title = "Apólice",
        expiresOn = expiresOn?.let(LocalDate::parse), createdBy = "x", createdAt = Instant.fromEpochMilliseconds(0), updatedAt = Instant.fromEpochMilliseconds(0),
    )

    @Test
    fun `the alerts count the lines crossed, 60 then 30 then 15 days to go, then ended`() {
        val steps = listOf(null, 365, 100, 61, 60, 45, 31, 30, 16, 15, 1, 0, -1, -400).map { ExpiryAlerts.step(it) }
        assertEquals(listOf(0, 0, 0, 0, 1, 1, 1, 2, 2, 3, 3, 3, 4, 4), steps)
        assertEquals(listOf(60, 30, 15), listOf(1, 2, 3).map(ExpiryAlerts::windowOf))
        assertEquals(4, ExpiryAlerts.EXPIRED)
    }

    @Test
    fun `a document is valid through its last day and has ended the day after`() {
        assertEquals(SupplierDocumentState.NO_EXPIRY, document(null).state(today))
        assertNull(document(null).daysLeft(today))
        assertEquals(0, document(null).step(today))
        assertEquals(SupplierDocumentState.VALID, document("2030-08-15").state(today), "61 days to go")
        assertEquals(SupplierDocumentState.EXPIRING, document("2030-08-14").state(today), "60 days to go is the first window")
        assertEquals(SupplierDocumentState.EXPIRING, document("2030-06-15").state(today), "its last day it still counts")
        assertEquals(0, document("2030-06-15").daysLeft(today))
        assertEquals(SupplierDocumentState.EXPIRED, document("2030-06-14").state(today))
        assertEquals(-1, document("2030-06-14").daysLeft(today))
        assertEquals(listOf(0, 1, 3, 4), listOf("2030-08-15", "2030-08-14", "2030-06-15", "2030-06-14").map { document(it).step(today) })
    }

    @Test
    fun `a file is a PDF, a JPEG or a PNG by its first bytes and nothing else`() {
        val pdf = "%PDF-1.7\n".toByteArray()
        assertEquals(DocumentFileType.PDF, DocumentFileType.of(pdf))
        assertEquals(DocumentFileType.PDF, DocumentFileType.of("\r\n  ".toByteArray() + pdf), "a few stray bytes may come before the mark")
        assertNull(DocumentFileType.of(ByteArray(2000) { 32 } + pdf), "but not a whole page of them")
        assertEquals(DocumentFileType.JPEG, DocumentFileType.of(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0)))
        assertEquals(DocumentFileType.PNG, DocumentFileType.of(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0)))
        assertNull(DocumentFileType.of(ByteArray(0)))
        assertNull(DocumentFileType.of("GIF89a".toByteArray()))
        assertNull(DocumentFileType.of("<html><script>alert(1)</script>".toByteArray()))
        assertNull(DocumentFileType.of("PK\u0003\u0004 a zip or an office file".toByteArray()))
        assertNull(DocumentFileType.of(byteArrayOf(0xFF.toByte(), 0xD8.toByte())), "two bytes are not a JPEG")
        assertEquals(listOf("pdf", "jpg", "png"), DocumentFileType.entries.map { it.extension })
    }

    @Test
    fun `the name shown is what the person called the file, without folders, quotes or control characters`() {
        val pdf = DocumentFileType.PDF
        fun name(raw: String?) = SupplierDocumentStore.displayName(raw, pdf)
        assertEquals("apolice.pdf", name("apolice.pdf"))
        assertEquals("Apólice 2026.pdf", name("../../etc/Apólice 2026.pdf"))
        assertEquals("seguro.pdf", name("C:\\Users\\Rui\\Documents\\seguro.pdf"))
        assertEquals("ab.pdf", name("a\"b.pdf"), "quotes would break the download's header")
        assertEquals("seguro.pdf", name("se\u0000gu\nro.pdf"), "so would control characters")
        assertEquals("document.pdf", name(null))
        assertEquals("document.pdf", name(""))
        assertEquals("document.pdf", name("   "))
        assertEquals("document.pdf", name(".."))
        assertEquals("document.pdf", name("folder/"))
        val long = name("x".repeat(300) + ".pdf")
        assertEquals(120, long.length)
        assertEquals(".pdf", long.takeLast(4), "a long name keeps its extension")
        assertEquals(120, name("y".repeat(300)).length)
    }
}
