package it.polito.wa2.group8.sales

import it.polito.wa2.group8.sales.security.TestTokens
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.containers.RabbitMQContainer

/**
 * Base class for all integration tests.
 *
 * Starts Postgres and RabbitMQ once per test suite (Singleton containers pattern).
 * Flyway runs automatically on the fresh Postgres, applying only db/migration (no seed).
 *
 * Usage:
 *   class MyServiceIT : IntegrationTestBase() { ... }
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("integration-test")
abstract class IntegrationTestBase {

    companion object {

        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("sales_test")
            .withUsername("test")
            .withPassword("test")

        @JvmStatic
        val rabbit: RabbitMQContainer = RabbitMQContainer("rabbitmq:3-management-alpine")

        init {
            postgres.start()
            rabbit.start()
        }

        @DynamicPropertySource
        @JvmStatic
        fun overrideProperties(registry: DynamicPropertyRegistry) {
            // Postgres
            registry.add("spring.datasource.url", postgres::getJdbcUrl)
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
            // RabbitMQ
            registry.add("spring.rabbitmq.host", rabbit::getHost)
            registry.add("spring.rabbitmq.port") { rabbit.amqpPort }
            registry.add("spring.rabbitmq.username", rabbit::getAdminUsername)
            registry.add("spring.rabbitmq.password", rabbit::getAdminPassword)
            // Keycloak
            registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri") { TestTokens.ISSUER }
            registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri") { TestTokens.jwkSetUri }
        }
    }
}
