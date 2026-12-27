package it.polito.wa2.group8.notifications.email

import it.polito.wa2.group8.notifications.TestcontainersConfiguration
import it.polito.wa2.group8.notifications.db.EmailStatus
import it.polito.wa2.group8.notifications.dispatch.DispatchOutcome
import it.polito.wa2.group8.notifications.dispatch.EmailDispatcher
import it.polito.wa2.group8.notifications.repository.EmailNotificationsRepository
import it.polito.wa2.group8.notifications.repository.IncomingMessagesRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mail.javamail.JavaMailSenderImpl
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.net.ServerSocket
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * notifications.email.sender = smtp, with a real Mailpit as mail server: from the PENDING row
 * in PostgreSQL to the email received by the server.
 */
@SpringBootTest(properties = ["notifications.email.sender=smtp"])
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class)
@Testcontainers
class SmtpEmailSenderTest {

    companion object {
        @Container
        @JvmStatic
        val mailpit = MailpitContainer()

        @DynamicPropertySource
        @JvmStatic
        fun mailServer(registry: DynamicPropertyRegistry) {
            registry.add("spring.mail.host") { mailpit.host }
            registry.add("spring.mail.port") { mailpit.smtpPort }
        }
    }

    @Autowired private lateinit var emailSender: EmailSender
    @Autowired private lateinit var mailSender: JavaMailSenderImpl
    @Autowired private lateinit var dispatcher: EmailDispatcher
    @Autowired private lateinit var emailNotificationsRepository: EmailNotificationsRepository
    @Autowired private lateinit var incomingMessagesRepository: IncomingMessagesRepository
    @Autowired private lateinit var jdbc: JdbcTemplate

    @BeforeEach
    fun cleanState() {
        jdbc.update("DELETE FROM email_notifications")
        jdbc.update("DELETE FROM incoming_messages")
        mailpit.deleteAll()
    }

    @Test
    fun `the property selects the SMTP sender`() {
        assertIs<SmtpEmailSender>(emailSender)
    }

    @Test
    fun `a PENDING email is received by the mail server and marked SENT`() {
        val id = pendingEmail("ord-smtp")

        assertEquals(DispatchOutcome.SENT, dispatcher.dispatchNext())

        val email = mailpit.receivedEmails().single()
        assertEquals("no-reply@ticketing.example", email.get("From").get("Address").asString())
        assertEquals("mario@example.com", email.get("To").single().get("Address").asString())
        // accented letters survive: the email is sent in UTF-8
        assertEquals("I tuoi biglietti per Così è la vita", email.get("Subject").asString())
        assertTrue("perché città" in email.get("Text").asString())
        assertEquals("$id@ticketing.example", email.get("MessageID").asString())

        assertEquals(EmailStatus.SENT, emailNotificationsRepository.findById(id).get().status)
    }

    @Test
    fun `with the mail server down the email stays PENDING and leaves at the next attempt`() {
        val id = pendingEmail("ord-down")
        val workingPort = mailSender.port
        mailSender.port = freePort()   // nobody listens there: connection refused
        try {
            assertEquals(DispatchOutcome.RETRY_SCHEDULED, dispatcher.dispatchNext())
        } finally {
            mailSender.port = workingPort
        }

        val failed = emailNotificationsRepository.findById(id).get()
        assertEquals(EmailStatus.PENDING, failed.status)
        assertNotNull(failed.lastError)
        assertTrue(mailpit.receivedEmails().isEmpty())

        // the server is back, and the wait before the next attempt has passed
        jdbc.update("UPDATE email_notifications SET next_attempt_at = now() - interval '1 second'")
        assertEquals(DispatchOutcome.SENT, dispatcher.dispatchNext())

        val sent = emailNotificationsRepository.findById(id).get()
        assertEquals(EmailStatus.SENT, sent.status)
        assertEquals(2, sent.attempts)
        assertNull(sent.lastError)
        assertEquals(1, mailpit.receivedEmails().size)
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun pendingEmail(orderId: String): UUID {
        val incomingId = incomingMessagesRepository.insertIfNew("evt-$orderId", "TICKETS_ISSUED", "{}")!!
        val id = emailNotificationsRepository.insertIfNoEmailForOrder(
            incomingMessageId = incomingId,
            orderId = orderId,
            recipient = "mario@example.com",
            subject = "I tuoi biglietti per Così è la vita",
            body = "Ciao Mario,\nperché città",
        )!!
        jdbc.update("UPDATE email_notifications SET next_attempt_at = now() - interval '1 second' WHERE id = ?", id)
        return id
    }
}
