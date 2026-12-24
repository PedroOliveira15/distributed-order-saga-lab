package dev.pedro.saga.service

import dev.pedro.saga.domain.Kind
import dev.pedro.saga.domain.Message

// The listener supplies one local transaction for the inbox, work and outbox.
fun interface Handler {
    fun handle(message: Message): Kind
}
