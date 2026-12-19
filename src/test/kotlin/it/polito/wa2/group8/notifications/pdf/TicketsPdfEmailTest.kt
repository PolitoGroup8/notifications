package it.polito.wa2.group8.notifications.pdf

import it.polito.wa2.group8.notifications.TestcontainersConfiguration
import it.polito.wa2.group8.notifications.db.EmailStatus
import it.polito.wa2.group8.notifications.dispatch.DispatchOutcome
import it.polito.wa2.group8.notifications.dispatch.EmailDispatcher
import it.polito.wa2.group8.notifications.email.MailpitContainer
import it.polito.wa2.group8.notifications.messaging.dto.EventInfo
import it.polito.wa2.group8.notifications.messaging.dto.IssuedTicket
import it.polito.wa2.group8.notifications.messaging.dto.TicketsIssuedData
import it.polito.wa2.group8.notifications.messaging.dto.TicketsIssuedMessage
import it.polito.wa2.group8.notifications.repository.EmailNotificationsRepository
import it.polito.wa2.group8.notifications.service.TicketsIssuedHandler
import it.polito.wa2.group8.notifications.storage.RustFsContainer
import it.polito.wa2.group8.notifications.storage.RustFsProperties
import it.polito.wa2.group8.notifications.storage.RustFsQrCodeStore
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import software.amazon.awssdk.services.s3.S3Client
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.UUID
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The whole path of the tickets PDF, with real containers: the event is accepted (PostgreSQL),
 * the sending job downloads the QR images (RustFS), builds the PDF and sends the email with
 * the attachment (Mailpit). The test plays the role of Tickets and uploads the QR images.
 */
@SpringBootTest(properties = ["notifications.email.sender=smtp"])
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class)
@Testcontainers
class TicketsPdfEmailTest {

    companion object {
        private const val BUCKET = "ticket-qr"

        @Container
        @JvmStatic
        val mailpit = MailpitContainer()

        @Container
        @JvmStatic
        val rustFs = RustFsContainer()

        @DynamicPropertySource
        @JvmStatic
        fun containers(registry: DynamicPropertyRegistry) {
            registry.add("spring.mail.host") { mailpit.host }
            registry.add("spring.mail.port") { mailpit.smtpPort }
            registry.add("notifications.rustfs.endpoint") { rustFs.endpoint }
            registry.add("notifications.rustfs.bucket") { BUCKET }
            registry.add("notifications.rustfs.access-key") { RustFsContainer.ACCESS_KEY }
            registry.add("notifications.rustfs.secret-key") { RustFsContainer.SECRET_KEY }
        }
    }

    @Autowired private lateinit var handler: TicketsIssuedHandler
    @Autowired private lateinit var dispatcher: EmailDispatcher
    @Autowired private lateinit var emailNotificationsRepository: EmailNotificationsRepository
    @Autowired private lateinit var rustFsClient: S3Client
    @Autowired private lateinit var rustFsProperties: RustFsProperties
    @Autowired private lateinit var jdbc: JdbcTemplate

    @BeforeEach
    fun cleanState() {
        jdbc.update("DELETE FROM email_notifications")
        jdbc.update("DELETE FROM incoming_messages")
        mailpit.deleteAll()
        rustFs.createBucketIfMissing(BUCKET)
    }

    @Test
    fun `the email carries a PDF with one page per ticket`() {
        val tickets = listOf(ticket("E14"), ticket("E15"))
        tickets.forEach { rustFs.upload(BUCKET, it.qrObjectKey!!, png()) }
        accept("ord-pdf", tickets)

        assertEquals(DispatchOutcome.SENT, dispatcher.dispatchNext())

        val email = mailpit.receivedEmails().single()
        assertTrue("In allegato trovi il PDF" in email.get("Text").asString())
        val attachment = email.get("Attachments").single()
        assertEquals("biglietti-ord-pdf.pdf", attachment.get("FileName").asString())
        assertEquals("application/pdf", attachment.get("ContentType").asString())

        Loader.loadPDF(mailpit.attachment(email, attachment.get("PartID").asString())).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val text = PDFTextStripper().getText(pdf)
            assertTrue("Posto E14" in text && "Posto E15" in text && "Concerto X" in text)
        }
    }

    @Test
    fun `a QR image missing in RustFS - no email, and a new attempt later`() {
        val ticket = ticket("E14")
        val id = accept("ord-missing-qr", listOf(ticket))

        assertEquals(DispatchOutcome.RETRY_SCHEDULED, dispatcher.dispatchNext())

        val failed = emailNotificationsRepository.findById(id).get()
        assertEquals(EmailStatus.PENDING, failed.status)
        assertTrue("NoSuchKey" in assertNotNull(failed.lastError))
        assertTrue(mailpit.receivedEmails().isEmpty(), "no email without its tickets")

        // the image is there now, and the wait before the next attempt has passed
        rustFs.upload(BUCKET, ticket.qrObjectKey!!, png())
        makeDue()
        assertEquals(DispatchOutcome.SENT, dispatcher.dispatchNext())

        val sent = emailNotificationsRepository.findById(id).get()
        assertEquals(EmailStatus.SENT, sent.status)
        assertEquals(2, sent.attempts)
        assertNull(sent.lastError)
        assertEquals(1, mailpit.receivedEmails().size)
    }

    @Test
    fun `an object much bigger than a QR image is refused`() {
        val key = "tickets/${UUID.randomUUID()}/qr.png"
        rustFs.upload(BUCKET, key, ByteArray(2048))
        val store = RustFsQrCodeStore(rustFsClient, rustFsProperties.copy(maxQrSize = 1024))

        val error = assertThrows<IllegalStateException> { store.download(key) }
        assertTrue("bigger than 1024 bytes" in error.message!!)
    }

    /** The event as Tickets publishes it, handled as the listener does; the email is due at once. */
    private fun accept(orderId: String, tickets: List<IssuedTicket>): UUID {
        handler.handle(
            TicketsIssuedMessage(
                eventId = "evt-$orderId",
                type = "TICKETS_ISSUED",
                version = 1,
                data = TicketsIssuedData(
                    orderId = orderId,
                    customerEmail = "mario@example.com",
                    customerName = "Mario Rossi",
                    event = EventInfo("Concerto X", Instant.parse("2026-12-05T19:30:00Z"), "Teatro Y", "Torino"),
                    tickets = tickets,
                ),
            ),
            rawPayload = "{}",
            amqpMessageId = null,
            correlationId = "corr-$orderId",
        )
        makeDue()
        return emailNotificationsRepository.findByOrderId(orderId).single().id
    }

    private fun makeDue() {
        jdbc.update("UPDATE email_notifications SET next_attempt_at = now() - interval '1 second'")
    }

    private fun ticket(seat: String): IssuedTicket {
        val ticketId = UUID.randomUUID().toString()
        return IssuedTicket(ticketId, "tickets/$ticketId/qr.png", seat, "Platea")
    }

    private fun png(): ByteArray {
        val image = BufferedImage(41, 41, BufferedImage.TYPE_BYTE_GRAY)
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }
}
