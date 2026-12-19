package it.polito.wa2.group8.notifications.messaging.consumer

import it.polito.wa2.group8.notifications.correlation.CorrelationId
import it.polito.wa2.group8.notifications.messaging.dto.TicketsIssuedMessage
import it.polito.wa2.group8.notifications.service.InvalidEventException
import it.polito.wa2.group8.notifications.service.TicketsIssuedHandler
import org.slf4j.LoggerFactory
import org.springframework.amqp.core.Message
import org.springframework.amqp.rabbit.annotation.RabbitListener
import org.springframework.messaging.handler.annotation.Payload
import org.springframework.stereotype.Component

/**
 * Entry point of the TicketsIssued events.
 *
 * Kept thin on purpose: it only adapts the AMQP message to the handler. How a failure is
 * treated depends on how this method ends:
 *  - returns normally            -> the message is acknowledged and removed from the queue;
 *  - throws                      -> retried a few times (spring.rabbitmq.listener.simple.retry),
 *                                   then moved to the dead letter queue (RabbitConfig,
 *                                   deadLetterRecoverer). Never put back in this queue.
 * A body that is not valid JSON for TicketsIssuedMessage fails before this method is called,
 * during the conversion, and ends in the dead letter queue as well.
 *
 * The correlation id of the event is in every log line written while the event is handled.
 */
@Component
class TicketsIssuedListener(
    private val ticketsIssuedHandler: TicketsIssuedHandler,
) {

    private val logger = LoggerFactory.getLogger(TicketsIssuedListener::class.java)

    @RabbitListener(queues = ["\${notifications.messaging.tickets-issued-queue}"])
    fun onTicketsIssued(@Payload event: TicketsIssuedMessage, message: Message) {
        val correlationId = CorrelationId.orNew(event.correlationId)
        CorrelationId.with(correlationId) {
            try {
                ticketsIssuedHandler.handle(
                    event = event,
                    rawPayload = String(message.body, Charsets.UTF_8),
                    amqpMessageId = message.messageProperties.messageId,
                    correlationId = correlationId,
                )
            } catch (e: Exception) {
                // Logged here because the retries and the move to the dead letter queue happen
                // outside this method, without the correlation id. Only our own errors are
                // written in full: a database error can quote the values of the row, i.e. the
                // customer's data. The full error is in the headers of the dead letter.
                val reason = if (e is InvalidEventException) e.message else e.javaClass.simpleName
                logger.warn(
                    "TicketsIssued not handled: eventId={}, orderId={}, {}",
                    event.eventId, event.data.orderId, reason,
                )
                throw e
            }
        }
    }
}
