package dev.pedro.saga.messaging

import dev.pedro.saga.domain.Kind
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

@Component
class OutboxPublisher(
    private val db: JdbcTemplate,
    private val kafka: KafkaTemplate<String, String>
) {
    @Scheduled(fixedDelay = 150)
    fun publishOne() {
        // Claim with a single autocommit statement. Never hold the SQL lock
        // while waiting for Kafka. A crashed publisher leaves an expiring lease.
        val row = db.queryForList(
            """UPDATE outbox SET available_at = now() + interval '30 seconds', attempts = attempts + 1
               WHERE (order_id, kind) = (
                   SELECT order_id, kind FROM outbox
                    WHERE published_at IS NULL AND available_at <= now()
                    ORDER BY available_at, order_id, kind LIMIT 1 FOR UPDATE SKIP LOCKED
               )
               RETURNING order_id, kind, body, attempts"""
        ).singleOrNull() ?: return

        val id = row["order_id"] as String
        val kind = Kind.valueOf(row["kind"] as String)
        kafka.send(Channel.forKind(kind).topic, id, row["body"] as String).get(15, TimeUnit.SECONDS)

        // A crash here can cause a second delivery. The receiving inbox guards
        // the business effect. The attempt number fences a stale publisher.
        db.update(
            """UPDATE outbox SET published_at = now()
               WHERE order_id = ? AND kind = ? AND attempts = ? AND published_at IS NULL""",
            id, kind.name, row["attempts"]
        )
    }
}
