package it.polito.wa2.group8.sales.security

import jakarta.servlet.DispatcherType
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.AccessDeniedHandler
import org.springframework.security.web.util.matcher.DispatcherTypeRequestMatcher
import org.springframework.web.servlet.HandlerExceptionResolver

/**
 * Who can call each endpoint: the Sales table of the role by endpoint matrix (M4).
 *
 * The token is verified before these rules, with the settings in application.yaml: signature,
 * issuer, audience and expiry. Whether a hold or an order belongs to the caller is not decided
 * here but in the queries, which filter by customer and find nothing (404) if it does not.
 */
@Configuration
class SecurityConfig(
    @Qualifier("handlerExceptionResolver") private val exceptions: HandlerExceptionResolver,
) {

    @Bean
    fun securityFilterChain(http: HttpSecurity): SecurityFilterChain {
        http {
            authorizeHttpRequests {
                // The first matching rule wins.
                authorize(
                    HttpMethod.GET, "/api/v1/sessions/*/seats/availability",
                    hasAnyRole("CUSTOMER", "ORGANIZER", "GATE_STAFF"),
                )
                authorize(HttpMethod.POST, "/api/v1/sessions/*/holds", hasRole("CUSTOMER"))
                authorize(HttpMethod.GET, "/api/v1/holds/*", hasRole("CUSTOMER"))
                authorize(HttpMethod.DELETE, "/api/v1/holds/*", hasRole("CUSTOMER"))

                // In the matrix, controllers still to be written.
                authorize(HttpMethod.POST, "/api/v1/orders", hasRole("CUSTOMER"))
                authorize(HttpMethod.GET, "/api/v1/orders", hasRole("CUSTOMER"))
                authorize(HttpMethod.GET, "/api/v1/orders/*", hasRole("CUSTOMER"))
                authorize(HttpMethod.POST, "/api/v1/orders/*/payments", hasRole("CUSTOMER"))

                // Tomcat's internal step that writes the body of an error (404, 500...): if closed,
                // the caller would get 401 or 403 instead of the real error.
                authorize(DispatcherTypeRequestMatcher(DispatcherType.ERROR), permitAll)

                // A new endpoint stays closed until it has its own rule above.
                authorize(anyRequest, denyAll)
            }
            oauth2ResourceServer {
                jwt { jwtAuthenticationConverter = rolesFromKeycloak() }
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

    /** Keycloak lists the roles in realm_access.roles, where Spring does not look by itself. */
    private fun rolesFromKeycloak() = JwtAuthenticationConverter().apply {
        setJwtGrantedAuthoritiesConverter { jwt ->
            val roles = jwt.getClaimAsMap("realm_access")?.get("roles") as? List<*>
            roles.orEmpty().map { SimpleGrantedAuthority("ROLE_$it") }
        }
    }

    // These errors come before the controllers: SalesExceptionHandler writes them like all the others.
    private val unauthenticated = AuthenticationEntryPoint { request, response, ex ->
        exceptions.resolveException(request, response, null, ex)
    }
    private val forbidden = AccessDeniedHandler { request, response, ex ->
        exceptions.resolveException(request, response, null, ex)
    }
}
