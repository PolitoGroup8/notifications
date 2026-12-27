package it.polito.wa2.group8.notifications.messaging.config

import org.springframework.amqp.core.Binding
import org.springframework.amqp.core.BindingBuilder
import org.springframework.amqp.core.DirectExchange
import org.springframework.amqp.core.Queue
import org.springframework.amqp.core.QueueBuilder
import org.springframework.amqp.rabbit.core.RabbitTemplate
import org.springframework.amqp.rabbit.retry.MessageRecoverer
import org.springframework.amqp.rabbit.retry.RepublishMessageRecoverer
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter
import org.springframework.amqp.support.converter.MessageConverter
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import tools.jackson.databind.json.JsonMapper

/**
 * RabbitMQ topology of Notifications, declared from code: Spring's RabbitAdmin creates these
 * objects on the broker at the first connection, if they do not exist yet.
 *
 *   tickets-events (direct) --tickets.issued--> notifications.ticket-issued --> listener
 *                                                                                  |
 *                                                     given up (deadLetterRecoverer) |
 *                                                                                  v
 *   notifications.ticket-issued.dlq <------------------------- notifications.dlx (direct)
 *
 * The exchange, the queue and the binding are also declared by Tickets (src/rabbitmq.rs) and by
 * the rabbitMQ repository (definitions.json), so whoever starts first creates them and no event
 * is lost if Tickets publishes before Notifications has ever run. Declaring is idempotent as
 * long as everyone uses the same name, type, durability and arguments: otherwise RabbitMQ
 * refuses the declaration (PRECONDITION_FAILED) and the objects after it are not created, the
 * dead letter queue included. E.g. a broker that still has tickets-events as a topic exchange:
 * delete the exchange and restart Notifications.
 */
@Configuration
@EnableConfigurationProperties(MessagingProperties::class)
class RabbitConfig(
    private val properties: MessagingProperties,
) {

    /**
     * JSON <-> Kotlin objects for @RabbitListener parameters, using the JsonMapper configured
     * by Spring Boot (with the Kotlin module). Without it, a listener could only receive
     * String or ByteArray.
     */
    @Bean
    fun messageConverter(jsonMapper: JsonMapper): MessageConverter =
        JacksonJsonMessageConverter(jsonMapper)

    // ---- Tickets -> Notifications ----

    @Bean
    fun ticketsExchange(): DirectExchange =
        DirectExchange(properties.ticketsExchange, true, false)

    /**
     * Durable queue (RabbitMQ 4 refuses transient non-exclusive queues), WITHOUT arguments:
     * Tickets and definitions.json declare it without, and the declarations must be equal.
     * So the dead letters are not configured here (x-dead-letter-exchange), but in
     * [deadLetterRecoverer].
     */
    @Bean
    fun ticketsIssuedQueue(): Queue =
        QueueBuilder.durable(properties.ticketsIssuedQueue).build()

    @Bean
    fun ticketsIssuedBinding(): Binding =
        BindingBuilder.bind(ticketsIssuedQueue())
            .to(ticketsExchange())
            .with(properties.ticketsIssuedRoutingKey)

    // ---- Dead letters ----

    /**
     * What to do with a message that still fails after the retries of the listener
     * (spring.rabbitmq.listener.simple.retry): publish it to the dead letter exchange, with the
     * error in the x-exception-* headers; the original is then acknowledged. Spring Boot uses
     * this bean instead of its default, which rejects the message: the queue has no dead letter
     * exchange of its own, so a rejected message would be deleted.
     */
    @Bean
    fun deadLetterRecoverer(rabbitTemplate: RabbitTemplate): MessageRecoverer =
        RepublishMessageRecoverer(rabbitTemplate, properties.deadLetterExchange, properties.ticketsIssuedDlq)

    @Bean
    fun deadLetterExchange(): DirectExchange =
        DirectExchange(properties.deadLetterExchange, true, false)

    @Bean
    fun ticketsIssuedDlq(): Queue =
        QueueBuilder.durable(properties.ticketsIssuedDlq).build()

    @Bean
    fun ticketsIssuedDlqBinding(): Binding =
        BindingBuilder.bind(ticketsIssuedDlq())
            .to(deadLetterExchange())
            .with(properties.ticketsIssuedDlq)
}
