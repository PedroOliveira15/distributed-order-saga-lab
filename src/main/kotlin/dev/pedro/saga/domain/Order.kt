package dev.pedro.saga.domain

enum class Zone { LOCAL, REMOTE }

// A single synthetic product. Prices come from the service, never from the caller.
data class Order(val id: String, val quantity: Int, val zone: Zone) {
    init {
        require(ID.matches(id) && quantity in 1..100) { "Invalid order" }
    }

    val amountCents: Int get() = quantity * UNIT_CENTS

    companion object {
        private val ID = Regex("[A-Za-z0-9_-]{1,64}")
        private const val UNIT_CENTS = 1250
    }
}

enum class Kind {
    SUBMIT,
    RESERVE, RESERVED, OUT_OF_STOCK,
    CHARGE, CHARGED, DECLINED,
    BOOK, BOOKED, UNDELIVERABLE,
    REFUND, REFUNDED,
    RELEASE, RELEASED,
    COMPLETED, CANCELLED_STOCK, CANCELLED_PAYMENT, CANCELLED_SHIPPING
}

data class Message(val kind: Kind, val order: Order)

enum class Reason { INVALID_INPUT, WRONG_CHANNEL, KEY_MISMATCH, CONFLICT, UNEXPECTED_STEP }

class Rejected(val reason: Reason) : RuntimeException(reason.name)

fun requireMatch(condition: Boolean, reason: Reason) {
    if (!condition) throw Rejected(reason)
}

object DemoPolicy {
    fun charge(order: Order) = if (order.amountCents <= 5000) Kind.CHARGED else Kind.DECLINED
    fun book(order: Order) = if (order.zone == Zone.LOCAL) Kind.BOOKED else Kind.UNDELIVERABLE
}
