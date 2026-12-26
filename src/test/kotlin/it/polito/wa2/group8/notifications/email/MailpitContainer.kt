package it.polito.wa2.group8.notifications.email

import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * A real Mailpit, started in Docker for the tests: it accepts emails over SMTP like any mail
 * server, and its HTTP API lets a test read back what has actually been received.
 * Same version as docker-compose.yaml.
 */
class MailpitContainer : GenericContainer<MailpitContainer>("axllent/mailpit:v1.33.1") {

    private val http = HttpClient.newHttpClient()
    private val json = JsonMapper.builder().build()

    init {
        withExposedPorts(SMTP_PORT, API_PORT)
        withEnv("MP_SMTP_DISABLE_RDNS", "true") // as in docker-compose.yaml
        waitingFor(Wait.forHttp("/readyz").forPort(API_PORT))
    }

    val smtpPort: Int get() = getMappedPort(SMTP_PORT)

    /** Every email received so far, complete (From, To, Subject, Text, MessageID). */
    fun receivedEmails(): List<JsonNode> =
        json.readTree(call("GET", "/api/v1/messages")).get("messages").toList()
            .map { json.readTree(call("GET", "/api/v1/message/${it.get("ID").asString()}")) }

    fun deleteAll() {
        call("DELETE", "/api/v1/messages")
    }

    /** The bytes of an attachment: [email] as returned by [receivedEmails], [partId] from its "Attachments". */
    fun attachment(email: JsonNode, partId: String): ByteArray =
        send("GET", "/api/v1/message/${email.get("ID").asString()}/part/$partId", HttpResponse.BodyHandlers.ofByteArray())

    private fun call(method: String, path: String): String =
        send(method, path, HttpResponse.BodyHandlers.ofString())

    private fun <T> send(method: String, path: String, bodyHandler: HttpResponse.BodyHandler<T>): T {
        val request = HttpRequest.newBuilder(URI.create("http://$host:${getMappedPort(API_PORT)}$path"))
            .method(method, HttpRequest.BodyPublishers.noBody())
            .build()
        val response = http.send(request, bodyHandler)
        check(response.statusCode() == 200) { "Mailpit $method $path: ${response.statusCode()}" }
        return response.body()
    }

    companion object {
        private const val SMTP_PORT = 1025
        private const val API_PORT = 8025
    }
}
