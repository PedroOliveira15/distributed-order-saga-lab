package dev.pedro.saga.service

import dev.pedro.saga.domain.Kind
import dev.pedro.saga.domain.Message
import dev.pedro.saga.domain.Order
import dev.pedro.saga.domain.Reason
import dev.pedro.saga.domain.Rejected
import dev.pedro.saga.domain.requireMatch
import org.springframework.jdbc.core.JdbcTemplate

class Inventory(private val db: JdbcTemplate) : Handler {
    override fun handle(message: Message): Kind = when (message.kind) {
        Kind.RESERVE -> reserve(message.order)
        Kind.RELEASE -> release(message.order)
        else -> throw Rejected(Reason.UNEXPECTED_STEP)
    }

    private fun reserve(order: Order): Kind {
        // The predicate and decrement execute under the same row lock.
        val held = db.update(
            "UPDATE stock SET available = available - ? WHERE sku = 'SENSOR' AND available >= ?",
            order.quantity, order.quantity
        ) == 1
        db.update(
            "INSERT INTO reservation(order_id, quantity, zone, status) VALUES (?, ?, ?, ?)",
            order.id, order.quantity, order.zone.name, if (held) "RESERVED" else "DENIED"
        )
        return if (held) Kind.RESERVED else Kind.OUT_OF_STOCK
    }

    private fun release(order: Order): Kind {
        val changed = db.update(
            """UPDATE reservation SET status = 'RELEASED'
               WHERE order_id = ? AND quantity = ? AND zone = ? AND status = 'RESERVED'""",
            order.id, order.quantity, order.zone.name
        )
        requireMatch(changed == 1, Reason.UNEXPECTED_STEP)
        check(db.update("UPDATE stock SET available = available + ? WHERE sku = 'SENSOR'", order.quantity) == 1)
        return Kind.RELEASED
    }
}
