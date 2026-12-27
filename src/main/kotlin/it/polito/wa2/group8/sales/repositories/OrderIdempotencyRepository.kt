package it.polito.wa2.group8.sales.repositories

import it.polito.wa2.group8.sales.domain.OrderCreationRequest
import it.polito.wa2.group8.sales.domain.OrderCreationResult
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.util.HexFormat
import java.util.UUID

data class StoredOrderCreation(
    val requestHash: String,
    val result: OrderCreationResult
)

@Repository
@Transactional(propagation = Propagation.MANDATORY)
class OrderIdempotencyRepository(
    private val jdbc: JdbcTemplate,
    private val objectMapper: ObjectMapper
) {

    fun tryLock(
        customerId: UUID,
        idempotencyKey: String
    ): Boolean {

        val lockKey = "createOrder:$customerId:$idempotencyKey"

        return jdbc.queryForObject(
            """
        SELECT pg_try_advisory_xact_lock(
            hashtextextended(?, 0)
        )
        """.trimIndent(),
            Boolean::class.java,
            lockKey
        )!!
    }

    fun calculateRequestHash(
        request: OrderCreationRequest
    ): String {

        val values = listOf(
            request.holdId.toString(),
            request.customerContact.email,
            request.customerContact.name
        )

        val bytes = objectMapper.writeValueAsBytes(values)

        val digest = MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)

        return HexFormat.of().formatHex(digest)
    }

    fun findValid(
        customerId: UUID,
        idempotencyKey: String,
        now: OffsetDateTime
    ): StoredOrderCreation? {

        val sql = """
        SELECT request_hash, response_body
        FROM order_idempotency_keys
        WHERE customer_id = ?
          AND idempotency_key = ?
          AND expires_at > ?
    """.trimIndent()

        val mapper = RowMapper { rs, _ ->

            StoredOrderCreation(
                requestHash = rs.getString("request_hash"),
                result = objectMapper.readValue(
                    rs.getString("response_body"),
                    OrderCreationResult::class.java
                )
            )
        }

        return jdbc.query(
            sql,
            mapper,
            customerId,
            idempotencyKey,
            now
        ).singleOrNull()
    }

    fun save(
        customerId: UUID,
        idempotencyKey: String,
        requestHash: String,
        result: OrderCreationResult,
        now: OffsetDateTime
    ) {

        val responseJson =
            objectMapper.writeValueAsString(result)

        val affectedRows = jdbc.update(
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
        VALUES (
            ?, ?, ?, ?, CAST(? AS jsonb), ?, ?
        )
        ON CONFLICT (customer_id, idempotency_key)
        DO UPDATE SET
            request_hash = EXCLUDED.request_hash,
            order_id = EXCLUDED.order_id,
            response_body = EXCLUDED.response_body,
            created_at = EXCLUDED.created_at,
            expires_at = EXCLUDED.expires_at
        WHERE order_idempotency_keys.expires_at
              <= EXCLUDED.created_at
        """.trimIndent(),
            customerId,
            idempotencyKey,
            requestHash,
            result.orderId,
            responseJson,
            now,
            now.plusHours(24)
        )

        check(affectedRows == 1) {
            "Cannot overwrite an active idempotency key"
        }
    }

    fun deleteExpiredBatch(
        now: OffsetDateTime,
        batchSize: Int
    ): Int {

        require(batchSize > 0)

        return jdbc.update(
            """
        WITH expired AS (
            SELECT customer_id, idempotency_key
            FROM order_idempotency_keys
            WHERE expires_at <= ?
            ORDER BY expires_at, customer_id, idempotency_key
            LIMIT ?
            FOR UPDATE SKIP LOCKED
        )
        DELETE FROM order_idempotency_keys AS k
        USING expired AS e
        WHERE k.customer_id = e.customer_id
          AND k.idempotency_key = e.idempotency_key
        """.trimIndent(),
            now,
            batchSize
        )
    }

}