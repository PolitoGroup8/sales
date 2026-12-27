package it.polito.wa2.group8.sales.service

import it.polito.wa2.group8.sales.IntegrationTestBase
import it.polito.wa2.group8.sales.domain.*
import it.polito.wa2.group8.sales.exceptions.*
import it.polito.wa2.group8.sales.services.HoldServiceI
import it.polito.wa2.group8.sales.services.OrderCreationServiceI
import it.polito.wa2.group8.sales.services.impl.HoldExpirationService
import it.polito.wa2.group8.sales.services.impl.OrderIdempotencyCleanupService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.sql.SQLException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import jakarta.persistence.EntityManager

class OrderCreationServiceIntegrationTest : IntegrationTestBase() {

    @Autowired
    lateinit var orderService: OrderCreationServiceI

    @Autowired
    lateinit var holdService: HoldServiceI

    @Autowired
    lateinit var expirationService: HoldExpirationService

    @Autowired
    lateinit var cleanupService: OrderIdempotencyCleanupService

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Autowired
    lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    lateinit var entityManager: EntityManager

    @MockitoBean
    lateinit var clock: Clock

    private lateinit var transaction: TransactionTemplate

    private val customerId = UUID.randomUUID()
    private val sessionId = UUID.randomUUID()
    private val catalogSessionId = UUID.randomUUID()
    private val catalogSeatId = UUID.randomUUID()

    private val key = UUID.randomUUID().toString()

    private val start = Instant.now()
        .truncatedTo(ChronoUnit.SECONDS)

    @Volatile
    private var currentTime = start

    private val contact = CustomerContact(
        email = "anna@example.com",
        name = "Anna Rossi"
    )

    @BeforeEach
    fun setUp() {
        transaction = TransactionTemplate(transactionManager).apply {
            propagationBehavior =
                TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }

        whenever(clock.zone).thenReturn(ZoneOffset.UTC)

        whenever(clock.instant()).thenAnswer {
            currentTime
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
            ?,
            gen_random_uuid(),
            ?,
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
            catalogSessionId
        )

        jdbc.update(
            """
        INSERT INTO session_seats (
            sales_session_id,
            catalog_sector_id,
            catalog_seat_id,
            catalog_seat_label,
            catalog_sector_name,
            status,
            catalog_price,
            catalog_currency
        ) VALUES (
            ?,
            gen_random_uuid(),
            ?,
            'A1',
            'Platea',
            'FREE',
            '50.00',
            'EUR'
        )
        """.trimIndent(),
            sessionId,
            catalogSeatId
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
            """
                DELETE FROM order_items
                WHERE sales_order_id IN (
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
            """
        DELETE FROM hold_items
        WHERE hold_id IN (
            SELECT id FROM holds
            WHERE sales_session_id = ?
        )
        """.trimIndent(),
            sessionId
        )

        jdbc.update(
            "DELETE FROM holds WHERE sales_session_id = ?",
            sessionId
        )

        jdbc.update(
            "DELETE FROM session_seats WHERE sales_session_id = ?",
            sessionId
        )

        jdbc.update(
            "DELETE FROM sales_sessions WHERE id = ?",
            sessionId
        )
    }

    private fun insertSeat(label: String): UUID {

        val seatId = UUID.randomUUID()

        jdbc.update(
            """
        INSERT INTO session_seats (
            sales_session_id,
            catalog_sector_id,
            catalog_seat_id,
            catalog_seat_label,
            catalog_sector_name,
            status,
            catalog_price,
            catalog_currency
        ) VALUES (
            ?,
            gen_random_uuid(),
            ?,
            ?,
            'Platea',
            'FREE',
            '50.00',
            'EUR'
        )
        """.trimIndent(),
            sessionId,
            seatId,
            label
        )

        return seatId
    }

    private fun seatStatus(seatId: UUID): String =
        jdbc.queryForObject(
            """
        SELECT status
        FROM session_seats
        WHERE sales_session_id = ?
          AND catalog_seat_id = ?
        """.trimIndent(),
            String::class.java,
            sessionId,
            seatId
        )!!

    private fun persistedHoldStatus(holdId: UUID): String =
        jdbc.queryForObject(
            "SELECT status FROM holds WHERE id = ?",
            String::class.java,
            holdId
        )!!

    private fun waitUntilBlocked(
        blockedPid: Int,
        blockingPid: Int
    ) {
        val deadline = System.nanoTime() +
                TimeUnit.SECONDS.toNanos(5)

        while (System.nanoTime() < deadline) {

            val blocked = jdbc.queryForObject(
                """
            SELECT ? = ANY(pg_blocking_pids(?))
            """.trimIndent(),
                Boolean::class.java,
                blockingPid,
                blockedPid
            )

            if (blocked == true) {
                return
            }

            Thread.sleep(25)
        }

        throw AssertionError(
            "Second transaction did not wait for the first lock"
        )
    }

    private fun createHold(
        seats: List<UUID> = listOf(catalogSeatId)
    ): UUID =
        holdService.createHold(
            catalogSessionId,
            customerId,
            seats
        )

    private fun createOrder(
        holdId: UUID,
        idempotencyKey: String = key,
        customer: UUID = customerId,
        customerContact: CustomerContact = contact
    ): OrderCreationResult =
        orderService.createOrder(
            customerId = customer,
            idempotencyKey = idempotencyKey,
            request = OrderCreationRequest(
                holdId = holdId,
                customerContact = customerContact
            )
        )

    private fun verifyDatabase(
        orders: Long,
        items: Long,
        keys: Long
    ) {
        val orderCount = jdbc.queryForObject(
            """
        SELECT COUNT(*)
        FROM orders
        WHERE sales_session_id = ?
        """.trimIndent(),
            Long::class.java,
            sessionId
        )

        val itemCount = jdbc.queryForObject(
            """
        SELECT COUNT(*)
        FROM order_items i
        JOIN orders o ON o.id = i.sales_order_id
        WHERE o.sales_session_id = ?
        """.trimIndent(),
            Long::class.java,
            sessionId
        )

        val keyCount = jdbc.queryForObject(
            """
        SELECT COUNT(*)
        FROM order_idempotency_keys
        WHERE customer_id = ?
        """.trimIndent(),
            Long::class.java,
            customerId
        )

        assertEquals(orders, orderCount)
        assertEquals(items, itemCount)
        assertEquals(keys, keyCount)
    }

    @Test
    fun `order preserves original hold prices and seats`() {

        val seats = listOf(
            catalogSeatId,
            insertSeat("A2"),
            insertSeat("A3")
        )

        val holdId = createHold(seats)

        val originalHold = holdService.getHold(
            holdId,
            customerId
        )

        jdbc.update(
            """
        UPDATE session_seats
        SET catalog_price = '80.00'
        WHERE sales_session_id = ?
        """.trimIndent(),
            sessionId
        )

        val result = createOrder(holdId)

        assertEquals(OrderStatus.PENDING_PAYMENT, result.status)
        assertEquals("150.00", result.total.amount)
        assertEquals("EUR", result.total.currency)
        assertEquals(3, result.lines.size)
        assertEquals(contact, result.customerContact)
        assertNull(result.payment)

        assertEquals(
            originalHold.expiresAt,
            result.paymentStartDeadline
        )

        assertEquals(
            seats.toSet(),
            result.lines.map { it.seatId }.toSet()
        )

        result.lines.forEach {
            assertEquals("50.00", it.price.amount)
        }

        assertEquals("CONVERTED", persistedHoldStatus(holdId))

        seats.forEach {
            assertEquals("HELD", seatStatus(it))
        }

        verifyDatabase(
            orders = 1,
            items = 3,
            keys = 1
        )
    }

    @Test
    fun `retry returns original response after order status changes`() {

        val holdId = createHold()

        val original = createOrder(holdId)

        jdbc.update(
            """
        UPDATE orders
        SET status = 'PAID'
        WHERE id = ?
        """.trimIndent(),
            original.orderId
        )

        currentTime = start.plusSeconds(1_200)

        val retry = createOrder(holdId)

        assertEquals(original, retry)
        assertEquals(OrderStatus.PENDING_PAYMENT, retry.status)

        val currentStatus = jdbc.queryForObject(
            "SELECT status FROM orders WHERE id = ?",
            String::class.java,
            original.orderId
        )

        assertEquals("PAID", currentStatus)

        verifyDatabase(
            orders = 1,
            items = 1,
            keys = 1
        )
    }

    @Test
    fun `same key with different customer contact is rejected`() {

        val holdId = createHold()

        val original = createOrder(holdId)

        val modifiedContact = contact.copy(
            email = "luca@example.com"
        )

        assertThrows(IdempotencyKeyReuseException::class.java) {
            createOrder(
                holdId = holdId,
                customerContact = modifiedContact
            )
        }

        val retry = createOrder(holdId)

        assertEquals(original, retry)

        verifyDatabase(
            orders = 1,
            items = 1,
            keys = 1
        )
    }

    @Test
    fun `same hold cannot generate two orders`() {

        val holdId = createHold()

        val original = createOrder(holdId)

        val secondKey = UUID.randomUUID().toString()

        assertThrows(HoldAlreadyConvertedException::class.java) {
            createOrder(
                holdId = holdId,
                idempotencyKey = secondKey
            )
        }

        val details = holdService.getHold(
            holdId,
            customerId
        )

        assertEquals(original.orderId, details.orderId)
        assertEquals(HoldStatus.CONVERTED, details.status)

        verifyDatabase(
            orders = 1,
            items = 1,
            keys = 1
        )
    }

    @Test
    fun `another customer cannot convert the hold`() {

        val holdId = createHold()

        val otherCustomer = UUID.randomUUID()

        assertThrows(HoldNotFoundException::class.java) {
            createOrder(
                holdId = holdId,
                customer = otherCustomer
            )
        }

        assertEquals("ACTIVE", persistedHoldStatus(holdId))
        assertEquals("HELD", seatStatus(catalogSeatId))

        verifyDatabase(0, 0, 0)

        val otherKeys = jdbc.queryForObject(
            """
        SELECT COUNT(*)
        FROM order_idempotency_keys
        WHERE customer_id = ?
        """.trimIndent(),
            Long::class.java,
            otherCustomer
        )

        assertEquals(0L, otherKeys)
    }

    @Test
    fun `hold cannot be converted at its expiration instant`() {

        val holdId = createHold()

        currentTime = start.plusSeconds(600)

        assertThrows(HoldExpiredException::class.java) {
            createOrder(holdId)
        }

        verifyDatabase(0, 0, 0)

        assertEquals("ACTIVE", persistedHoldStatus(holdId))
        assertEquals("HELD", seatStatus(catalogSeatId))

        assertEquals(1, expirationService.expireBatch())

        assertEquals("EXPIRED", persistedHoldStatus(holdId))
        assertEquals("FREE", seatStatus(catalogSeatId))
    }

    @Test
    fun `released hold cannot be converted`() {

        val holdId = createHold()

        holdService.releaseHold(holdId, customerId)

        assertThrows(HoldReleasedException::class.java) {
            createOrder(holdId)
        }

        assertEquals("RELEASED", persistedHoldStatus(holdId))
        assertEquals("FREE", seatStatus(catalogSeatId))

        verifyDatabase(0, 0, 0)
    }

    @Test
    fun `concurrent request with same key is rejected until commit`() {

        val holdId = createHold()

        val original = transaction.execute {

            val result = createOrder(holdId)

            assertThrows(
                OrderCreationInProgressException::class.java
            ) {
                transaction.executeWithoutResult {
                    createOrder(holdId)
                }
            }

            result
        }!!

        val retry = createOrder(holdId)

        assertEquals(original, retry)

        verifyDatabase(1, 1, 1)
    }

    private fun <E : Throwable> verifyBlockedCheckout(
        holdId: UUID,
        expectedException: Class<E>,
        firstOperation: () -> Unit
    ) {

        val executor = Executors.newSingleThreadExecutor()

        val secondPid = CompletableFuture<Int>()

        try {

            val future = transaction.execute {

                val firstPid = jdbc.queryForObject(
                    "SELECT pg_backend_pid()",
                    Int::class.javaObjectType
                )!!

                firstOperation()

                val task = executor.submit {

                    assertThrows(expectedException) {

                        transaction.executeWithoutResult {

                            jdbc.execute(
                                "SET LOCAL lock_timeout = '10s'"
                            )

                            val pid = jdbc.queryForObject(
                                "SELECT pg_backend_pid()",
                                Int::class.javaObjectType
                            )!!

                            secondPid.complete(pid)

                            createOrder(
                                holdId = holdId,
                                idempotencyKey =
                                    UUID.randomUUID().toString()
                            )
                        }
                    }
                }

                waitUntilBlocked(
                    secondPid.get(5, TimeUnit.SECONDS),
                    firstPid
                )

                task
            }!!

            future.get(15, TimeUnit.SECONDS)

        } finally {
            executor.shutdownNow()
            check(executor.awaitTermination(15, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `different concurrent keys cannot convert the same hold twice`() {

        val holdId = createHold()

        verifyBlockedCheckout(
            holdId,
            HoldAlreadyConvertedException::class.java
        ) {
            createOrder(holdId)
        }

        assertEquals("CONVERTED", persistedHoldStatus(holdId))
        assertEquals("HELD", seatStatus(catalogSeatId))

        verifyDatabase(1, 1, 1)
    }

    @Test
    fun `idempotency storage failure rolls back order creation`() {

        val holdId = createHold()

        val constraintName =
            "test_key_${customerId.toString().replace("-", "")}"

        jdbc.execute(
            """
        ALTER TABLE order_idempotency_keys
        ADD CONSTRAINT $constraintName
        CHECK (customer_id != '$customerId')
        """.trimIndent()
        )

        try {

            val exception = assertThrows(
                DataIntegrityViolationException::class.java
            ) {
                createOrder(holdId)
            }

            val sqlException = generateSequence<Throwable>(
                exception
            ) { it.cause }
                .filterIsInstance<SQLException>()
                .first()

            assertEquals("23514", sqlException.sqlState)

            assertTrue(
                sqlException.message.orEmpty()
                    .contains(constraintName)
            )

            verifyDatabase(0, 0, 0)

            assertEquals("ACTIVE", persistedHoldStatus(holdId))
            assertEquals("HELD", seatStatus(catalogSeatId))

        } finally {

            jdbc.execute(
                """
            ALTER TABLE order_idempotency_keys
            DROP CONSTRAINT $constraintName
            """.trimIndent()
            )
        }

        val retry = createOrder(holdId)

        assertEquals(OrderStatus.PENDING_PAYMENT, retry.status)

        verifyDatabase(1, 1, 1)

        assertEquals("CONVERTED", persistedHoldStatus(holdId))
    }

    @Test
    fun `checkout protects hold from concurrent expiration`() {

        val holdId = createHold()

        currentTime = start.plusSeconds(599)

        transaction.executeWithoutResult {

            val result = createOrder(holdId)

            assertEquals(
                OrderStatus.PENDING_PAYMENT,
                result.status
            )

            currentTime = start.plusSeconds(600)

            val processed = transaction.execute {

                jdbc.execute(
                    "SET LOCAL lock_timeout = '2s'"
                )

                expirationService.expireBatch()
            }

            assertEquals(0, processed)
        }

        assertEquals("CONVERTED", persistedHoldStatus(holdId))
        assertEquals("HELD", seatStatus(catalogSeatId))

        assertEquals(0, expirationService.expireBatch())

        verifyDatabase(1, 1, 1)
    }

    @Test
    fun `checkout fails when expiration acquires the lock first`() {

        val holdId = createHold()

        currentTime = start.plusSeconds(601)

        verifyBlockedCheckout(
            holdId,
            HoldExpiredException::class.java
        ) {

            val processed = expirationService.expireBatch()

            assertEquals(1, processed)
        }

        assertEquals("EXPIRED", persistedHoldStatus(holdId))
        assertEquals("FREE", seatStatus(catalogSeatId))

        verifyDatabase(0, 0, 0)
    }

    @Test
    fun `outer transaction rollback cancels order conversion`() {

        val holdId = createHold()

        transaction.executeWithoutResult { status ->

            createOrder(holdId)

            entityManager.flush()

            verifyDatabase(1, 1, 1)

            assertEquals(
                "CONVERTED",
                persistedHoldStatus(holdId)
            )

            status.setRollbackOnly()
        }

        verifyDatabase(0, 0, 0)

        assertEquals("ACTIVE", persistedHoldStatus(holdId))
        assertEquals("HELD", seatStatus(catalogSeatId))
    }

    @Test
    fun `cleanup deletes a key exactly at expiration`() {

        val holdId = createHold()
        val order = createOrder(holdId)

        val expiration = start.plus(24, ChronoUnit.HOURS)

        currentTime = expiration.minusNanos(1_000)

        assertEquals(0, cleanupService.deleteExpiredBatch())

        verifyDatabase(1, 1, 1)

        val retry = createOrder(holdId)

        assertEquals(order.orderId, retry.orderId)

        currentTime = expiration

        assertEquals(1, cleanupService.deleteExpiredBatch())

        verifyDatabase(1, 1, 0)

        assertEquals(0, cleanupService.deleteExpiredBatch())

        verifyDatabase(1, 1, 0)
    }

    @Test
    fun `cleanup deletes at most five hundred oldest keys`() {

        createOrder(createHold())

        val inserted = jdbc.update(
            """
        INSERT INTO order_idempotency_keys (
            customer_id,
            idempotency_key,
            request_hash,
            order_id,
            response_body,
            created_at,
            expires_at
        )
        SELECT
            customer_id,
            'batch-key-' || i,
            request_hash,
            order_id,
            response_body,
            created_at + i * INTERVAL '1 second',
            expires_at + i * INTERVAL '1 second'
        FROM order_idempotency_keys
        CROSS JOIN generate_series(1, 500) AS series(i)
        WHERE customer_id = ?
          AND idempotency_key = ?
        """.trimIndent(),
            customerId,
            key
        )

        assertEquals(500, inserted)

        verifyDatabase(1, 1, 501)

        currentTime = start.plus(25, ChronoUnit.HOURS)

        assertEquals(500, cleanupService.deleteExpiredBatch())

        verifyDatabase(1, 1, 1)

        val remainingKey = jdbc.queryForObject(
            """
        SELECT idempotency_key
        FROM order_idempotency_keys
        WHERE customer_id = ?
        """.trimIndent(),
            String::class.java,
            customerId
        )

        assertEquals("batch-key-500", remainingKey)

        assertEquals(1, cleanupService.deleteExpiredBatch())

        verifyDatabase(1, 1, 0)

        assertEquals(0, cleanupService.deleteExpiredBatch())
    }

    @Test
    fun `rollback restores deleted idempotency keys`() {

        createOrder(createHold())

        currentTime = start.plus(24, ChronoUnit.HOURS)

        verifyDatabase(1, 1, 1)

        transaction.executeWithoutResult { status ->

            assertEquals(
                1,
                cleanupService.deleteExpiredBatch()
            )

            verifyDatabase(1, 1, 0)

            status.setRollbackOnly()
        }

        verifyDatabase(1, 1, 1)

        assertEquals(
            1,
            cleanupService.deleteExpiredBatch()
        )

        verifyDatabase(1, 1, 0)
    }

    @Test
    fun `cleanup skips a key being renewed concurrently`() {

        currentTime = start.minus(12, ChronoUnit.HOURS)

        val original = createOrder(createHold())

        val secondSeat = insertSeat("A2")

        val secondHold = createHold(
            listOf(secondSeat)
        )

        createOrder(
            holdId = secondHold,
            idempotencyKey = UUID.randomUUID().toString()
        )

        verifyDatabase(2, 2, 2)

        currentTime = start.plus(12, ChronoUnit.HOURS)

        val thirdSeat = insertSeat("A3")

        val newHold = createHold(
            listOf(thirdSeat)
        )

        val renewed = transaction.execute {

            val result = createOrder(newHold)

            entityManager.flush()

            assertNotEquals(
                original.orderId,
                result.orderId
            )

            transaction.executeWithoutResult {

                jdbc.execute(
                    "SET LOCAL lock_timeout = '2s'"
                )

                assertEquals(
                    1,
                    cleanupService.deleteExpiredBatch()
                )
            }

            result
        }!!

        verifyDatabase(3, 3, 1)

        assertEquals(
            0,
            cleanupService.deleteExpiredBatch()
        )

        val retry = createOrder(newHold)

        assertEquals(
            renewed.orderId,
            retry.orderId
        )

        verifyDatabase(3, 3, 1)
    }
}