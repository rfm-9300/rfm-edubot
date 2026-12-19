package com.rfm.edubot.building

import com.rfm.edubot.building.model.DocumentFile
import com.rfm.edubot.building.model.DossierCategory
import com.rfm.edubot.building.model.DossierItem
import kotlinx.datetime.Clock
import kotlinx.datetime.LocalDate
import org.bson.types.ObjectId
import java.awt.BasicStroke
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.ZipInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What decides a signature is real, how a device is named, what a dossier counts and how its ZIP names files. */
class HandoverRulesTest {
    private fun png(width: Int = 400, height: Int = 160, draw: (java.awt.Graphics2D) -> Unit = {}, type: Int = BufferedImage.TYPE_INT_ARGB): ByteArray {
        val image = BufferedImage(width, height, type)
        val g = image.createGraphics()
        draw(g)
        g.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    private fun stroke(g: java.awt.Graphics2D) {
        g.color = Color.BLACK
        g.stroke = BasicStroke(3f)
        g.drawLine(20, 120, 150, 30)
        g.drawLine(150, 30, 260, 110)
        g.drawLine(260, 110, 380, 40)
    }

    private fun base64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

    private fun error(raw: String?): String? = (SignatureImages.read(raw) as? Parsed.Bad)?.error

    // ── The signature picture ─────────────────────────────────────────────────────────────────────

    @Test
    fun `a drawn signature is accepted as plain base64 or as the address a canvas gives`() {
        val drawn = png(draw = ::stroke)
        for (raw in listOf(base64(drawn), "data:image/png;base64,${base64(drawn)}", "  data:image/png;base64,${base64(drawn)}\n")) {
            val read = SignatureImages.read(raw)
            assertTrue(read is Parsed.Good && read.value != null, "$raw")
            assertEquals(drawn.toList(), (read as Parsed.Good).value!!.png.toList(), "the picture is kept as it came")
        }
    }

    @Test
    fun `no picture is none, and anything that is not a drawn PNG is refused with its reason`() {
        assertNull((SignatureImages.read(null) as Parsed.Good).value)
        assertNull((SignatureImages.read("   ") as Parsed.Good).value)

        assertEquals("invalid_signature", error("this is not base64 !!"), "not base64")
        assertEquals("invalid_signature", error(base64("just some text".toByteArray())), "base64 of something that is no picture")
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(80) { 7 }
        assertEquals("invalid_signature", error(base64(jpeg)), "a JPEG is not a PNG")
        assertEquals("invalid_signature", error(base64(png(draw = ::stroke).copyOf(40))), "a PNG cut short")
        assertEquals("signature_empty", error(base64(png())), "a canvas nobody drew on is transparent all over")
        val white = png(type = BufferedImage.TYPE_INT_RGB, draw = { g -> g.color = Color.WHITE; g.fillRect(0, 0, 400, 160) })
        assertEquals("signature_empty", error(base64(white)), "and so is one that is white all over")
        val speck = png(draw = { g -> g.color = Color.BLACK; g.fillRect(10, 10, 2, 2) })
        assertEquals("signature_empty", error(base64(speck)), "a speck is not a signature")
    }

    @Test
    fun `a picture too big in weight or in size is refused before it is opened`() {
        assertEquals("signature_too_large", error("A".repeat(SignatureImages.MAX_BYTES * 2)), "text far longer than the biggest picture")
        val wide = png(width = 2400, height = 100, draw = ::stroke)
        assertEquals("invalid_signature", error(base64(wide)), "wider than the screen's canvas can be")
        val tall = png(width = 100, height = 1200, draw = ::stroke)
        assertEquals("invalid_signature", error(base64(tall)))
        // A file that claims a huge picture in its header is refused by the header, without decoding it.
        val lying = png(draw = ::stroke).also { bytes -> listOf(0x7F, 0xFF, 0xFF, 0xFF).forEachIndexed { i, b -> bytes[16 + i] = b.toByte() } }
        assertEquals("invalid_signature", error(base64(lying)))
    }

    // ── The device ────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a browser's user agent reads as a browser on a system`() {
        val chromeMac = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        val safariIphone = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_2 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.2 Mobile/15E148 Safari/604.1"
        val edgeWindows = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36 Edg/120.0.0.0"
        val firefoxLinux = "Mozilla/5.0 (X11; Linux x86_64; rv:121.0) Gecko/20100101 Firefox/121.0"
        val chromeAndroid = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        assertEquals(
            listOf("Chrome · macOS", "Safari · iOS", "Edge · Windows", "Firefox · Linux", "Chrome · Android"),
            listOf(chromeMac, safariIphone, edgeWindows, firefoxLinux, chromeAndroid).map { DeviceLabel.of(it) },
        )
        assertNull(DeviceLabel.of(null))
        assertNull(DeviceLabel.of("   "))
        assertEquals("curl/8.4.0", DeviceLabel.of("curl/8.4.0"), "what it can't tell is shown as it is, cut short")
        assertEquals(60, DeviceLabel.of("x".repeat(200))!!.length)
    }

    // ── The dossier ───────────────────────────────────────────────────────────────────────────────

    private fun item(title: String, category: DossierCategory = DossierCategory.OTHER, required: Boolean = true, received: Boolean = false, file: DocumentFile? = null) =
        DossierItem(
            tenantId = ObjectId(), projectId = ObjectId(), title = title, category = category, required = required,
            receivedOn = LocalDate(2026, 12, 18).takeIf { received }, file = file, createdBy = "a@b.c", createdAt = Clock.System.now(), updatedAt = Clock.System.now(),
        )

    @Test
    fun `the dossier counts what is required, what came in and what is missing`() {
        val none = DossierCounts.of(emptyList())
        assertEquals(listOf(0, 0, 0, 0, 0, false), listOf(none.total, none.required, none.received, none.requiredReceived, none.missing, none.isComplete), "an empty dossier is not complete")

        val items = listOf(
            item("A", received = true), item("B", received = true), item("C"), item("D", required = false), item("E", required = false, received = true),
        )
        val counts = DossierCounts.of(items)
        assertEquals(listOf(5, 3, 3, 2, 1, false), listOf(counts.total, counts.required, counts.received, counts.requiredReceived, counts.missing, counts.isComplete))
        assertTrue(DossierCounts.of(listOf(item("A", received = true), item("B", required = false))).isComplete, "an optional paper that is missing doesn't stop it")
        assertTrue(!DossierCounts.of(listOf(item("A", required = false, received = true))).isComplete, "nothing required: nothing to complete")
    }

    @Test
    fun `the ZIP names each file for its kind of paper and title, in a folder of its kind`() {
        val pdf = DocumentFile("/x/a.pdf", "a.pdf", "application/pdf", 3)
        val jpg = DocumentFile("/x/b.jpg", "b.jpg", "image/jpeg", 3)
        val png = DocumentFile("/x/c.png", "c.png", "image/png", 3)
        val items = listOf(
            item("Planta do piso 1", DossierCategory.AS_BUILT, file = pdf),
            item("Planta do piso 2", DossierCategory.AS_BUILT, file = jpg),
            item("Sem ficheiro", DossierCategory.AS_BUILT),
            item("Certificado: elétrico / gás", DossierCategory.CERTIFICATES, file = png),
        )
        val entries = DossierZip.entries(items, "pt-PT") { it.name.toByteArray() }
        assertEquals(
            listOf("01-Telas finais/01-Planta do piso 1.pdf", "01-Telas finais/02-Planta do piso 2.jpg", "03-Certificados/01-Certificado- elétrico - gás.png"),
            entries.map { it.path },
            "a folder for each kind in the dossier's order, a sequence in it, and nothing for a paper without a file",
        )
        assertEquals("01-As-built drawings/01-Planta do piso 1.pdf", DossierZip.entries(items, "en") { null }.first().path, "the folder's name follows the company's language")

        val out = ByteArrayOutputStream()
        DossierZip.write(out, "%PDF-index".toByteArray(), entries + DossierZipEntry("09-Other/01-gone.pdf") { null })
        val names = mutableListOf<String>()
        val contents = mutableMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip ->
            generateSequence { zip.nextEntry }.forEach { entry -> names += entry.name; contents[entry.name] = String(zip.readBytes()) }
        }
        assertEquals(listOf("00-index.pdf", "01-Telas finais/01-Planta do piso 1.pdf", "01-Telas finais/02-Planta do piso 2.jpg", "03-Certificados/01-Certificado- elétrico - gás.png"), names, "the index first; a file that can't be read is left out")
        assertEquals("%PDF-index", contents["00-index.pdf"])
        assertEquals("a.pdf", contents["01-Telas finais/01-Planta do piso 1.pdf"])
    }

    @Test
    fun `a file name is made safe`() {
        assertEquals("a-b-c-d", DossierZip.safeName("a/b\\c:d"))
        assertEquals("what", DossierZip.safeName("  what?*\"<>|  "))
        assertEquals("file", DossierZip.safeName("...", 80), "nothing left: a name of its own")
        assertEquals("file", DossierZip.safeName("\u0000\u0007"), "control characters are not a name")
        assertEquals("a b", DossierZip.safeName("a    b"))
        assertEquals(10, DossierZip.safeName("x".repeat(100), 10).length)
    }
}
