package it.polito.wa2.group8.notifications.pdf

import it.polito.wa2.group8.notifications.messaging.dto.TicketsIssuedData
import java.time.Instant

/**
 * What the tickets PDF shows, stored as JSON in email_notifications.tickets_pdf (V3) when the
 * event is accepted, and read back by the sending job to build the PDF.
 *
 * A type of its own, not the event DTOs: the stored format does not change if the format of
 * TICKETS_ISSUED changes.
 */
data class TicketsPdfContent(
    val orderId: String,
    val customerName: String? = null,
    val event: PdfEvent? = null,
    val tickets: List<PdfTicket>,
) {
    companion object {
        /** null when the event has no tickets: then the email has no attachment. */
        fun from(data: TicketsIssuedData): TicketsPdfContent? {
            if (data.tickets.isEmpty()) return null
            return TicketsPdfContent(
                orderId = data.orderId,
                customerName = data.customerName,
                event = data.event?.let { PdfEvent(it.eventTitle, it.startsAt, it.venueName, it.venueCity) },
                tickets = data.tickets.map {
                    PdfTicket(
                        ticketId = it.ticketId,
                        // checked by TicketsIssuedHandler: every ticket has its QR key
                        qrObjectKey = requireNotNull(it.qrObjectKey) { "ticket without qrObjectKey" },
                        seatLabel = it.seatLabel,
                        sector = it.sector,
                    )
                },
            )
        }
    }
}

data class PdfEvent(
    val title: String? = null,
    val startsAt: Instant? = null,
    val venueName: String? = null,
    val venueCity: String? = null,
)

/** @property qrObjectKey key of the QR image in the RustFS bucket (tickets/<ticketId>/qr.png). */
data class PdfTicket(
    val ticketId: String? = null,
    val qrObjectKey: String,
    val seatLabel: String? = null,
    val sector: String? = null,
)
