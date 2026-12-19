package it.polito.wa2.group8.notifications.pdf

import it.polito.wa2.group8.notifications.email.EmailAttachment
import it.polito.wa2.group8.notifications.storage.QrCodeStore
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper

/**
 * Turns the tickets_pdf column of an email into its PDF attachment: reads the stored content,
 * downloads the QR image of every ticket from RustFS and builds the PDF.
 *
 * Called by the sending job at every attempt. Nothing is cached: the QR images live only in
 * memory, for the time needed to send the email.
 */
@Component
class TicketsPdfAttachments(
    private val qrCodeStore: QrCodeStore,
    private val renderer: TicketsPdfRenderer,
    private val jsonMapper: JsonMapper,
) {

    /** JSON for the tickets_pdf column, written when the event is accepted. */
    fun toJson(content: TicketsPdfContent): String = jsonMapper.writeValueAsString(content)

    /** @param ticketsPdfJson the tickets_pdf column. Throws if an image cannot be downloaded. */
    fun create(ticketsPdfJson: String): EmailAttachment {
        val content = jsonMapper.readValue(ticketsPdfJson, TicketsPdfContent::class.java)
        val qrImages = content.tickets.map { qrCodeStore.download(it.qrObjectKey) }
        return EmailAttachment(
            filename = fileName(content.orderId),
            contentType = PDF,
            content = renderer.render(content, qrImages),
        )
    }

    /** e.g. biglietti-ord-1.pdf. Only safe characters: the order id comes from another service. */
    private fun fileName(orderId: String): String =
        "biglietti-${orderId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64)}.pdf"

    companion object {
        const val PDF = "application/pdf"
    }
}
