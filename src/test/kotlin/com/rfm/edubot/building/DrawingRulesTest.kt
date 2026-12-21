package com.rfm.edubot.building

import com.rfm.edubot.building.model.DrawingFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The rules of a project's drawings that need no database: what a file is, and what the next revision is called. */
class DrawingRulesTest {

    private fun of(text: String) = DrawingFiles.of(text.toByteArray(Charsets.ISO_8859_1))

    @Test
    fun `a file is told by its bytes`() {
        assertEquals(DrawingFormat.DWG, of("AC1032\u0000\u0000\u0000"))
        assertEquals(DrawingFormat.DWG, of("AC1015 and the rest"))
        assertEquals(DrawingFormat.IFC, of("ISO-10303-21;\nHEADER;\nFILE_SCHEMA(('IFC4'));\nENDSEC;"))
        assertEquals(DrawingFormat.IFC, of("ISO-10303-21;\r\nHEADER;FILE_SCHEMA (( 'IFC2X3' ));"))
        assertEquals(DrawingFormat.DXF, of("  0\nSECTION\n  2\nHEADER\n"))
        assertEquals(DrawingFormat.DXF, of("999\nmade by hand\n  0\r\nSECTION\r\n  2\r\nENTITIES\r\n"))
        assertEquals(DrawingFormat.PDF, of("%PDF-1.7\n"))
    }

    @Test
    fun `what isn't a drawing is refused`() {
        // A STEP file that isn't an IFC model (a mechanical part).
        assertNull(of("ISO-10303-21;\nHEADER;\nFILE_SCHEMA(('AUTOMOTIVE_DESIGN'));\nENDSEC;"))
        // A binary DXF: the viewer reads text DXF only.
        assertNull(of("AutoCAD Binary DXF\r\n\u001a\u0000"))
        // A text file whose first group isn't a section, a DWG-looking name without the version digits, nothing at all.
        assertNull(of("  0\nLINE\n"))
        assertNull(of("ACAD drawing"))
        assertNull(of(""))
    }

    @Test
    fun `the next revision follows on from the last`() {
        val next = { label: String -> DrawingService.nextLabel(label) }
        assertEquals("1", next("0"))
        assertEquals("10", next("9"))
        assertEquals("04", next("03"))
        assertEquals("B", next("A"))
        assertEquals("c", next("b"))
        assertEquals("R3", next("R2"))
        assertEquals("C2", next("C1"))
        assertEquals("Z-1", next("Z"))
        assertEquals("Final-1", next("Final"))
    }

    @Test
    fun `a drawing takes its title from its file`() {
        assertEquals("A-101 Planta piso 0", DrawingService.titleFromFileName("A-101_Planta_piso_0.dwg"))
        assertEquals("modelo.final", DrawingService.titleFromFileName("modelo.final.ifc"))
        assertEquals(".dxf", DrawingService.titleFromFileName(".dxf"))
    }
}
