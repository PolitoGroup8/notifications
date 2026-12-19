package it.polito.wa2.group8.notifications.pdf

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDFont
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.springframework.stereotype.Component
import java.io.ByteArrayOutputStream
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Builds the tickets PDF: one A4 page per ticket, with the event, the seat and the QR code
 * to show at the entrance.
 *
 * Pure function of its input (no I/O): the QR images are downloaded by the caller.
 * Uses the standard PDF fonts (Helvetica), which every PDF reader has, so no font file is
 * embedded. They cover the Latin letters, accented ones included (è, à, ü, ñ...); any other
 * character (e.g. Chinese, emoji) is printed as "?" instead of making the PDF fail.
 */
@Component
class TicketsPdfRenderer {

    private val regular: PDFont = PDType1Font(Standard14Fonts.FontName.HELVETICA)
    private val bold: PDFont = PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD)

    /**
     * @param qrImages the PNG of each ticket, in the same order as [TicketsPdfContent.tickets].
     * @return the PDF file.
     */
    fun render(content: TicketsPdfContent, qrImages: List<ByteArray>): ByteArray {
        require(qrImages.size == content.tickets.size) { "one QR image per ticket is needed" }

        PDDocument().use { document ->
            document.documentInformation.title = "Biglietti ordine ${content.orderId}"
            content.tickets.forEachIndexed { index, ticket ->
                val page = PDPage(PDRectangle.A4)
                document.addPage(page)
                // An invalid image (not a PNG/JPEG) throws here: the attempt fails and is retried.
                val qr = PDImageXObject.createFromByteArray(document, qrImages[index], "qr-${index + 1}")
                PDPageContentStream(document, page).use { drawTicket(it, content, ticket, qr, index, page.mediaBox) }
            }
            return ByteArrayOutputStream().also { document.save(it) }.toByteArray()
        }
    }

    private fun drawTicket(
        out: PDPageContentStream,
        content: TicketsPdfContent,
        ticket: PdfTicket,
        qr: PDImageXObject,
        index: Int,
        box: PDRectangle,
    ) {
        val left = MARGIN
        val width = box.width - 2 * MARGIN
        var y = box.height - MARGIN

        text(out, bold, 10f, left, y, "BIGLIETTO", width)
        textRight(out, regular, 10f, box.width - MARGIN, y, "${index + 1} di ${content.tickets.size}")

        y -= 34
        text(out, bold, 22f, left, y, content.event?.title ?: "Evento", width)

        content.event?.startsAt?.let {
            y -= 22
            text(out, regular, 12f, left, y, "Data: ${DATE_FORMAT.format(it)}", width)
        }
        val place = listOfNotNull(content.event?.venueName, content.event?.venueCity).filter { it.isNotBlank() }
        if (place.isNotEmpty()) {
            y -= 18
            text(out, regular, 12f, left, y, "Luogo: ${place.joinToString(", ")}", width)
        }

        val seat = listOfNotNull(ticket.sector?.let { "Settore $it" }, ticket.seatLabel?.let { "Posto $it" })
        if (seat.isNotEmpty()) {
            y -= 34
            text(out, bold, 16f, left, y, seat.joinToString("  ·  "), width)
        }

        // QR code, centred. Drawn without smoothing (PDF default), so the modules stay sharp.
        y -= 24 + QR_SIZE
        out.drawImage(qr, (box.width - QR_SIZE) / 2, y, QR_SIZE, QR_SIZE)

        y -= 30
        content.customerName?.takeIf { it.isNotBlank() }?.let {
            text(out, regular, 11f, left, y, "Intestatario: $it", width)
            y -= 16
        }
        text(out, regular, 11f, left, y, "Ordine: ${content.orderId}", width)
        ticket.ticketId?.let {
            y -= 16
            text(out, regular, 9f, left, y, "Biglietto: $it", width)
        }

        text(out, regular, 9f, left, MARGIN + 12, "Mostra questo codice QR all'ingresso. Vale per un solo ingresso:", width)
        text(out, regular, 9f, left, MARGIN, "non condividerlo e non pubblicarlo.", width)
    }

    private fun text(out: PDPageContentStream, font: PDFont, size: Float, x: Float, y: Float, value: String, maxWidth: Float) {
        out.beginText()
        out.setFont(font, size)
        out.newLineAtOffset(x, y)
        out.showText(fit(font, size, printable(font, value), maxWidth))
        out.endText()
    }

    private fun textRight(out: PDPageContentStream, font: PDFont, size: Float, right: Float, y: Float, value: String) {
        val printable = printable(font, value)
        text(out, font, size, right - width(font, size, printable), y, printable, right)
    }

    /** Shortens [value] with "…" until it fits in [maxWidth]: a long event title must not leave the page. */
    private fun fit(font: PDFont, size: Float, value: String, maxWidth: Float): String {
        if (width(font, size, value) <= maxWidth) return value
        var shorter = value
        while (shorter.isNotEmpty() && width(font, size, "$shorter…") > maxWidth) shorter = shorter.dropLast(1)
        return "$shorter…"
    }

    private fun width(font: PDFont, size: Float, value: String): Float = font.getStringWidth(value) / 1000 * size

    /**
     * Keeps only what the font can print: line breaks become spaces, characters the font does
     * not have become "?". Without this, showText would throw and no email could be sent.
     */
    private fun printable(font: PDFont, value: String): String = buildString {
        value.replace(Regex("\\s+"), " ").trim().codePoints().forEach { codePoint ->
            val char = String(Character.toChars(codePoint))
            append(if (canPrint(font, char)) char else "?")
        }
    }

    private fun canPrint(font: PDFont, char: String): Boolean =
        try {
            font.encode(char)
            true
        } catch (_: IllegalArgumentException) {
            false
        }

    companion object {
        private const val MARGIN = 50f
        private const val QR_SIZE = 250f

        // As in the email body: the time of the event in Italy.
        private val DATE_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(ZoneId.of("Europe/Rome"))
    }
}
