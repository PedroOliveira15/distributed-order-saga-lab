package dev.pedro.saga.domain

enum class Phase {
    AWAITING_STOCK, AWAITING_PAYMENT, AWAITING_SHIPPING,
    AWAITING_REFUND, RELEASING_AFTER_DECLINE, RELEASING_AFTER_REFUND,
    COMPLETED, CANCELLED_STOCK, CANCELLED_PAYMENT, CANCELLED_SHIPPING
}

data class Transition(val phase: Phase, val send: Kind)

object OrderFlow {
    // Only a reply to the current step can advance the saga. The two release
    // phases preserve the reason for cancellation across process restarts.
    private val routes: Map<Pair<Phase?, Kind>, Transition> = mapOf(
        (null to Kind.SUBMIT) to Transition(Phase.AWAITING_STOCK, Kind.RESERVE),
        (Phase.AWAITING_STOCK to Kind.RESERVED) to Transition(Phase.AWAITING_PAYMENT, Kind.CHARGE),
        (Phase.AWAITING_STOCK to Kind.OUT_OF_STOCK) to Transition(Phase.CANCELLED_STOCK, Kind.CANCELLED_STOCK),
        (Phase.AWAITING_PAYMENT to Kind.CHARGED) to Transition(Phase.AWAITING_SHIPPING, Kind.BOOK),
        (Phase.AWAITING_PAYMENT to Kind.DECLINED) to Transition(Phase.RELEASING_AFTER_DECLINE, Kind.RELEASE),
        (Phase.AWAITING_SHIPPING to Kind.BOOKED) to Transition(Phase.COMPLETED, Kind.COMPLETED),
        (Phase.AWAITING_SHIPPING to Kind.UNDELIVERABLE) to Transition(Phase.AWAITING_REFUND, Kind.REFUND),
        (Phase.AWAITING_REFUND to Kind.REFUNDED) to Transition(Phase.RELEASING_AFTER_REFUND, Kind.RELEASE),
        (Phase.RELEASING_AFTER_DECLINE to Kind.RELEASED) to Transition(Phase.CANCELLED_PAYMENT, Kind.CANCELLED_PAYMENT),
        (Phase.RELEASING_AFTER_REFUND to Kind.RELEASED) to Transition(Phase.CANCELLED_SHIPPING, Kind.CANCELLED_SHIPPING)
    )

    fun next(current: Phase?, received: Kind): Transition =
        routes[current to received] ?: throw Rejected(Reason.UNEXPECTED_STEP)
}
