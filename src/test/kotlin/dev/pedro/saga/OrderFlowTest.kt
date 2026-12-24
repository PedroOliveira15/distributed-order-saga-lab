package dev.pedro.saga

import dev.pedro.saga.domain.DemoPolicy
import dev.pedro.saga.domain.Kind
import dev.pedro.saga.domain.Order
import dev.pedro.saga.domain.OrderFlow
import dev.pedro.saga.domain.Phase
import dev.pedro.saga.domain.Reason
import dev.pedro.saga.domain.Rejected
import dev.pedro.saga.domain.Zone
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class OrderFlowTest {
    @Test
    fun `complete only after booking`() {
        checkPath(Phase.COMPLETED,
            Kind.SUBMIT to Kind.RESERVE, Kind.RESERVED to Kind.CHARGE,
            Kind.CHARGED to Kind.BOOK, Kind.BOOKED to Kind.COMPLETED)
    }

    @Test
    fun `no compensation when nothing was reserved`() {
        checkPath(Phase.CANCELLED_STOCK,
            Kind.SUBMIT to Kind.RESERVE, Kind.OUT_OF_STOCK to Kind.CANCELLED_STOCK)
    }

    @Test
    fun `declined charge needs release but no refund`() {
        checkPath(Phase.CANCELLED_PAYMENT,
            Kind.SUBMIT to Kind.RESERVE, Kind.RESERVED to Kind.CHARGE,
            Kind.DECLINED to Kind.RELEASE, Kind.RELEASED to Kind.CANCELLED_PAYMENT)
    }

    @Test
    fun `shipping refusal triggers refund before release`() {
        checkPath(Phase.CANCELLED_SHIPPING,
            Kind.SUBMIT to Kind.RESERVE, Kind.RESERVED to Kind.CHARGE,
            Kind.CHARGED to Kind.BOOK, Kind.UNDELIVERABLE to Kind.REFUND,
            Kind.REFUNDED to Kind.RELEASE, Kind.RELEASED to Kind.CANCELLED_SHIPPING)
    }

    @Test
    fun `release cannot cancel an order while the refund is outstanding`() {
        assertRejected(Phase.AWAITING_REFUND, Kind.RELEASED)
        assertRejected(Phase.AWAITING_SHIPPING, Kind.REFUNDED)
    }

    @Test
    fun `only a submission can start a saga`() {
        Kind.entries.filterNot { it == Kind.SUBMIT }.forEach { assertRejected(null, it) }
    }

    @ParameterizedTest
    @EnumSource(Phase::class, names = ["COMPLETED", "CANCELLED_STOCK", "CANCELLED_PAYMENT", "CANCELLED_SHIPPING"])
    fun `terminal states cannot reopen`(phase: Phase) {
        Kind.entries.forEach { assertRejected(phase, it) }
    }

    @Test
    fun `amounts use integer cents and the limit is inclusive`() {
        val order = Order("o1", 4, Zone.LOCAL)
        assertEquals(5000, order.amountCents)
        assertEquals(Kind.CHARGED, DemoPolicy.charge(order))
        assertEquals(Kind.DECLINED, DemoPolicy.charge(order.copy(quantity = 5)))
    }

    @Test
    fun `shipping fixture is independent of payment amount`() {
        assertEquals(Kind.BOOKED, DemoPolicy.book(Order("o1", 3, Zone.LOCAL)))
        assertEquals(Kind.UNDELIVERABLE, DemoPolicy.book(Order("o2", 3, Zone.REMOTE)))
    }

    private fun checkPath(expected: Phase, vararg steps: Pair<Kind, Kind>) {
        var phase: Phase? = null
        for ((input, output) in steps) {
            val step = OrderFlow.next(phase, input)
            assertEquals(output, step.send)
            phase = step.phase
        }
        assertEquals(expected, phase)
    }

    private fun assertRejected(phase: Phase?, kind: Kind) {
        val error = assertThrows(Rejected::class.java) { OrderFlow.next(phase, kind) }
        assertEquals(Reason.UNEXPECTED_STEP, error.reason)
    }
}
