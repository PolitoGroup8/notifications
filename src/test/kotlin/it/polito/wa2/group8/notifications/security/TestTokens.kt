package it.polito.wa2.group8.notifications.security

import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.PlainJWT
import com.nimbusds.jwt.SignedJWT
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Instant
import java.util.Date
import java.util.UUID

/** Plays the part of Keycloak in the tests: signs the tokens and publishes the public key. */
object TestTokens {

    const val ISSUER = "http://keycloak.test/realms/ticketing"

    private val key: RSAKey = RSAKeyGenerator(2048).keyID("test-key").generate()

    /** Same id as the real key, but not published: only the signature gives it away. */
    val forgedKey: RSAKey = RSAKeyGenerator(2048).keyID("test-key").generate()
    val unknownKey: RSAKey = RSAKeyGenerator(2048).keyID("unknown-key").generate()

    private val server: HttpServer =
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/certs") { exchange ->
                val body = JWKSet(key).toString().toByteArray() // public part only
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }

    val jwkSetUri = "http://localhost:${server.address.port}/certs"

    fun token(
        role: String?,
        userId: UUID = UUID.randomUUID(),
        issuer: String = ISSUER,
        audience: String = "ticketing-api",
        expiresAt: Instant = Instant.now().plusSeconds(300),
        signedWith: RSAKey = key,
    ): String =
        SignedJWT(
            JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).keyID(signedWith.keyID).build(),
            claims(role, userId, issuer, audience, expiresAt),
        ).apply { sign(RSASSASigner(signedWith)) }.serialize()

    /** Declares "alg": "none" and has no signature. */
    fun unsignedToken(role: String): String =
        PlainJWT(claims(role, UUID.randomUUID(), ISSUER, "ticketing-api", Instant.now().plusSeconds(300))).serialize()

    private fun claims(role: String?, userId: UUID, issuer: String, audience: String, expiresAt: Instant) =
        JWTClaimsSet.Builder()
            .issuer(issuer)
            .audience(audience)
            .subject(userId.toString())
            .issueTime(Date.from(expiresAt.minusSeconds(300)))
            .expirationTime(Date.from(expiresAt))
            .claim("realm_access", mapOf("roles" to listOfNotNull(role)))
            .build()
}
