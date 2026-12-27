package it.polito.wa2.group8.notifications.correlation

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.slf4j.MDC
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Unit test: no Spring, no Docker. */
class CorrelationIdTest {

    @Test
    fun `an acceptable id is kept`() {
        assertEquals("purchase-42_a.b", CorrelationId.orNew("purchase-42_a.b"))
    }

    @Test
    fun `a missing or unacceptable id is replaced by a new one`() {
        val tooLong = "a".repeat(CorrelationId.MAX_LENGTH + 1)
        listOf(null, "", " ", "two words", "x\nINFO a forged log line", tooLong).forEach {
            UUID.fromString(CorrelationId.orNew(it)) // throws if it is not a UUID
        }
    }

    @Test
    fun `the id is in the MDC only while the block runs, even if it fails`() {
        CorrelationId.with("corr-1") { assertEquals("corr-1", MDC.get(CorrelationId.MDC_KEY)) }
        assertNull(MDC.get(CorrelationId.MDC_KEY))

        assertThrows<IllegalStateException> { CorrelationId.with("corr-2") { error("failed") } }
        assertNull(MDC.get(CorrelationId.MDC_KEY))
    }
}
