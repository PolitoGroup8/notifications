package it.polito.wa2.group8.notifications.pdf

import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.time.Instant
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Unit test: no Spring, no Docker. The PDF is read back with PDFBox to check what it shows. */
class TicketsPdfRendererTest {

    private val renderer = TicketsPdfRenderer()

    private val content = TicketsPdfContent(
        orderId = "ord-1",
        customerName = "Mario Rossi",
        event = PdfEvent("Così è la vita", Instant.parse("2026-12-05T19:30:00Z"), "Teatro Y", "Torino"),
        tickets = listOf(
            PdfTicket("tkt-1", "tickets/tkt-1/qr.png", "E14", "Platea"),
            PdfTicket("tkt-2", "tickets/tkt-2/qr.png", "E15", "Platea"),
        ),
    )

    @Test
    fun `one page per ticket, with the event, the seat and its QR image`() {
        val pdf = renderer.render(content, listOf(png(41), png(57)))

        Loader.loadPDF(pdf).use { document ->
            assertEquals(2, document.numberOfPages)

            val first = pageText(document, 1)
            assertTrue("1 di 2" in first)
            assertTrue("Così è la vita" in first, "accented letters are printed")
            assertTrue("Data: 05/12/2026 20:30" in first, "time of the event in Italy")
            assertTrue("Luogo: Teatro Y, Torino" in first)
            assertTrue("Settore Platea" in first && "Posto E14" in first)
            assertTrue("Intestatario: Mario Rossi" in first)
            assertTrue("Ordine: ord-1" in first)
            assertTrue("Biglietto: tkt-1" in first)

            val second = pageText(document, 2)
            assertTrue("2 di 2" in second && "Posto E15" in second && "Biglietto: tkt-2" in second)

            // each page carries the image of its own ticket, unchanged (same size in pixels)
            assertEquals(41, imagesOf(document, 0).single().width)
            assertEquals(57, imagesOf(document, 1).single().width)
        }
    }

    @Test
    fun `characters the font cannot print become a question mark instead of an error`() {
        val pdf = renderer.render(
            content.copy(
                customerName = "李雷 🎵",
                event = PdfEvent(title = "Concerto\r\nX"),
                tickets = content.tickets.take(1),
            ),
            listOf(png(41)),
        )

        val text = Loader.loadPDF(pdf).use { pageText(it, 1) }
        assertTrue("Intestatario: ?? ?" in text)
        assertTrue("Concerto X" in text, "line breaks become spaces")
    }

    @Test
    fun `a title too long for the page is shortened`() {
        val pdf = renderer.render(
            content.copy(event = PdfEvent(title = "Concerto ".repeat(40)), tickets = content.tickets.take(1)),
            listOf(png(41)),
        )

        val title = Loader.loadPDF(pdf).use { pageText(it, 1) }.lines().first { it.startsWith("Concerto") }
        assertTrue(title.endsWith("…"))
        assertFalse(title.length > 100)
    }

    @Test
    fun `only the required fields`() {
        val pdf = renderer.render(
            TicketsPdfContent(orderId = "ord-2", tickets = listOf(PdfTicket(qrObjectKey = "tickets/x/qr.png"))),
            listOf(png(41)),
        )

        val text = Loader.loadPDF(pdf).use { pageText(it, 1) }
        assertTrue("Evento" in text && "Ordine: ord-2" in text)
        assertFalse("Intestatario" in text)
    }

    @Test
    fun `an image that is not a PNG makes the PDF fail`() {
        assertThrows<Exception> {
            renderer.render(content.copy(tickets = content.tickets.take(1)), listOf("not an image".toByteArray()))
        }
    }

    @Test
    fun `one QR image is needed for every ticket`() {
        assertThrows<IllegalArgumentException> { renderer.render(content, listOf(png(41))) }
    }

    private fun pageText(document: PDDocument, page: Int): String =
        PDFTextStripper().apply {
            startPage = page
            endPage = page
        }.getText(document)

    private fun imagesOf(document: PDDocument, pageIndex: Int): List<PDImageXObject> {
        val resources = document.getPage(pageIndex).resources
        return resources.xObjectNames.map { resources.getXObject(it) }.filterIsInstance<PDImageXObject>()
    }

    /** A black and white PNG of [size] x [size] pixels, like the QR images made by Tickets. */
    private fun png(size: Int): ByteArray {
        val image = BufferedImage(size, size, BufferedImage.TYPE_BYTE_GRAY)
        for (x in 0 until size) for (y in 0 until size) {
            image.raster.setSample(x, y, 0, if ((x / 4 + y / 4) % 2 == 0) 0 else 255)
        }
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }
}
