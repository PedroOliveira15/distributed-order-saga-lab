package dev.pedro.saga.service

import dev.pedro.saga.domain.Kind
import dev.pedro.saga.domain.Message
import dev.pedro.saga.domain.OrderFlow
import dev.pedro.saga.domain.Phase
import dev.pedro.saga.domain.Reason
import dev.pedro.saga.domain.requireMatch
import org.springframework.jdbc.core.JdbcTemplate

class OrderCoordinator(private val db: JdbcTemplate) : Handler {
    override fun handle(message: Message): Kind {
        val (kind, order) = message
        val row = db.queryForList(
            "SELECT quantity, zone, phase FROM order_state WHERE order_id = ? FOR UPDATE", order.id
        ).singleOrNull()
        if (row != null) {
            requireMatch(row["quantity"] == order.quantity && row["zone"] == order.zone.name, Reason.CONFLICT)
        }

        val step = OrderFlow.next(row?.let { Phase.valueOf(it["phase"] as String) }, kind)
        if (row == null) {
            db.update(
                "INSERT INTO order_state(order_id, quantity, zone, phase) VALUES (?, ?, ?, ?)",
                order.id, order.quantity, order.zone.name, step.phase.name
            )
        } else {
            check(db.update("UPDATE order_state SET phase = ? WHERE order_id = ?", step.phase.name, order.id) == 1)
        }
        db.update(
            "INSERT INTO transition_log(order_id, received, phase, emitted) VALUES (?, ?, ?, ?)",
            order.id, kind.name, step.phase.name, step.send.name
        )
        return step.send
    }
}
