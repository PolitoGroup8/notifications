package it.polito.wa2.group8.notifications.email

import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.core.io.ByteArrayResource
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.mail.javamail.MimeMessageHelper
import org.springframework.stereotype.Component

/**
 * Sends the email through an SMTP server: Mailpit in development, a real one (e.g. Gmail)
 * by changing only the configuration (spring.mail.*).
 *
 * Active when notifications.email.sender = smtp; otherwise LoggingEmailSender is used.
 *
 * Any failure (server down, login refused, address rejected) is thrown as a MailException:
 * EmailDispatcher catches it and schedules a new attempt, so nothing is handled here.
 * send() returns when the server has accepted the email, which does not prove that it has
 * reached the mailbox: a later delivery failure is reported by the server to the sender address.
 */
@Component
@ConditionalOnProperty(name = ["notifications.email.sender"], havingValue = "smtp")
class SmtpEmailSender(
    private val mailSender: JavaMailSender,
    @Value("\${notifications.email.from}") private val from: String,
) : EmailSender {

    override fun send(email: OutgoingEmail) {
        val message = mailSender.createMimeMessage()

        // UTF-8, so accented letters in the subject and in the body are not corrupted.
        // multipart only with attachments: text + one part per file (multipart/mixed).
        MimeMessageHelper(message, email.attachments.isNotEmpty(), Charsets.UTF_8.name()).apply {
            setFrom(from)
            setTo(email.recipient)
            setSubject(email.subject)
            setText(email.body)
            email.attachments.forEach { addAttachment(it.filename, ByteArrayResource(it.content), it.contentType) }
        }

        // The same on every attempt: if an email is ever sent twice, the two copies are
        // recognisable as the same message. JavaMailSender keeps a Message-ID already set.
        message.setHeader("Message-ID", messageId(email))

        mailSender.send(message)
    }

    private fun messageId(email: OutgoingEmail): String =
        "<${email.id}@${from.substringAfterLast('@')}>"
}
