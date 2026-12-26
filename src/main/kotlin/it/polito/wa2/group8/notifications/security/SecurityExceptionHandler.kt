package it.polito.wa2.group8.notifications.security

import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.AuthenticationException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import java.net.URI

/** The requests refused by [SecurityConfig], as RFC 9457 problems with the same codes as Sales. */
@RestControllerAdvice
class SecurityExceptionHandler {

    /** Token missing, expired or not valid. */
    @ExceptionHandler(AuthenticationException::class)
    fun unauthenticated(): ResponseEntity<ProblemDetail> =
        ResponseEntity.status(HttpStatus.UNAUTHORIZED)
            .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
            .contentType(MediaType.APPLICATION_PROBLEM_JSON)
            .body(problem(HttpStatus.UNAUTHORIZED, "unauthenticated"))

    /** Valid token, but the endpoint is closed. */
    @ExceptionHandler(AccessDeniedException::class)
    fun forbidden(): ResponseEntity<ProblemDetail> =
        ResponseEntity.status(HttpStatus.FORBIDDEN)
            .contentType(MediaType.APPLICATION_PROBLEM_JSON)
            .body(problem(HttpStatus.FORBIDDEN, "forbidden"))

    private fun problem(status: HttpStatus, code: String) =
        ProblemDetail.forStatus(status).apply {
            type = URI.create("https://tickets.example.com/problems/$code")
            title = code
            setProperty("code", code)
        }
}
