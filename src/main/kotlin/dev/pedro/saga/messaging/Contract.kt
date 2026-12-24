package dev.pedro.saga.messaging

import dev.pedro.saga.domain.Kind
import dev.pedro.saga.domain.Message
import dev.pedro.saga.domain.Order
import dev.pedro.saga.domain.Reason
import dev.pedro.saga.domain.Rejected
import dev.pedro.saga.domain.Zone
import dev.pedro.saga.domain.requireMatch
import tools.jackson.core.JacksonException
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper
import java.nio.charset.CharacterCodingException

enum class Role { ORDERS, INVENTORY, PAYMENTS, SHIPPING }

enum class Channel(val topic: String, val reader: Role?) {
    REQUESTS("saga.submit.v1", Role.ORDERS),
    INVENTORY("saga.inventory.v1", Role.INVENTORY),
    STOCK_REPLIES("saga.inventory.replies.v1", Role.ORDERS),
    PAYMENTS("saga.payments.v1", Role.PAYMENTS),
    PAYMENT_REPLIES("saga.payments.replies.v1", Role.ORDERS),
    SHIPPING("saga.shipping.v1", Role.SHIPPING),
    SHIPPING_REPLIES("saga.shipping.replies.v1", Role.ORDERS),
    RESULTS("saga.results.v1", null);

    companion object {
        fun forKind(kind: Kind): Channel = when (kind) {
            Kind.SUBMIT -> REQUESTS
            Kind.RESERVE, Kind.RELEASE -> INVENTORY
            Kind.RESERVED, Kind.OUT_OF_STOCK, Kind.RELEASED -> STOCK_REPLIES
            Kind.CHARGE, Kind.REFUND -> PAYMENTS
            Kind.CHARGED, Kind.DECLINED, Kind.REFUNDED -> PAYMENT_REPLIES
            Kind.BOOK -> SHIPPING
            Kind.BOOKED, Kind.UNDELIVERABLE -> SHIPPING_REPLIES
            Kind.COMPLETED, Kind.CANCELLED_PAYMENT, Kind.CANCELLED_STOCK, Kind.CANCELLED_SHIPPING -> RESULTS
        }
    }
}

object Contract {
    private val json = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .build()

    fun encode(message: Message): String = with(message.order) {
        json.writeValueAsString(mapOf(
            "type" to message.kind.name, "orderId" to id, "quantity" to quantity, "zone" to zone.name
        ))
    }

    fun decode(role: Role, topic: String, key: String?, payload: ByteArray?): Message {
        if (payload == null || payload.size !in 1..1024) throw Rejected(Reason.INVALID_INPUT)
        val message = try {
            val data = json.readTree(payload.decodeToString(throwOnInvalidSequence = true))
            require(data.isObject && data.size() == 4 && data.path("quantity").isInt)
            fun text(name: String): String {
                val field = data.path(name)
                require(field.isString)
                return field.asString()
            }
            val order = Order(text("orderId"), data.path("quantity").asInt(), Zone.valueOf(text("zone")))
            Message(Kind.valueOf(text("type")), order)
        } catch (_: JacksonException) {
            throw Rejected(Reason.INVALID_INPUT)
        } catch (_: CharacterCodingException) {
            throw Rejected(Reason.INVALID_INPUT)
        } catch (_: IllegalArgumentException) {
            throw Rejected(Reason.INVALID_INPUT)
        }

        requireMatch(key == message.order.id, Reason.KEY_MISMATCH)
        val expected = Channel.forKind(message.kind)
        requireMatch(expected.reader == role && expected.topic == topic, Reason.WRONG_CHANNEL)
        return message
    }
}
