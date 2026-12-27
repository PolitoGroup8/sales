package it.polito.wa2.group8.sales.repository

import it.polito.wa2.group8.sales.RepositoryTestBase
import it.polito.wa2.group8.sales.messaging.constant.MessageTypes
import it.polito.wa2.group8.sales.repositories.IncomingMessagesRepoI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.time.OffsetDateTime
import java.util.UUID
import tools.jackson.databind.ObjectMapper

class IncomingMessagesRepositoryTest : RepositoryTestBase() {

    @Autowired
    lateinit var repo: IncomingMessagesRepoI

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Autowired
    lateinit var objectMapper: ObjectMapper

    @Test
    fun `insertIfAbsent inserts the message only once`() {
        val externalId = UUID.randomUUID()
        val payload = """{"orderId":"order-1","paymentId":"payment-1"}"""
        val processedAt = OffsetDateTime.now()

        assertEquals(1, repo.insertIfAbsent(externalId, MessageTypes.PAYMENT_SUCCESS.name, payload, processedAt))
        assertEquals(0, repo.insertIfAbsent(externalId, MessageTypes.PAYMENT_SUCCESS.name, payload, processedAt))

        val rows = jdbc.queryForList(
            "SELECT external_message_id, message_type, payload FROM incoming_messages WHERE external_message_id = ?",
            externalId,
        )
        assertEquals(1, rows.size)
        assertEquals(externalId, rows[0]["external_message_id"])
        assertEquals(MessageTypes.PAYMENT_SUCCESS.name, rows[0]["message_type"])
        assertEquals(
            objectMapper.readTree(payload),
            objectMapper.readTree(rows[0]["payload"].toString())
        )
        assertEquals(1, repo.count())
    }
}
