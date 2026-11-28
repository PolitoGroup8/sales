package it.polito.wa2.group8.sales.repository

import it.polito.wa2.group8.sales.RepositoryTestBase
import it.polito.wa2.group8.sales.messaging.constant.MessageTypes
import it.polito.wa2.group8.sales.repositories.OutgoingMessagesRepoI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.OffsetDateTime
import java.util.UUID

class OutgoingMessagesRepositoryTest : RepositoryTestBase() {

    @Autowired
    lateinit var repo: OutgoingMessagesRepoI

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Test
    fun `findPendingMessages returns only unpublished messages in creation order`() {
        val now = OffsetDateTime.now()
        val oldest = UUID.randomUUID()
        val newest = UUID.randomUUID()
        val published = UUID.randomUUID()
        insert(oldest, now.minusMinutes(5), null)
        insert(newest, now.minusMinutes(1), null)
        insert(published, now.minusMinutes(10), now)

        val pending = repo.findAllByPublishedAtIsNullOrderByCreatedAtAsc()

        assertEquals(listOf(oldest, newest), pending.map { it.id })
        assertEquals(listOf(MessageTypes.ORDER_PAID.name, MessageTypes.ORDER_PAID.name), pending.map { it.messageType })
        assertEquals(listOf("{}", "{}"), pending.map { it.payload })
    }

    private fun insert(id: UUID, createdAt: OffsetDateTime, publishedAt: OffsetDateTime?) {
        jdbc.update(
            """
                INSERT INTO outgoing_messages (id, message_type, payload, created_at, published_at)
                VALUES (?, ?, ?::jsonb, ?, ?)
            """.trimIndent(),
            id,
            MessageTypes.ORDER_PAID.name,
            "{}",
            Timestamp.from(createdAt.toInstant()),
            publishedAt?.let { Timestamp.from(it.toInstant()) },
        )
    }
}
