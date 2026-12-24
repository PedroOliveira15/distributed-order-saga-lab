package dev.pedro.saga.service

import dev.pedro.saga.domain.DemoPolicy
import dev.pedro.saga.domain.Kind
import dev.pedro.saga.domain.Message
import dev.pedro.saga.domain.Reason
import dev.pedro.saga.domain.requireMatch
import org.springframework.jdbc.core.JdbcTemplate

class Shipping(private val db: JdbcTemplate) : Handler {
    override fun handle(message: Message): Kind {
        requireMatch(message.kind == Kind.BOOK, Reason.UNEXPECTED_STEP)
        val decision = DemoPolicy.book(message.order)
        db.update(
            "INSERT INTO booking(order_id, zone, status) VALUES (?, ?, ?)",
            message.order.id, message.order.zone.name, decision.name
        )
        return decision
    }
}
