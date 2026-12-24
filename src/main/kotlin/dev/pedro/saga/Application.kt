package dev.pedro.saga

import dev.pedro.saga.messaging.Channel
import dev.pedro.saga.messaging.Role
import dev.pedro.saga.service.Handler
import dev.pedro.saga.service.Inventory
import dev.pedro.saga.service.OrderCoordinator
import dev.pedro.saga.service.Payments
import dev.pedro.saga.service.Shipping
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.kafka.listener.ConsumerRecordRecoverer
import org.springframework.kafka.listener.DefaultErrorHandler
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.util.backoff.FixedBackOff

@SpringBootApplication(proxyBeanMethods = false)
@EnableScheduling
class Application {
    @Bean
    fun role(@Value("\${saga.role}") name: String): Role = Role.valueOf(name)

    @Bean
    fun inputTopics(role: Role): Array<String> =
        Channel.entries.filter { it.reader == role }.map { it.topic }.toTypedArray()

    @Bean
    fun handler(role: Role, db: JdbcTemplate): Handler = when (role) {
        Role.ORDERS -> OrderCoordinator(db)
        Role.INVENTORY -> Inventory(db)
        Role.PAYMENTS -> Payments(db)
        Role.SHIPPING -> Shipping(db)
    }

    @Bean
    fun errors(): DefaultErrorHandler {
        // Business rejections have already been handled by the listener. Do not
        // silently acknowledge a record if storage is unavailable or code fails.
        val refuseToSkip = ConsumerRecordRecoverer { _, _ ->
            throw IllegalStateException("Record not committed")
        }
        return DefaultErrorHandler(refuseToSkip, FixedBackOff(1500, FixedBackOff.UNLIMITED_ATTEMPTS))
    }
}

fun main(args: Array<String>) {
    runApplication<Application>(*args)
}
