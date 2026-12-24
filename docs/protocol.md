# How the order saga works

The [state machine](../src/main/kotlin/dev/pedro/saga/domain/OrderFlow.kt) is the authority for the next step. Each service connects to its own database and subscribes to the input topics defined for its role. The [Compose file](../compose.yaml) starts one Spring Boot process for each role from the same JAR.

## Wire contract

All topics use a UTF-8 order ID as the Kafka key. Values are JSON objects. For example, the [fixture](../fixtures/orders.txt) contains a request for three units.

```json
{"type":"SUBMIT","orderId":"D400","quantity":3,"zone":"REMOTE"}
```

The local producer separates key and value with `|`. The separator is part of the CLI fixture. The [decoder](../src/main/kotlin/dev/pedro/saga/messaging/Contract.kt) limits values to 1 KiB. An ID contains 1–64 ASCII letters, digits, underscores or hyphens. Quantity is an integer from 1 to 100. The zone is `LOCAL` or `REMOTE`. Every message repeats these immutable fields. Prices are assigned by the payment simulator in integer cents.

| Kafka topic | Producer → consumer | Allowed message types |
| --- | --- | --- |
| `saga.submit.v1` | Client → Orders | `SUBMIT` |
| `saga.inventory.v1` | Orders → Inventory | `RESERVE`, `RELEASE` |
| `saga.inventory.replies.v1` | Inventory → Orders | `RESERVED`, `OUT_OF_STOCK`, `RELEASED` |
| `saga.payments.v1` | Orders → Payments | `CHARGE`, `REFUND` |
| `saga.payments.replies.v1` | Payments → Orders | `CHARGED`, `DECLINED`, `REFUNDED` |
| `saga.shipping.v1` | Orders → Shipping | `BOOK` |
| `saga.shipping.replies.v1` | Shipping → Orders | `BOOKED`, `UNDELIVERABLE` |
| `saga.results.v1` | Orders → observer | `COMPLETED`, `CANCELLED_STOCK`, `CANCELLED_PAYMENT`, `CANCELLED_SHIPPING` |

## Compensation after a shipping refusal

```mermaid
sequenceDiagram
    participant O as Orders
    participant I as Inventory
    participant P as Payments
    participant S as Shipping
    O->>I: RESERVE 3
    I-->>O: RESERVED
    O->>P: CHARGE
    P-->>O: CHARGED (3750 cents)
    Note over P: Payments stops
    O->>S: BOOK
    S-->>O: UNDELIVERABLE
    O->>P: REFUND via Kafka
    Note over O: AWAITING_REFUND
    Note over P: Payments restarts
    P-->>O: REFUNDED
    O->>I: RELEASE 3
    I-->>O: RELEASED
    Note over O: CANCELLED_SHIPPING
```

Arrows represent Kafka records. The coordinator never calls a participant's database. A stock refusal ends the saga immediately. A declined charge requires only a stock release. A shipping refusal requires a refund and then a release. The payment simulator appends the negative of the original charge. A completed order keeps its allocation and booked shipment.

## Delivery guarantees

1. The [listener](../src/main/kotlin/dev/pedro/saga/messaging/DeliveryListener.kt) validates the key, channel, role and message shape. The service writes the inbox receipt, local changes and outbound record in one database transaction. The Kafka listener uses record acknowledgment with auto-commit disabled.
2. A retry can arrive with a new Kafka offset. Each database uses `(order_id, kind)` as its logical key. An identical replay increments the delivery counter. A different quantity or zone causes a conflict. This works because an order ID is never reused and a step occurs at most once per order. Multiple installments or split shipments would need a distinct operation ID.
3. The [publisher](../src/main/kotlin/dev/pedro/saga/messaging/OutboxPublisher.kt) claims a row with `FOR UPDATE SKIP LOCKED` and a 30-second lease. It releases the database lock before contacting Kafka. A broker acknowledgment allows the matching attempt to mark the row published. If the process crashes between these operations, another delivery is possible. Consumers of the results topic must also deduplicate.
4. A malformed message or invalid transition goes to the service's quarantine table with a reason and a Kafka position. The rejected business transaction rolls back before the quarantine record is written. The raw payload stays out of that table. Infrastructure failures leave the record retryable and can block its partition.

## Operating limits

The single broker, single partition per topic and single PostgreSQL host make this exercise reproducible. They do not provide high availability. A permanently missing participant leaves an order waiting. A live design would need deadlines, reconciliation, monitored quarantine and outbox age, authenticated producers, and provider-side idempotency for real money movements. The local ledger simulates payments in PostgreSQL. No payment gateway is connected.

[Orchestration](https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/saga-orchestration.html) · [Transactional outbox](https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/transactional-outbox.html) · [Spring Kafka listener behavior](https://docs.spring.io/spring-kafka/reference/kafka/receiving-messages/message-listener-container.html) · [PostgreSQL row locking](https://www.postgresql.org/docs/current/sql-select.html)
