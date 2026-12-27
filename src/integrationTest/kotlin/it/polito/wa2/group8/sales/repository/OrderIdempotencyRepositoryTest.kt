package it.polito.wa2.group8.sales.repository

import it.polito.wa2.group8.sales.IntegrationTestBase
import it.polito.wa2.group8.sales.domain.*
import it.polito.wa2.group8.sales.repositories.OrderIdempotencyRepository
import it.polito.wa2.group8.sales.repositories.StoredOrderCreation
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.IllegalTransactionStateException
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.OffsetDateTime
import java.util.UUID

class OrderIdempotencyRepositoryTest : IntegrationTestBase() {

    @Autowired
    lateinit var repo: OrderIdempotencyRepository

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Autowired
    lateinit var transactionManager: PlatformTransactionManager

    private lateinit var transaction: TransactionTemplate

    private val customerId = UUID.randomUUID()
    private val sessionId = UUID.randomUUID()
    private val catalogSessionId = UUID.randomUUID()
    private val eventId = UUID.randomUUID()

    private val key = UUID.randomUUID().toString()

    private val now = OffsetDateTime.parse(
        "2026-12-15T15:00:00Z"
    )

    private val request = OrderCreationRequest(
        holdId = UUID.randomUUID(),
        customerContact = CustomerContact(
            email = "anna@example.com",
            name = "Anna Rossi"
        )
    )

    @BeforeEach
    fun setUp() {

        transaction = TransactionTemplate(transactionManager).apply {
            propagationBehavior =
                TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }

        jdbc.update(
            """
        INSERT INTO sales_sessions (
            id,
            catalog_event_id,
            catalog_session_id,
            catalog_venue_id,
            catalog_event_name,
            catalog_session_start_at,
            catalog_sales_start_at,
            catalog_sales_end_at,
            catalog_max_tickets_per_order,
            catalog_venue_name,
            catalog_venue_city,
            snapshot_version
        ) VALUES (
            ?, ?, ?,
            gen_random_uuid(),
            'Concert',
            NOW() + INTERVAL '2 days',
            NOW() - INTERVAL '1 day',
            NOW() + INTERVAL '1 day',
            4,
            'Teatro',
            'Torino',
            1
        )
        """.trimIndent(),
            sessionId,
            eventId,
            catalogSessionId
        )
    }

    @AfterEach
    fun cleanUp() {

        jdbc.update(
            """
        DELETE FROM order_idempotency_keys
        WHERE order_id IN (
            SELECT id FROM orders
            WHERE sales_session_id = ?
        )
        """.trimIndent(),
            sessionId
        )

        jdbc.update(
            "DELETE FROM orders WHERE sales_session_id = ?",
            sessionId
        )

        jdbc.update(
            "DELETE FROM sales_sessions WHERE id = ?",
            sessionId
        )
    }

    private fun createTestOrder(
        createdAt: OffsetDateTime = now
    ): OrderCreationResult {

        val orderId = UUID.randomUUID()

        jdbc.update(
            """
        INSERT INTO orders (
            id,
            sales_session_id,
            customer_id,
            total_amount,
            currency,
            status,
            expires_at,
            created_at,
            customer_email,
            customer_name
        ) VALUES (
            ?, ?, ?,
            '50.00',
            'EUR',
            'PENDING_PAYMENT',
            ?, ?, ?, ?
        )
        """.trimIndent(),
            orderId,
            sessionId,
            customerId,
            createdAt.plusMinutes(10),
            createdAt,
            request.customerContact.email,
            request.customerContact.name
        )

        val price = OrderPrice(
            amount = "50.00",
            currency = "EUR"
        )

        return OrderCreationResult(
            orderId = orderId,
            eventId = eventId,
            sessionId = catalogSessionId,
            status = OrderStatus.PENDING_PAYMENT,
            customerContact = request.customerContact,
            lines = listOf(
                OrderCreationLine(
                    orderLineId = UUID.randomUUID(),
                    seatId = UUID.randomUUID(),
                    label = "A1",
                    sectorId = UUID.randomUUID(),
                    sector = "Platea",
                    price = price
                )
            ),
            total = price,
            createdAt = createdAt,
            paymentStartDeadline = createdAt.plusMinutes(10)
        )
    }

    private fun saveResponse(
        result: OrderCreationResult,
        at: OffsetDateTime = now,
        creationRequest: OrderCreationRequest = request
    ) {
        transaction.executeWithoutResult {

            assertTrue(repo.tryLock(customerId, key))

            val hash = repo.calculateRequestHash(
                creationRequest
            )

            repo.save(
                customerId = customerId,
                idempotencyKey = key,
                requestHash = hash,
                result = result,
                now = at
            )
        }
    }

    private fun findResponse(
        at: OffsetDateTime = now
    ): StoredOrderCreation? =
        transaction.execute {
            repo.findValid(
                customerId,
                key,
                at
            )
        }

    private fun countKeys(): Long =
        jdbc.queryForObject(
            """
        SELECT COUNT(*)
        FROM order_idempotency_keys
        WHERE customer_id = ?
          AND idempotency_key = ?
        """.trimIndent(),
            Long::class.java,
            customerId,
            key
        )!!

    @Test
    fun `repository requires an active transaction`() {

        assertThrows(
            IllegalTransactionStateException::class.java
        ) {
            repo.tryLock(customerId, key)
        }
    }

    @Test
    fun `same key cannot be locked by concurrent transactions`() {

        transaction.executeWithoutResult {

            assertTrue(repo.tryLock(customerId, key))

            val firstPid = jdbc.queryForObject(
                "SELECT pg_backend_pid()",
                Int::class.javaObjectType
            )

            transaction.executeWithoutResult {

                val secondPid = jdbc.queryForObject(
                    "SELECT pg_backend_pid()",
                    Int::class.javaObjectType
                )

                assertNotEquals(firstPid, secondPid)

                assertFalse(
                    repo.tryLock(customerId, key)
                )
            }
        }

        transaction.executeWithoutResult {

            assertTrue(
                repo.tryLock(customerId, key)
            )
        }
    }

    @Test
    fun `rollback releases advisory lock`() {

        transaction.executeWithoutResult { status ->

            assertTrue(repo.tryLock(customerId, key))

            transaction.executeWithoutResult {
                assertFalse(repo.tryLock(customerId, key))
            }

            status.setRollbackOnly()
        }

        transaction.executeWithoutResult {
            assertTrue(repo.tryLock(customerId, key))
        }
    }

    @Test
    fun `different customers and keys do not conflict`() {

        val otherCustomer = UUID.randomUUID()
        val otherKey = UUID.randomUUID().toString()

        transaction.executeWithoutResult {

            assertTrue(repo.tryLock(customerId, key))

            transaction.executeWithoutResult {

                assertTrue(
                    repo.tryLock(otherCustomer, key)
                )

                assertTrue(
                    repo.tryLock(customerId, otherKey)
                )

                assertFalse(
                    repo.tryLock(customerId, key)
                )
            }
        }
    }

    @Test
    fun `request hash is deterministic and sensitive to changes`() {

        transaction.executeWithoutResult {

            val original = repo.calculateRequestHash(request)

            val identical = repo.calculateRequestHash(
                request.copy()
            )

            val differentHold = repo.calculateRequestHash(
                request.copy(
                    holdId = UUID.randomUUID()
                )
            )

            val differentEmail = repo.calculateRequestHash(
                request.copy(
                    customerContact = request.customerContact.copy(
                        email = "luca@example.com"
                    )
                )
            )

            val differentName = repo.calculateRequestHash(
                request.copy(
                    customerContact = request.customerContact.copy(
                        name = "Luca Rossi"
                    )
                )
            )

            val missingName = repo.calculateRequestHash(
                request.copy(
                    customerContact = request.customerContact.copy(
                        name = null
                    )
                )
            )

            assertEquals(64, original.length)

            assertTrue(
                original.matches(Regex("[0-9a-f]{64}"))
            )

            assertEquals(original, identical)
            assertNotEquals(original, differentHold)
            assertNotEquals(original, differentEmail)
            assertNotEquals(original, differentName)
            assertNotEquals(original, missingName)
        }
    }

    @Test
    fun `stored response preserves original order details`() {

        val result = createTestOrder()

        saveResponse(result)

        val stored = requireNotNull(findResponse())

        val expectedHash = transaction.execute {
            repo.calculateRequestHash(request)
        }

        assertEquals(expectedHash, stored.requestHash)
        assertEquals(result, stored.result)
        assertEquals(1L, countKeys())

        val paymentIsNull = jdbc.queryForObject(
            """
        SELECT response_body -> 'payment' = 'null'::jsonb
        FROM order_idempotency_keys
        WHERE customer_id = ?
          AND idempotency_key = ?
        """.trimIndent(),
            Boolean::class.java,
            customerId,
            key
        )

        assertEquals(true, paymentIsNull)

        transaction.executeWithoutResult {

            val otherCustomer = UUID.randomUUID()

            assertNull(
                repo.findValid(
                    otherCustomer,
                    key,
                    now
                )
            )
        }
    }

    @Test
    fun `idempotency key expires exactly after twenty four hours`() {

        val result = createTestOrder()

        saveResponse(result)

        val expiration = now.plusHours(24)

        assertNotNull(
            findResponse(now)
        )

        assertNotNull(
            findResponse(now.plusHours(12))
        )

        assertNotNull(
            findResponse(expiration.minusNanos(1_000))
        )

        assertNull(
            findResponse(expiration)
        )

        assertNull(
            findResponse(expiration.plusSeconds(1))
        )

        assertEquals(1L, countKeys())
    }

    @Test
    fun `active idempotency key cannot be overwritten`() {

        val original = createTestOrder()

        saveResponse(original)

        val later = now.plusHours(1)

        val replacement = createTestOrder(later)

        val differentRequest = request.copy(
            holdId = UUID.randomUUID()
        )

        val exception = assertThrows(
            RuntimeException::class.java
        ) {
            saveResponse(
                result = replacement,
                at = later,
                creationRequest = differentRequest
            )
        }

        assertTrue(
            generateSequence<Throwable>(exception) {
                it.cause
            }.any {
                it is IllegalStateException &&
                        it.message == "Cannot overwrite an active idempotency key"
            }
        )

        val stored = requireNotNull(findResponse(later))

        assertEquals(original, stored.result)
        assertEquals(1L, countKeys())
    }

    @Test
    fun `expired key can be reused for a new order`() {

        val original = createTestOrder()

        saveResponse(original)

        val later = now.plusHours(24)

        assertNull(findResponse(later))

        val replacement = createTestOrder(later)

        val differentRequest = request.copy(
            holdId = UUID.randomUUID()
        )

        saveResponse(
            result = replacement,
            at = later,
            creationRequest = differentRequest
        )

        val stored = requireNotNull(findResponse(later))

        val expectedHash = transaction.execute {
            repo.calculateRequestHash(differentRequest)
        }

        assertEquals(replacement, stored.result)
        assertEquals(expectedHash, stored.requestHash)
        assertNotEquals(original.orderId, stored.result.orderId)

        assertEquals(1L, countKeys())

        assertNotNull(
            findResponse(later.plusHours(23))
        )

        assertNull(
            findResponse(later.plusHours(24))
        )

        val orderCount = jdbc.queryForObject(
            """
        SELECT COUNT(*)
        FROM orders
        WHERE sales_session_id = ?
        """.trimIndent(),
            Long::class.java,
            sessionId
        )

        assertEquals(2L, orderCount)
    }

    @Test
    fun `rollback restores previous idempotency record`() {

        val original = createTestOrder()

        saveResponse(original)

        val later = now.plusHours(25)

        val replacement = createTestOrder(later)

        val differentRequest = request.copy(
            holdId = UUID.randomUUID()
        )

        transaction.executeWithoutResult { status ->

            assertTrue(repo.tryLock(customerId, key))

            val hash = repo.calculateRequestHash(
                differentRequest
            )

            repo.save(
                customerId = customerId,
                idempotencyKey = key,
                requestHash = hash,
                result = replacement,
                now = later
            )

            val current = requireNotNull(
                repo.findValid(customerId, key, later)
            )

            assertEquals(replacement, current.result)

            status.setRollbackOnly()
        }

        val restored = requireNotNull(
            findResponse(now)
        )

        assertEquals(original, restored.result)
        assertEquals(1L, countKeys())

        assertNull(findResponse(later))
    }
}