package it.polito.wa2.group8.notifications.security

import jakarta.servlet.DispatcherType
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.AccessDeniedHandler
import org.springframework.security.web.util.matcher.DispatcherTypeRequestMatcher
import org.springframework.web.servlet.HandlerExceptionResolver

/**
 * Who can call each endpoint: the Notifications table of the role by endpoint matrix (M4).
 * Only the health check is open: Notifications gets its work from RabbitMQ, not from HTTP.
 *
 * Tokens are verified before these rules, with the settings in application.yaml: signature,
 * issuer, audience and expiry.
 */
@Configuration
class SecurityConfig(
    @Qualifier("handlerExceptionResolver") private val exceptions: HandlerExceptionResolver,
) {

    @Bean
    fun securityFilterChain(http: HttpSecurity): SecurityFilterChain {
        http {
            authorizeHttpRequests {
                authorize(HttpMethod.GET, "/api/v1/health", permitAll)

                // Tomcat's internal step that writes the body of an error (e.g. 500): if closed,
                // the caller would get 401 or 403 instead of the real error.
                authorize(DispatcherTypeRequestMatcher(DispatcherType.ERROR), permitAll)

                // A new endpoint stays closed until it has its own rule above. For a rule on
                // roles, the roles must first be read from the token: see SecurityConfig of Sales.
                authorize(anyRequest, denyAll)
            }
            oauth2ResourceServer {
                jwt { }
                authenticationEntryPoint = unauthenticated
            }
            exceptionHandling {
                authenticationEntryPoint = unauthenticated
                accessDeniedHandler = forbidden
            }
            sessionManagement { sessionCreationPolicy = SessionCreationPolicy.STATELESS }
            // The token travels in a header that browsers never add by themselves: no cookies, no CSRF.
            csrf { disable() }
            headers { contentSecurityPolicy { policyDirectives = "default-src 'none'; frame-ancestors 'none'" } }
        }
        return http.build()
    }

    // These errors come before the controllers: SecurityExceptionHandler writes their body.
    private val unauthenticated = AuthenticationEntryPoint { request, response, ex ->
        exceptions.resolveException(request, response, null, ex)
    }
    private val forbidden = AccessDeniedHandler { request, response, ex ->
        exceptions.resolveException(request, response, null, ex)
    }
}
