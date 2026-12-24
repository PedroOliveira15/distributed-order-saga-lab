package dev.pedro.saga.messaging

import dev.pedro.saga.domain.Message
import dev.pedro.saga.domain.Reason
import dev.pedro.saga.domain.Rejected
import dev.pedro.saga.service.Handler
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

@Component
class DeliveryListener(
    private val db: JdbcTemplate,
    private val tx: TransactionTemplate,
    private val role: Role,
    private val handler: Handler
) {
    @KafkaListener(topics = ["#{@inputTopics}"])
    fun receive(record: ConsumerRecord<String, ByteArray>) {
        try {
            val message = Contract.decode(role, record.topic(), record.key(), record.value())
            tx.executeWithoutResult {
                if (firstDelivery(message)) {
                    val outgoing = Message(handler.handle(message), message.order)
                    db.update(
                        "INSERT INTO outbox(order_id, kind, body) VALUES (?, ?, ?)",
                        outgoing.order.id, outgoing.kind.name, Contract.encode(outgoing)
                    )
                }
            }
        } catch (rejection: Rejected) {
            // The business transaction has rolled back. Keep only a replay pointer.
            // A failed quarantine write propagates so the consumer retries.
            db.update(
                """INSERT INTO quarantine(topic, partition_id, record_offset, reason)
                   VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING""",
                record.topic(), record.partition(), record.offset(), rejection.reason.name
            )
        }
    }

    private fun firstDelivery(message: Message): Boolean {
        val (kind, order) = message
        // One logical step per kind in this workflow. A divergent replay cannot
        // mutate the saved payload or consume a later step's idempotency key.
        val row = db.queryForList(
            """INSERT INTO inbox(order_id, kind, quantity, zone) VALUES (?, ?, ?, ?)
               ON CONFLICT (order_id, kind) DO UPDATE
                  SET deliveries = inbox.deliveries + 1
                WHERE inbox.quantity = EXCLUDED.quantity AND inbox.zone = EXCLUDED.zone
               RETURNING deliveries""",
            order.id, kind.name, order.quantity, order.zone.name
        ).singleOrNull() ?: throw Rejected(Reason.CONFLICT)
        return row["deliveries"] == 1
    }
}
