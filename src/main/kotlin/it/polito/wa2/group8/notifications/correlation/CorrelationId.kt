package it.polito.wa2.group8.notifications.correlation

import org.slf4j.MDC
import java.util.UUID

/**
 * The correlation id: one value that follows a purchase through all the services (HTTP header
 * X-Correlation-Id, field correlationId of the events), so that searching for it in the logs of
 * every service shows the whole story of that purchase.
 *
 * It is not a deduplication key (that is eventId) and no decision depends on it: it is only
 * for reading the logs.
 *
 * Inside Notifications it travels in the MDC, a map that SLF4J keeps for each thread: every log
 * line written by that thread shows it (logging.pattern.correlation in application.yaml).
 * The MDC does not survive a change of thread or a restart, so for the sending job, which runs
 * later, the id is also stored with the email (email_notifications.correlation_id, V4).
 */
object CorrelationId {

    const val HEADER = "X-Correlation-Id"
    const val MDC_KEY = "correlationId"

    /** Same as the correlation_id column. */
    const val MAX_LENGTH = 100

    // The value comes from outside and is written in the logs: no spaces or line breaks, which
    // would let a crafted value imitate other log lines.
    private val VALID = Regex("[A-Za-z0-9._-]{1,$MAX_LENGTH}")

    /** The id received, or a new one if it is missing or not acceptable: from here on there is always one. */
    fun orNew(received: String?): String =
        received?.takeIf { VALID.matches(it) } ?: UUID.randomUUID().toString()

    /** Runs [block] with [id] in every log line of this thread, then removes it (threads are reused). */
    inline fun <T> with(id: String?, block: () -> T): T =
        if (id == null) block() else MDC.putCloseable(MDC_KEY, id).use { block() }
}
