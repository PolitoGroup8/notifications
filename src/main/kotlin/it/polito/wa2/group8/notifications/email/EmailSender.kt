package it.polito.wa2.group8.notifications.email

import java.util.UUID

/**
 * An email to deliver now.
 *
 * @property id the email_notifications row id. A real sender should use it as Message-ID:
 *              if the same email is ever delivered twice (crash between sending and marking
 *              it SENT), the two copies are recognisable as the same message.
 * @property attachments files attached to the email (the tickets PDF), empty if none.
 */
data class OutgoingEmail(
    val id: UUID,
    val recipient: String,
    val subject: String,
    val body: String,
    val attachments: List<EmailAttachment> = emptyList(),
)

/**
 * A file attached to an email, already in memory.
 * Not a data class: equality and toString of a data class would use the array reference and
 * print the bytes; toString here shows only name, type and size.
 */
class EmailAttachment(
    val filename: String,
    val contentType: String,
    val content: ByteArray,
) {
    override fun toString() = "$filename ($contentType, ${content.size} bytes)"
}

/**
 * Delivers an email. The sending job only knows this interface, so the way emails leave
 * the service (log, SMTP/Mailpit) can change without touching it.
 *
 * Contract: return normally if the email was handed over, throw any exception if it was
 * not. The job then records the error and schedules a new attempt.
 */
interface EmailSender {
    fun send(email: OutgoingEmail)
}
