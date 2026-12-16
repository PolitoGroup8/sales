package it.polito.wa2.group8.sales.service

import it.polito.wa2.group8.sales.IntegrationTestBase
import it.polito.wa2.group8.sales.domain.HoldStatus
import it.polito.wa2.group8.sales.exceptions.SeatsUnavailableException
import it.polito.wa2.group8.sales.repositories.HoldItemRepoI
import it.polito.wa2.group8.sales.repositories.HoldRepoI
import it.polito.wa2.group8.sales.services.HoldServiceI
import it.polito.wa2.group8.sales.exceptions.HoldNotFoundException
import it.polito.wa2.group8.sales.exceptions.HoldAlreadyConvertedException
import it.polito.wa2.group8.sales.services.impl.HoldExpirationService
import it.polito.wa2.group8.sales.services.OrderCreationServiceI
import it.polito.wa2.group8.sales.domain.OrderCreationRequest
import it.polito.wa2.group8.sales.domain.CustomerContact
import it.polito.wa2.group8.sales.domain.OrderStatus
import it.polito.wa2.group8.sales.domain.SeatStatus
import it.polito.wa2.group8.sales.domain.OrderPrice
import it.polito.wa2.group8.sales.services.impl.SeatAvailabilityService
import org.junit.jupiter.api.Assertions.assertNull
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.util.concurrent.CompletableFuture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import it.polito.wa2.group8.sales.exceptions.InvalidSeatSelectionException
import it.polito.wa2.group8.sales.exceptions.MaxSeatsExceededException
import it.polito.wa2.group8.sales.exceptions.SalesNotOpenException
import it.polito.wa2.group8.sales.exceptions.SessionNotFoundException
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.springframework.dao.DataIntegrityViolationException
import java.sql.SQLException

class HoldServiceIntegrationTest : IntegrationTestBase() {

    @Autowired
    lateinit var holdService: HoldServiceI

    @Autowired
    lateinit var holdRepo: HoldRepoI

    @Autowired
    lateinit var holdItemRepo: HoldItemRepoI

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Autowired
    lateinit var expirationService: HoldExpirationService

    @Autowired
    lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    lateinit var orderCreationService: OrderCreationServiceI

    @Autowired
    lateinit var availabilityService: SeatAvailabilityService

    private val sessionId = UUID.randomUUID()
    private val catalogSessionId = UUID.randomUUID()
    private val catalogSeatId = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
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

    private fun verifyHold(
        holdId: UUID,
        customerId: UUID
    ) {
        val hold = holdRepo.findById(holdId).orElseThrow()

        assertEquals(customerId, hold.customerId)
        assertEquals(HoldStatus.ACTIVE, hold.status)
        assertEquals("50.00", hold.totalAmount)
        assertEquals("EUR", hold.currency)

        assertEquals(
            Duration.ofMinutes(10),
            Duration.between(hold.createdAt, hold.expiresAt)
        )

        val items = holdItemRepo.findAllByHoldId(holdId)

        assertEquals(1, items.size)
        assertEquals("50.00", items.single().unitPrice)

        val holdCount = jdbc.queryForObject(
            """
        SELECT COUNT(*)
        FROM holds
        WHERE sales_session_id = ?
        """.trimIndent(),
            Long::class.java,
            sessionId
        )

        assertEquals(1L, holdCount)

        val seatStatus = jdbc.queryForObject(
            """
        SELECT s.status
        FROM session_seats s
        JOIN hold_items i ON i.sales_seat_id = s.id
        WHERE s.sales_session_id = ?
          AND s.catalog_seat_id = ?
          AND i.hold_id = ?
        """.trimIndent(),
            String::class.java,
            sessionId,
            catalogSeatId,
            holdId
        )

        assertEquals("HELD", seatStatus)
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

    private fun countHolds(): Long =
        jdbc.queryForObject(
            """
        SELECT COUNT(*)
        FROM holds
        WHERE sales_session_id = ?
        """.trimIndent(),
            Long::class.java,
            sessionId
        )!!

    private fun countHoldItems(): Long =
        jdbc.queryForObject(
            """
        SELECT COUNT(*)
        FROM hold_items i
        JOIN session_seats s
            ON s.id = i.sales_seat_id
        WHERE s.sales_session_id = ?
        """.trimIndent(),
            Long::class.java,
            sessionId
        )!!

    private fun verifyNoHoldCreated() {
        assertEquals(0L, countHolds())
        assertEquals(0L, countHoldItems())
        assertEquals("FREE", seatStatus(catalogSeatId))
    }

    private fun createTestHold(
        customerId: UUID,
        seats: List<UUID> = listOf(catalogSeatId)
    ): UUID =
        holdService.createHold(
            catalogSessionId,
            customerId,
            seats
        )

    private fun expireTestHold(holdId: UUID) {
        jdbc.update(
            """
        UPDATE holds
        SET created_at = NOW() - INTERVAL '15 minutes',
            expires_at = NOW() - INTERVAL '5 minutes'
        WHERE id = ?
        """.trimIndent(),
            holdId
        )
    }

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

    private fun inNewTransaction(
        action: () -> Unit
    ) {

        val transaction = TransactionTemplate(
            transactionManager
        ).apply {
            propagationBehavior =
                TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }

        transaction.executeWithoutResult {

            jdbc.execute(
                "SET LOCAL lock_timeout = '2s'"
            )

            action()
        }
    }

    @Test
    fun `customer creates a hold for a free seat`() {

        val customerId = UUID.randomUUID()

        val holdId = holdService.createHold(
            sessionId = catalogSessionId,
            customerId = customerId,
            seatIds = listOf(catalogSeatId)
        )

        verifyHold(holdId, customerId)
    }

    private fun concurrentHoldAttempts(
        customers: Int
    ) {
        val executor = Executors.newFixedThreadPool(customers)
        val barrier = CyclicBarrier(customers)

        try {
            val tasks = List(customers) {

                Callable<Pair<UUID, UUID>?> {

                    val customerId = UUID.randomUUID()

                    barrier.await(10, TimeUnit.SECONDS)

                    try {
                        val holdId = holdService.createHold(
                            sessionId = catalogSessionId,
                            customerId = customerId,
                            seatIds = listOf(catalogSeatId)
                        )

                        customerId to holdId

                    } catch (ex: SeatsUnavailableException) {

                        assertEquals(
                            listOf(catalogSeatId),
                            ex.seatIds
                        )

                        null
                    }
                }
            }

            val results = executor.invokeAll(
                tasks,
                30,
                TimeUnit.SECONDS
            ).map { it.get() }

            val successful = results.filterNotNull()
            val rejected = results.count { it == null }

            assertEquals(1, successful.size)
            assertEquals(customers - 1, rejected)

            val (customerId, holdId) = successful.single()

            verifyHold(holdId, customerId)

        } finally {
            executor.shutdownNow()
            check(executor.awaitTermination(10, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `only one of two customers reserves the same seat`() {
        concurrentHoldAttempts(2)
    }

    @Test
    fun `only one of fifty customers reserves the same seat`() {
        concurrentHoldAttempts(50)
    }

    @Test
    fun `overlapping carts reserve all requested seats or none`() {

        val a1 = catalogSeatId
        val a2 = insertSeat("A2")
        val a3 = insertSeat("A3")

        val anna = UUID.randomUUID()
        val luca = UUID.randomUUID()

        val carts = mapOf(
            anna to listOf(a1, a2),
            luca to listOf(a2, a3)
        )

        val executor = Executors.newFixedThreadPool(2)
        val barrier = CyclicBarrier(2)

        try {
            val tasks = carts.map { (customerId, seats) ->

                Callable<Pair<UUID, UUID>?> {

                    barrier.await(10, TimeUnit.SECONDS)

                    try {
                        val holdId = holdService.createHold(
                            catalogSessionId,
                            customerId,
                            seats
                        )

                        customerId to holdId

                    } catch (ex: SeatsUnavailableException) {

                        assertEquals(listOf(a2), ex.seatIds)

                        null
                    }
                }
            }

            val results = executor.invokeAll(
                tasks,
                30,
                TimeUnit.SECONDS
            ).map { it.get() }

            val successful = results.filterNotNull()

            assertEquals(1, successful.size)

            val (winner, holdId) = successful.single()

            val hold = holdRepo.findById(holdId).orElseThrow()

            assertEquals(winner, hold.customerId)
            assertEquals(HoldStatus.ACTIVE, hold.status)
            assertEquals("100.00", hold.totalAmount)

            assertEquals(1L, countHolds())
            assertEquals(2L, countHoldItems())

            val expectedSeats = carts.getValue(winner)

            val actualSeats = jdbc.queryForList(
                """
            SELECT s.catalog_seat_id
            FROM hold_items i
            JOIN session_seats s
                ON s.id = i.sales_seat_id
            WHERE i.hold_id = ?
            """.trimIndent(),
                UUID::class.java,
                holdId
            )

            assertEquals(
                expectedSeats.toSet(),
                actualSeats.toSet()
            )

            listOf(a1, a2, a3).forEach { seatId ->

                val expectedStatus =
                    if (seatId in expectedSeats) "HELD"
                    else "FREE"

                assertEquals(
                    expectedStatus,
                    seatStatus(seatId)
                )
            }

        } finally {
            executor.shutdownNow()
            check(executor.awaitTermination(10, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `failure during seat update rolls back the entire hold`() {

        val customerId = UUID.randomUUID()

        val constraintName =
            "test_rollback_${sessionId.toString().replace("-", "")}"

        jdbc.execute(
            """
        ALTER TABLE session_seats
        ADD CONSTRAINT $constraintName
        CHECK (
            sales_session_id != '$sessionId'
            OR status != 'HELD'
        )
        """.trimIndent()
        )

        try {
            val exception = assertThrows(
                DataIntegrityViolationException::class.java
            ) {
                holdService.createHold(
                    catalogSessionId,
                    customerId,
                    listOf(catalogSeatId)
                )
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

            assertEquals(0L, countHolds())
            assertEquals(0L, countHoldItems())
            assertEquals("FREE", seatStatus(catalogSeatId))

        } finally {
            jdbc.execute(
                """
            ALTER TABLE session_seats
            DROP CONSTRAINT $constraintName
            """.trimIndent()
            )
        }
    }

    @Test
    fun `unknown session is rejected`() {

        val unknownSession = UUID.randomUUID()

        val exception = assertThrows(
            SessionNotFoundException::class.java
        ) {
            holdService.createHold(
                unknownSession,
                UUID.randomUUID(),
                listOf(catalogSeatId)
            )
        }

        assertEquals(unknownSession, exception.sessionId)

        verifyNoHoldCreated()
    }

    @Test
    fun `sales not yet open are rejected`() {

        jdbc.update(
            """
        UPDATE sales_sessions
        SET catalog_sales_start_at =
            NOW() + INTERVAL '1 hour'
        WHERE id = ?
        """.trimIndent(),
            sessionId
        )

        assertThrows(SalesNotOpenException::class.java) {
            holdService.createHold(
                catalogSessionId,
                UUID.randomUUID(),
                listOf(catalogSeatId)
            )
        }

        verifyNoHoldCreated()
    }

    @Test
    fun `closed sales are rejected`() {

        jdbc.update(
            """
        UPDATE sales_sessions
        SET catalog_sales_end_at =
            NOW() - INTERVAL '1 hour'
        WHERE id = ?
        """.trimIndent(),
            sessionId
        )

        assertThrows(SalesNotOpenException::class.java) {
            holdService.createHold(
                catalogSessionId,
                UUID.randomUUID(),
                listOf(catalogSeatId)
            )
        }

        verifyNoHoldCreated()
    }

    @Test
    fun `empty seat selection is rejected`() {

        assertThrows(InvalidSeatSelectionException::class.java) {
            holdService.createHold(
                catalogSessionId,
                UUID.randomUUID(),
                emptyList()
            )
        }

        verifyNoHoldCreated()
    }

    @Test
    fun `duplicate seats are rejected`() {

        assertThrows(InvalidSeatSelectionException::class.java) {
            holdService.createHold(
                catalogSessionId,
                UUID.randomUUID(),
                listOf(catalogSeatId, catalogSeatId)
            )
        }

        verifyNoHoldCreated()
    }

    @Test
    fun `unknown seat is rejected`() {

        val unknownSeat = UUID.randomUUID()

        assertThrows(InvalidSeatSelectionException::class.java) {
            holdService.createHold(
                catalogSessionId,
                UUID.randomUUID(),
                listOf(catalogSeatId, unknownSeat)
            )
        }

        verifyNoHoldCreated()
    }

    @Test
    fun `purchase limit cannot be exceeded`() {

        val seats = listOf(
            catalogSeatId,
            insertSeat("A2"),
            insertSeat("A3"),
            insertSeat("A4"),
            insertSeat("A5")
        )

        val exception = assertThrows(
            MaxSeatsExceededException::class.java
        ) {
            holdService.createHold(
                catalogSessionId,
                UUID.randomUUID(),
                seats
            )
        }

        assertEquals(5, exception.requested)
        assertEquals(4, exception.maximum)

        verifyNoHoldCreated()

        seats.forEach {
            assertEquals("FREE", seatStatus(it))
        }
    }

    @Test
    fun `sold seat prevents the entire reservation`() {

        val soldSeat = insertSeat("A2")

        jdbc.update(
            """
        UPDATE session_seats
        SET status = 'SOLD'
        WHERE sales_session_id = ?
          AND catalog_seat_id = ?
        """.trimIndent(),
            sessionId,
            soldSeat
        )

        val exception = assertThrows(
            SeatsUnavailableException::class.java
        ) {
            holdService.createHold(
                catalogSessionId,
                UUID.randomUUID(),
                listOf(catalogSeatId, soldSeat)
            )
        }

        assertEquals(listOf(soldSeat), exception.seatIds)

        verifyNoHoldCreated()

        assertEquals("SOLD", seatStatus(soldSeat))
    }

    @Test
    fun `get hold returns original reservation details`() {

        val customerId = UUID.randomUUID()
        val holdId = createTestHold(customerId)

        jdbc.update(
            """
        UPDATE session_seats
        SET catalog_price = '80.00'
        WHERE sales_session_id = ?
          AND catalog_seat_id = ?
        """.trimIndent(),
            sessionId,
            catalogSeatId
        )

        val details = holdService.getHold(
            holdId,
            customerId
        )

        assertEquals(holdId, details.holdId)
        assertEquals(catalogSessionId, details.sessionId)
        assertEquals(HoldStatus.ACTIVE, details.status)
        assertEquals("50.00", details.totalAmount)
        assertEquals("EUR", details.currency)
        assertEquals(1, details.seats.size)
        assertNull(details.orderId)

        val seat = details.seats.single()

        assertEquals(catalogSeatId, seat.seatId)
        assertEquals("A1", seat.label)
        assertEquals("Platea", seat.sector)
        assertEquals("50.00", seat.unitPrice)
    }

    @Test
    fun `get hold reports expiration before scheduler runs`() {

        val customerId = UUID.randomUUID()
        val holdId = createTestHold(customerId)

        expireTestHold(holdId)

        val details = holdService.getHold(
            holdId,
            customerId
        )

        assertEquals(HoldStatus.EXPIRED, details.status)

        assertEquals(
            "ACTIVE",
            persistedHoldStatus(holdId)
        )

        assertEquals("HELD", seatStatus(catalogSeatId))
    }

    @Test
    fun `customer cannot read or release another customers hold`() {

        val anna = UUID.randomUUID()
        val luca = UUID.randomUUID()

        val holdId = createTestHold(anna)

        assertThrows(HoldNotFoundException::class.java) {
            holdService.getHold(holdId, luca)
        }

        assertThrows(HoldNotFoundException::class.java) {
            holdService.releaseHold(holdId, luca)
        }

        assertEquals("ACTIVE", persistedHoldStatus(holdId))
        assertEquals("HELD", seatStatus(catalogSeatId))

        verifyHold(holdId, anna)
    }

    @Test
    fun `unknown hold cannot be read or released`() {

        val holdId = UUID.randomUUID()
        val customerId = UUID.randomUUID()

        assertThrows(HoldNotFoundException::class.java) {
            holdService.getHold(holdId, customerId)
        }

        assertThrows(HoldNotFoundException::class.java) {
            holdService.releaseHold(holdId, customerId)
        }

        verifyNoHoldCreated()
    }

    @Test
    fun `releasing a hold twice releases all seats only once`() {

        val customerId = UUID.randomUUID()

        val a1 = catalogSeatId
        val a2 = insertSeat("A2")
        val a3 = insertSeat("A3")

        val seats = listOf(a1, a2, a3)

        val holdId = createTestHold(customerId, seats)

        holdService.releaseHold(holdId, customerId)

        assertEquals("RELEASED", persistedHoldStatus(holdId))

        seats.forEach {
            assertEquals("FREE", seatStatus(it))
        }

        holdService.releaseHold(holdId, customerId)

        assertEquals("RELEASED", persistedHoldStatus(holdId))

        seats.forEach {
            assertEquals("FREE", seatStatus(it))
        }

        assertEquals(1L, countHolds())
        assertEquals(3L, countHoldItems())
    }

    @Test
    fun `releasing an old hold cannot free a newly reserved seat`() {

        val anna = UUID.randomUUID()
        val luca = UUID.randomUUID()

        val firstHold = createTestHold(anna)

        holdService.releaseHold(firstHold, anna)

        assertEquals("FREE", seatStatus(catalogSeatId))

        val secondHold = createTestHold(luca)

        assertEquals("HELD", seatStatus(catalogSeatId))

        holdService.releaseHold(firstHold, anna)

        assertEquals(
            "RELEASED",
            persistedHoldStatus(firstHold)
        )

        assertEquals(
            "ACTIVE",
            persistedHoldStatus(secondHold)
        )

        assertEquals("HELD", seatStatus(catalogSeatId))

        val details = holdService.getHold(secondHold, luca)

        assertEquals(secondHold, details.holdId)
        assertEquals(HoldStatus.ACTIVE, details.status)

        assertThrows(HoldNotFoundException::class.java) {
            holdService.releaseHold(secondHold, anna)
        }

        assertThrows(HoldNotFoundException::class.java) {
            holdService.getHold(secondHold, anna)
        }

        assertEquals("HELD", seatStatus(catalogSeatId))
        assertEquals(2L, countHolds())
    }

    @Test
    fun `converted hold exposes order and cannot be released`() {

        val customerId = UUID.randomUUID()
        val holdId = createTestHold(customerId)

        val result = orderCreationService.createOrder(
            customerId = customerId,
            idempotencyKey = UUID.randomUUID().toString(),
            request = OrderCreationRequest(
                holdId = holdId,
                customerContact = CustomerContact(
                    email = "anna@example.com",
                    name = "Anna Rossi"
                )
            )
        )

        val details = holdService.getHold(
            holdId,
            customerId
        )

        assertEquals(HoldStatus.CONVERTED, details.status)
        assertEquals(result.orderId, details.orderId)

        assertEquals(
            OrderStatus.PENDING_PAYMENT,
            result.status
        )

        assertEquals("50.00", result.total.amount)
        assertEquals("EUR", result.total.currency)
        assertEquals(1, result.lines.size)
        assertEquals(catalogSeatId, result.lines.single().seatId)

        assertEquals(
            details.expiresAt,
            result.paymentStartDeadline
        )

        assertNull(result.payment)

        assertThrows(HoldAlreadyConvertedException::class.java) {
            holdService.releaseHold(holdId, customerId)
        }

        assertEquals("CONVERTED", persistedHoldStatus(holdId))
        assertEquals("HELD", seatStatus(catalogSeatId))
    }

    @Test
    fun `concurrent releases wait for the same hold lock`() {

        val customerId = UUID.randomUUID()
        val holdId = createTestHold(customerId)

        val transaction = TransactionTemplate(transactionManager)
        val executor = Executors.newSingleThreadExecutor()

        val secondPid = CompletableFuture<Int>()

        try {

            val secondRequest = transaction.execute {

                val firstPid = jdbc.queryForObject(
                    "SELECT pg_backend_pid()",
                    Int::class.javaObjectType
                )!!

                holdService.releaseHold(holdId, customerId)

                val future = executor.submit {

                    transaction.executeWithoutResult {

                        jdbc.execute(
                            "SET LOCAL lock_timeout = '10s'"
                        )

                        val pid = jdbc.queryForObject(
                            "SELECT pg_backend_pid()",
                            Int::class.javaObjectType
                        )!!

                        secondPid.complete(pid)

                        holdService.releaseHold(
                            holdId,
                            customerId
                        )
                    }
                }

                waitUntilBlocked(
                    secondPid.get(5, TimeUnit.SECONDS),
                    firstPid
                )

                future
            }!!

            secondRequest.get(15, TimeUnit.SECONDS)

            assertEquals("RELEASED", persistedHoldStatus(holdId))
            assertEquals("FREE", seatStatus(catalogSeatId))
            assertEquals(1L, countHolds())

        } finally {
            executor.shutdownNow()
            check(executor.awaitTermination(15, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `expiration skips a hold being manually released`() {

        val customerId = UUID.randomUUID()
        val holdId = createTestHold(customerId)

        expireTestHold(holdId)

        val transaction = TransactionTemplate(
            transactionManager
        ).apply {
            propagationBehavior =
                TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }

        transaction.executeWithoutResult {

            holdService.releaseHold(holdId, customerId)

            val processed = transaction.execute {

                jdbc.execute(
                    "SET LOCAL lock_timeout = '2s'"
                )

                expirationService.expireBatch()
            }

            assertEquals(0, processed)
        }

        assertEquals("EXPIRED", persistedHoldStatus(holdId))
        assertEquals("FREE", seatStatus(catalogSeatId))

        assertEquals(0, expirationService.expireBatch())
    }

    @Test
    fun `availability returns all seats with correct details`() {

        val soldSeat = insertSeat("A3")
        val heldSeat = insertSeat("A2")

        createTestHold(
            UUID.randomUUID(),
            listOf(heldSeat)
        )

        jdbc.update(
            """
        UPDATE session_seats
        SET status = 'SOLD'
        WHERE sales_session_id = ?
          AND catalog_seat_id = ?
        """.trimIndent(),
            sessionId,
            soldSeat
        )

        val result = availabilityService.getAvailability(
            catalogSessionId
        )

        assertEquals(catalogSessionId, result.sessionId)
        assertEquals(4, result.maxSeatsPerOrder)
        assertEquals(3, result.seats.size)

        assertEquals(
            listOf("A1", "A2", "A3"),
            result.seats.map { it.label }
        )

        assertEquals(
            listOf(catalogSeatId, heldSeat, soldSeat),
            result.seats.map { it.seatId }
        )

        assertEquals(
            listOf(
                SeatStatus.FREE,
                SeatStatus.HELD,
                SeatStatus.SOLD
            ),
            result.seats.map { it.status }
        )

        result.seats.forEach { seat ->

            assertEquals("Platea", seat.sector)

            assertEquals(
                OrderPrice("50.00", "EUR"),
                seat.price
            )
        }
    }

    @Test
    fun `availability remains visible after sales close`() {

        jdbc.update(
            """
        UPDATE sales_sessions
        SET catalog_sales_start_at =
                NOW() - INTERVAL '2 days',
            catalog_sales_end_at =
                NOW() - INTERVAL '1 day'
        WHERE id = ?
        """.trimIndent(),
            sessionId
        )

        val result = availabilityService.getAvailability(
            catalogSessionId
        )

        assertEquals(1, result.seats.size)

        assertEquals(
            SeatStatus.FREE,
            result.seats.single().status
        )

        assertEquals(
            Duration.ofDays(1),
            Duration.between(
                result.salesOpensAt,
                result.salesClosesAt
            )
        )

        assertThrows(SalesNotOpenException::class.java) {
            createTestHold(UUID.randomUUID())
        }
    }

    @Test
    fun `availability rejects internal sales session id`() {

        val exception = assertThrows(
            SessionNotFoundException::class.java
        ) {
            availabilityService.getAvailability(sessionId)
        }

        assertEquals(sessionId, exception.sessionId)
    }

    @Test
    fun `availability rejects session without seats`() {

        jdbc.update(
            """
        DELETE FROM session_seats
        WHERE sales_session_id = ?
        """.trimIndent(),
            sessionId
        )

        val exception = assertThrows(
            SessionNotFoundException::class.java
        ) {
            availabilityService.getAvailability(
                catalogSessionId
            )
        }

        assertEquals(
            catalogSessionId,
            exception.sessionId
        )
    }

    @Test
    fun `availability reads committed state during hold creation`() {

        inNewTransaction {

            createTestHold(UUID.randomUUID())

            holdRepo.flush()

            assertEquals(
                "HELD",
                seatStatus(catalogSeatId)
            )

            inNewTransaction {

                val result = availabilityService
                    .getAvailability(catalogSessionId)

                assertEquals(
                    SeatStatus.FREE,
                    result.seats.single().status
                )
            }
        }

        val result = availabilityService
            .getAvailability(catalogSessionId)

        assertEquals(
            SeatStatus.HELD,
            result.seats.single().status
        )
    }

    @Test
    fun `availability does not block concurrent hold creation`() {

        inNewTransaction {

            val result = availabilityService
                .getAvailability(catalogSessionId)

            assertEquals(
                SeatStatus.FREE,
                result.seats.single().status
            )

            inNewTransaction {

                createTestHold(UUID.randomUUID())

                holdRepo.flush()
            }
        }

        val result = availabilityService
            .getAvailability(catalogSessionId)

        assertEquals(
            SeatStatus.HELD,
            result.seats.single().status
        )
    }
}