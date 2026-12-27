package it.polito.wa2.group8.notifications.messaging.consumer

import it.polito.wa2.group8.notifications.TestcontainersConfiguration
import it.polito.wa2.group8.notifications.db.EmailStatus
import it.polito.wa2.group8.notifications.messaging.config.MessagingProperties
import it.polito.wa2.group8.notifications.messaging.dto.TicketsIssuedData
import it.polito.wa2.group8.notifications.messaging.dto.TicketsIssuedMessage
import it.polito.wa2.group8.notifications.pdf.PdfTicket
import it.polito.wa2.group8.notifications.pdf.TicketsPdfContent
import it.polito.wa2.group8.notifications.repository.EmailNotificationsRepository
import it.polito.wa2.group8.notifications.repository.IncomingMessagesRepository
import it.polito.wa2.group8.notifications.service.InvalidEventException
import it.polito.wa2.group8.notifications.service.TicketsIssuedHandler
import org.awaitility.kotlin.atMost
import org.awaitility.kotlin.await
import org.awaitility.kotlin.untilAsserted
import org.awaitility.kotlin.untilNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.amqp.core.AmqpAdmin
import org.springframework.amqp.core.Message
import org.springframework.amqp.core.MessageBuilder
import org.springframework.amqp.core.MessageProperties
import org.springframework.amqp.rabbit.core.RabbitTemplate
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end test of the consumer against real RabbitMQ and PostgreSQL (Testcontainers):
 * the test plays the role of Tickets and publishes TicketsIssued on the Tickets exchange,
 * exactly as Tickets will do, then checks the database and the dead letter queue.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class)
@ExtendWith(OutputCaptureExtension::class)
class TicketsIssuedListenerTest {

    @Autowired private lateinit var rabbitTemplate: RabbitTemplate
    @Autowired private lateinit var amqpAdmin: AmqpAdmin
    @Autowired private lateinit var properties: MessagingProperties
    @Autowired private lateinit var emailNotificationsRepository: EmailNotificationsRepository
    @Autowired private lateinit var incomingMessagesRepository: IncomingMessagesRepository
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var ticketsIssuedHandler: TicketsIssuedHandler
    @Autowired private lateinit var jsonMapper: JsonMapper

    private val timeout = Duration.ofSeconds(10)

    @BeforeEach
    fun cleanState() {
        jdbc.update("DELETE FROM email_notifications")
        jdbc.update("DELETE FROM incoming_messages")
        amqpAdmin.purgeQueue(properties.ticketsIssuedDlq, false)
    }

    @Test
    fun `a TICKETS_ISSUED event creates one PENDING email`() {
        publish(ticketsIssuedJson(eventId = "evt-1", orderId = "ord-1"))

        await atMost timeout untilAsserted {
            assertEquals(1, emailNotificationsRepository.count())
        }
        val email = emailNotificationsRepository.findByOrderId("ord-1").single()
        assertEquals("mario@example.com", email.recipient)
        assertEquals("I tuoi biglietti per Concerto X", email.subject)
        assertTrue(email.body.startsWith("Ciao Mario Rossi,"))
        assertTrue("Data: 05/12/2026 20:30" in email.body)
        assertTrue("Luogo: Teatro Y, Torino" in email.body)
        assertTrue("- settore Platea, posto E14" in email.body)
        assertEquals(EmailStatus.PENDING, email.status)
        assertEquals(0, email.attempts)
        assertEquals(1, incomingMessagesRepository.count())

        // What the sending job needs to build the PDF: the QR key, not the image.
        val pdf = jsonMapper.readValue(email.ticketsPdf, TicketsPdfContent::class.java)
        assertEquals("ord-1", pdf.orderId)
        assertEquals("Concerto X", pdf.event?.title)
        assertEquals(PdfTicket("tkt-1", "tickets/tkt-1/qr.png", "E14", "Platea"), pdf.tickets.single())
    }

    @Test
    fun `the correlation id of the event is stored with the email and written in the logs`(output: CapturedOutput) {
        publish(ticketsIssuedJson(eventId = "evt-corr", orderId = "ord-corr", correlationId = "corr-buy-1"))

        await atMost timeout untilAsserted {
            assertEquals("corr-buy-1", emailNotificationsRepository.findByOrderId("ord-corr").single().correlationId)
        }
        await atMost timeout untilAsserted {
            val line = output.lines().single { "accepted: eventId=evt-corr" in it }
            assertTrue("[corr-buy-1]" in line)
        }
        assertFalse("mario@example.com" in output.all, "no personal data in the logs")
    }

    @Test
    fun `without a correlation id a new one is created`() {
        publish(ticketsIssuedJson(eventId = "evt-no-corr", orderId = "ord-no-corr"))

        await atMost timeout untilAsserted {
            UUID.fromString(emailNotificationsRepository.findByOrderId("ord-no-corr").single().correlationId)
        }
    }

    @Test
    fun `an event that is refused is logged with its correlation id`(output: CapturedOutput) {
        publish(ticketsIssuedJson(eventId = "evt-refused", orderId = "ord-refused", version = 2, correlationId = "corr-refused"))

        assertDeadLettered()
        val line = output.lines().first { "not handled: eventId=evt-refused" in it }
        assertTrue("[corr-refused]" in line && "Unsupported TicketsIssued version 2" in line)
    }

    @Test
    fun `a ticket without its QR key ends in the dead letter queue`() {
        publish(ticketsIssuedJson(eventId = "evt-no-qr", orderId = "ord-no-qr", qrObjectKey = null))

        assertDeadLettered()
    }

    @Test
    fun `customerName is optional, as Tickets omits it when unknown`() {
        publish(ticketsIssuedJson(eventId = "evt-no-name", orderId = "ord-no-name", customerName = null))

        await atMost timeout untilAsserted {
            assertEquals(1, emailNotificationsRepository.findByOrderId("ord-no-name").size)
        }
        assertTrue(emailNotificationsRepository.findByOrderId("ord-no-name").single().body.startsWith("Ciao,"))
    }

    @Test
    fun `another event type ends in the dead letter queue`() {
        // e.g. the old provisional name: only TICKETS_ISSUED is accepted on this queue
        publish(ticketsIssuedJson(eventId = "evt-old-type", orderId = "ord-old-type", type = "TicketsIssued"))

        assertDeadLettered()
    }

    @Test
    fun `the same event delivered twice creates only one email`() {
        val event = ticketsIssuedJson(eventId = "evt-dup", orderId = "ord-dup")
        publish(event)
        publish(event)
        // The listener consumes one message at a time, in order: once this later event is
        // processed, the duplicate has been processed too.
        publish(ticketsIssuedJson(eventId = "evt-after", orderId = "ord-after"))

        await atMost timeout untilAsserted {
            assertEquals(1, emailNotificationsRepository.findByOrderId("ord-after").size)
        }
        assertEquals(1, emailNotificationsRepository.findByOrderId("ord-dup").size)
        assertEquals(2, incomingMessagesRepository.count())
    }

    @Test
    fun `two different events for the same order create only one email`() {
        publish(ticketsIssuedJson(eventId = "evt-first", orderId = "ord-same"))
        publish(ticketsIssuedJson(eventId = "evt-second", orderId = "ord-same"))
        publish(ticketsIssuedJson(eventId = "evt-after", orderId = "ord-after"))

        await atMost timeout untilAsserted {
            assertEquals(1, emailNotificationsRepository.findByOrderId("ord-after").size)
        }
        // Both events are recorded (a redelivery of either is recognised), but the order
        // has a single email, the one created by the first event.
        assertEquals(3, incomingMessagesRepository.count())
        assertEquals(1, emailNotificationsRepository.findByOrderId("ord-same").size)
        val sourceEvent = jdbc.queryForObject(
            """
            SELECT m.external_message_id
            FROM email_notifications e JOIN incoming_messages m ON m.id = e.incoming_message_id
            WHERE e.order_id = 'ord-same'
            """.trimIndent(),
            String::class.java,
        )
        assertEquals("evt-first", sourceEvent)
    }

    @Test
    fun `without eventId the AMQP message-id is the deduplication key`() {
        val event = ticketsIssuedJson(eventId = null, orderId = "ord-no-event-id")
        publish(event, amqpMessageId = "amqp-msg-1")
        publish(event, amqpMessageId = "amqp-msg-1")
        publish(ticketsIssuedJson(eventId = "evt-after", orderId = "ord-after"))

        await atMost timeout untilAsserted {
            assertEquals(1, emailNotificationsRepository.findByOrderId("ord-after").size)
        }
        assertEquals(1, emailNotificationsRepository.findByOrderId("ord-no-event-id").size)
    }

    @Test
    fun `a body that is not valid JSON ends in the dead letter queue`() {
        publish("this is not json")

        assertDeadLettered()
    }

    @Test
    fun `an unsupported version ends in the dead letter queue`() {
        publish(ticketsIssuedJson(eventId = "evt-v2", orderId = "ord-v2", version = 2))

        assertDeadLettered()
    }

    @Test
    fun `an invalid customer email ends in the dead letter queue`() {
        publish(ticketsIssuedJson(eventId = "evt-bad-mail", orderId = "ord-bad-mail", email = "not-an-email"))

        assertDeadLettered()
    }

    @Test
    fun `an email longer than the recipient column is rejected as invalid data`() {
        // 64 + 1 + 190 = 255 characters: well-formed, but longer than varchar(254).
        val tooLong = "a".repeat(64) + "@" + "b".repeat(186) + ".com"
        assertEquals(255, tooLong.length)
        val event = TicketsIssuedMessage(
            eventId = "evt-long-mail",
            type = "TICKETS_ISSUED",
            version = 1,
            data = TicketsIssuedData(orderId = "ord-long-mail", customerEmail = tooLong),
        )

        // Called directly: it must fail as InvalidEventException (not retried, straight to the
        // DLQ), not as a database error on the insert (retried as if it were temporary).
        assertFailsWith<InvalidEventException> {
            ticketsIssuedHandler.handle(event, rawPayload = "{}", amqpMessageId = null, correlationId = "corr-1")
        }
        assertEquals(0, incomingMessagesRepository.count())
    }

    @Test
    fun `the queue is declared exactly as Tickets and the rabbitMQ repository declare it`() {
        assertEquals("notifications.ticket-issued", properties.ticketsIssuedQueue)

        // Durable, no arguments. If our queue had different arguments, RabbitMQ would refuse this
        // declaration (PRECONDITION_FAILED) and the call would throw: in the real system it would
        // be the service that starts second to fail.
        rabbitTemplate.execute { channel ->
            channel.queueDeclare(properties.ticketsIssuedQueue, true, false, false, emptyMap())
        }
    }

    /** The message reaches the DLQ with the reason, and nothing was written to the database. */
    private fun assertDeadLettered() {
        val dead: Message = await atMost timeout untilNotNull {
            rabbitTemplate.receive(properties.ticketsIssuedDlq, 200)
        }
        assertTrue(dead.body.isNotEmpty())
        assertNotNull(dead.messageProperties.headers["x-exception-message"])
        assertEquals(0, emailNotificationsRepository.count())
        assertEquals(0, incomingMessagesRepository.count())
    }

    private fun publish(json: String, amqpMessageId: String? = null) {
        val builder = MessageBuilder.withBody(json.toByteArray(Charsets.UTF_8))
            .setContentType(MessageProperties.CONTENT_TYPE_JSON)
        if (amqpMessageId != null) builder.setMessageId(amqpMessageId)
        rabbitTemplate.send(properties.ticketsExchange, properties.ticketsIssuedRoutingKey, builder.build())
    }

    /** A TICKETS_ISSUED event in the format published by Tickets (src/events.rs). */
    private fun ticketsIssuedJson(
        eventId: String?,
        orderId: String,
        type: String = "TICKETS_ISSUED",
        version: Int = 1,
        email: String = "mario@example.com",
        customerName: String? = "Mario Rossi",
        qrObjectKey: String? = "tickets/tkt-1/qr.png",
        correlationId: String? = null,
    ): String {
        val eventIdField = if (eventId != null) "\"eventId\": \"$eventId\"," else ""
        // Tickets adds customerName only when it is known
        val customerNameField = if (customerName != null) "\"customerName\": \"$customerName\"," else ""
        val correlationIdField = if (correlationId != null) "\"correlationId\": \"$correlationId\"," else ""
        val qrObjectKeyField = if (qrObjectKey != null) "\"qrObjectKey\": \"$qrObjectKey\"," else ""
        return """
            {
              $eventIdField
              $correlationIdField
              "type": "$type",
              "version": $version,
              "producer": "tickets",
              "occurredAt": "2026-11-20T18:42:09Z",
              "data": {
                "orderId": "$orderId",
                "customerEmail": "$email",
                $customerNameField
                "event": {
                  "eventTitle": "Concerto X",
                  "startsAt": "2026-12-05T19:30:00Z",
                  "venueName": "Teatro Y",
                  "venueCity": "Torino"
                },
                "tickets": [
                  { "ticketId": "tkt-1", $qrObjectKeyField
                    "seatLabel": "E14", "sector": "Platea" }
                ],
                "someFutureField": "ignored by the tolerant reader"
              }
            }
        """.trimIndent()
    }
}
