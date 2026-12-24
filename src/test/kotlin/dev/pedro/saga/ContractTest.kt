package dev.pedro.saga

import dev.pedro.saga.domain.Kind
import dev.pedro.saga.domain.Message
import dev.pedro.saga.domain.Order
import dev.pedro.saga.domain.Reason
import dev.pedro.saga.domain.Rejected
import dev.pedro.saga.domain.Zone
import dev.pedro.saga.messaging.Channel
import dev.pedro.saga.messaging.Contract
import dev.pedro.saga.messaging.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class ContractTest {
    private val order = Order("x-01", 2, Zone.LOCAL)
    private val valid = """{"type":"SUBMIT","orderId":"x-01","quantity":2,"zone":"LOCAL"}"""

    @Test
    fun `all internal messages round trip only on their own channels`() {
        for (kind in Kind.entries) {
            val msg = Message(kind, order)
            val route = Channel.forKind(kind)
            val bytes = Contract.encode(msg).encodeToByteArray()
            for (channel in Channel.entries) {
                val reader = channel.reader ?: continue
                if (channel == route) {
                    assertEquals(msg, Contract.decode(reader, channel.topic, order.id, bytes))
                } else {
                    val failure = assertThrows(Rejected::class.java) {
                        Contract.decode(reader, channel.topic, order.id, bytes)
                    }
                    assertEquals(Reason.WRONG_CHANNEL, failure.reason)
                }
            }
        }
    }

    @Test
    fun `a client cannot publish a reply as an order`() {
        assertInvalid(valid.replace("SUBMIT", "CHARGED"), Reason.WRONG_CHANNEL)
    }

    @Test
    fun `other roles cannot consume a valid order`() {
        val error = assertThrows(Rejected::class.java) {
            Contract.decode(Role.PAYMENTS, Channel.REQUESTS.topic, order.id, valid.encodeToByteArray())
        }
        assertEquals(Reason.WRONG_CHANNEL, error.reason)
    }

    @Test
    fun `missing or mismatched routing key is rejected`() {
        for (key in listOf(null, "", "X-01", "different")) {
            val error = assertThrows(Rejected::class.java) { decode(valid.encodeToByteArray(), key) }
            assertEquals(Reason.KEY_MISMATCH, error.reason)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["0", "-1", "101", "2147483648", "true", "null", "2.0", "\"2\""])
    fun `reject non-integral or out of range quantities`(raw: String) {
        assertInvalid(valid.replace(":2,", ":$raw,"))
    }

    @Test
    fun `reject malformed duplicate or extra fields and trailing tokens`() {
        for (value in listOf("{", "[]", " ", valid + "{}", valid.replace("{", "{\"type\":\"SUBMIT\","),
            valid.replace("{", "{\"customer\":\"sensitive\","), valid.replace("LOCAL", "UNKNOWN"),
            valid.replace("x-01", "x/01"), valid.replace("x-01", "A".repeat(65)))) {
            assertInvalid(value)
        }
    }

    @Test
    fun `tombstones invalid UTF-8 and oversized bodies fail closed`() {
        for (bytes in listOf(null, byteArrayOf(), byteArrayOf(-1), valid.padEnd(1025).encodeToByteArray())) {
            val problem = assertThrows(Rejected::class.java) { decode(bytes) }
            assertEquals(Reason.INVALID_INPUT, problem.reason)
        }
    }

    @Test
    fun `maximum valid size and quantity are accepted`() {
        val result = decode(valid.replace(":2,", ":100,").padEnd(1024).encodeToByteArray())
        assertEquals(order.copy(quantity = 100), result.order)
    }

    private fun assertInvalid(body: String, reason: Reason = Reason.INVALID_INPUT) {
        val problem = assertThrows(Rejected::class.java) { decode(body.encodeToByteArray()) }
        assertEquals(reason, problem.reason)
        assertEquals(reason.name, problem.message)
    }

    private fun decode(body: ByteArray?, key: String? = order.id): Message =
        Contract.decode(Role.ORDERS, Channel.REQUESTS.topic, key, body)
}
