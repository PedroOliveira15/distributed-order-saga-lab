package dev.pedro.saga.service

import dev.pedro.saga.domain.DemoPolicy
import dev.pedro.saga.domain.Kind
import dev.pedro.saga.domain.Message
import dev.pedro.saga.domain.Reason
import dev.pedro.saga.domain.Rejected
import dev.pedro.saga.domain.requireMatch
import org.springframework.jdbc.core.JdbcTemplate

// A local ledger stands in for a payment provider. No network call or real money.
class Payments(private val db: JdbcTemplate) : Handler {
    override fun handle(message: Message): Kind {
        val (kind, order) = message
        val result = when (kind) {
            Kind.CHARGE -> DemoPolicy.charge(order)
            Kind.REFUND -> Kind.REFUNDED
            else -> throw Rejected(Reason.UNEXPECTED_STEP)
        }
        val amount = when (result) {
            Kind.CHARGED -> order.amountCents
            Kind.REFUNDED -> {
                // Reverse the amount actually recorded, even if the price rule later changes.
                val charge = db.queryForList(
                    """SELECT amount_cents, quantity, zone FROM ledger
                       WHERE order_id = ? AND entry = 'CHARGED'""",
                    order.id
                ).singleOrNull() ?: throw Rejected(Reason.UNEXPECTED_STEP)
                requireMatch(charge["quantity"] == order.quantity && charge["zone"] == order.zone.name, Reason.CONFLICT)
                -(charge["amount_cents"] as Int)
            }
            else -> 0
        }
        db.update(
            "INSERT INTO ledger(order_id, entry, quantity, zone, amount_cents) VALUES (?, ?, ?, ?, ?)",
            order.id, result.name, order.quantity, order.zone.name, amount
        )
        return result
    }
}
