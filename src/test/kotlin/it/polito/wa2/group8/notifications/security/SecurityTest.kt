package it.polito.wa2.group8.notifications.security

import it.polito.wa2.group8.notifications.TestcontainersConfiguration
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.NullSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.core.env.Environment
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import kotlin.test.assertEquals

/**
 * The Notifications table of the role by endpoint matrix (M4), with real HTTP requests and signed
 * tokens: everything is as in production except the key, which is of the test.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class)
class SecurityTest {

    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun keycloak(registry: DynamicPropertyRegistry) {
            registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri") { TestTokens.ISSUER }
            registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri") { TestTokens.jwkSetUri }
        }
    }

    @Autowired private lateinit var environment: Environment
    @Autowired private lateinit var jsonMapper: JsonMapper

    private fun call(method: String, path: String, token: String?): HttpResponse<String> {
        val port = environment.getRequiredProperty("local.server.port")
        val request = HttpRequest.newBuilder(URI.create("http://localhost:$port$path"))
            .method(method, HttpRequest.BodyPublishers.noBody())
            .apply { if (token != null) header("Authorization", "Bearer $token") }
            .build()
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
    }

    private fun assertProblem(status: Int, code: String, response: HttpResponse<String>) {
        assertEquals(status, response.statusCode(), response.body())
        assertEquals("application/problem+json", response.headers().firstValue("Content-Type").orElse(null))
        assertEquals(code, jsonMapper.readTree(response.body())["code"].asString())
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = ["CUSTOMER", "ORGANIZER", "GATE_STAFF"])
    fun `the health check is open to everybody`(role: String?) {
        assertEquals(200, call("GET", "/api/v1/health", role?.let { TestTokens.token(it) }).statusCode())
    }

    // The second is in the contract of the M2 but does not exist: Tickets sends an event instead.
    @ParameterizedTest(name = "{0} {1}")
    @CsvSource(
        "POST, /api/v1/health",
        "POST, /api/v1/notifications/email",
        "GET,  /api/v1/not-in-the-matrix",
        "GET,  /",
        "GET,  /error",
    )
    fun `everything else is closed`(method: String, path: String) {
        val anonymous = call(method, path, null)
        assertProblem(401, "unauthenticated", anonymous)
        assertEquals("Bearer", anonymous.headers().firstValue("WWW-Authenticate").orElse(null))

        for (role in listOf("CUSTOMER", "ORGANIZER", "GATE_STAFF")) {
            assertProblem(403, "forbidden", call(method, path, TestTokens.token(role)))
        }
    }

    /** 401, and not the 403 of a valid token: the token itself is refused. */
    @ParameterizedTest
    @ValueSource(
        strings = ["expired", "wrong issuer", "wrong audience", "forged signature", "unknown key", "alg none", "garbage"]
    )
    fun `a token that is not valid is refused`(problem: String) {
        val token = when (problem) {
            "expired" -> TestTokens.token("CUSTOMER", expiresAt = Instant.now().minusSeconds(120))
            "wrong issuer" -> TestTokens.token("CUSTOMER", issuer = "http://keycloak.test/realms/other")
            "wrong audience" -> TestTokens.token("CUSTOMER", audience = "other-api")
            "forged signature" -> TestTokens.token("CUSTOMER", signedWith = TestTokens.forgedKey)
            "unknown key" -> TestTokens.token("CUSTOMER", signedWith = TestTokens.unknownKey)
            "alg none" -> TestTokens.unsignedToken("CUSTOMER")
            else -> "garbage"
        }

        assertProblem(401, "unauthenticated", call("GET", "/api/v1/not-in-the-matrix", token))
    }
}
