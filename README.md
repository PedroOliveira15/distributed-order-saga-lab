# Distributed Order Saga Lab

[![Order Saga CI](https://github.com/PedroOliveira15/distributed-order-saga-lab/actions/workflows/verify.yml/badge.svg?branch=main&event=push)](https://github.com/PedroOliveira15/distributed-order-saga-lab/actions/workflows/verify.yml) · [Português (Brasil)](README.pt-BR.md)

**What happens when an order has been charged, shipping refuses it, and the payment service is offline?** This Kotlin and Spring Boot lab stops the payment container after the charge and before the shipping decision. The coordinator keeps the stock reserved until the refund is confirmed. Replaying the refund command produces a second delivery and a single reversal.

Four independent JVM processes exchange records through **Apache Kafka**. Each owns a separate **PostgreSQL** database. The same Java 21 JAR runs in four roles to keep the code easy to compare. Stock, payments and shipping use deterministic business rules with fictitious data.

```mermaid
flowchart LR
    Client[Order request] -->|submit| O[Orders]
    O <-->|reserve / release| I[Inventory]
    O <-->|charge / refund| P[Payments]
    O <-->|book| S[Shipping]
    O -->|result| R[Terminal events]
```

All messages travel through Kafka. The [order state machine](src/main/kotlin/dev/pedro/saga/domain/OrderFlow.kt) decides what happens next. The [message listener](src/main/kotlin/dev/pedro/saga/messaging/DeliveryListener.kt) commits the inbox, business changes and outbox in one local transaction. The [publisher](src/main/kotlin/dev/pedro/saga/messaging/OutboxPublisher.kt) can deliver twice after a crash. The receiving service deduplicates each step by order ID and operation.

## Four orders, four outcomes

| Order | Scenario | Final event | Observable effect |
| --- | --- | --- | --- |
| A100 | 2 units, local delivery | `COMPLETED` | One shipment and a charge of 2,500 cents |
| B200 | 11 units, only 10 initially available | `CANCELLED_STOCK` | No payment attempt |
| C300 | 5 units, payment declined | `CANCELLED_PAYMENT` | All 5 units released |
| D400 | 3 units, unsupported destination | `CANCELLED_SHIPPING` | Refund of 3,750 cents, then 3 units released |

The final check reads the four events from Kafka and compares them with persisted state. **8 of 10 units remain available**. The net simulated charge is **2,500 cents**. The test also checks five quarantined records and verifies database privileges.

[Protocol and trade-offs](docs/protocol.md) · [Test evidence and failure injection](docs/verification.md) · [Security boundaries](SECURITY.md)

## 1. Download the project

```sh
git clone https://github.com/PedroOliveira15/distributed-order-saga-lab.git
cd distributed-order-saga-lab
```

Alternatively, [download the ZIP](https://github.com/PedroOliveira15/distributed-order-saga-lab/archive/refs/heads/main.zip), extract it and open a terminal in `distributed-order-saga-lab-main`. The directory should contain `pom.xml` and `compose.yaml`.

## 2. Check prerequisites

Use JDK 21, Maven 3.9+, PowerShell 7.4+ (`pwsh`) and a running Docker engine with Linux containers and Compose v2. Git is optional for ZIP downloads. The first run needs internet access to download dependencies and images.

```sh
java -version
mvn -version
pwsh -Version
docker info
docker compose version
```

Make sure Maven reports Java 21. On Windows, start Docker Desktop before the full run. You do not need separate Kafka or PostgreSQL installations, cloud credentials or a payment account.

## 3. Run the complete demonstration

From the project root on Windows, macOS or Linux, run this command.

```sh
pwsh -NoProfile -File ./scripts/verify.ps1
```

The [verification script](scripts/verify.ps1) builds the JAR, runs **27 Kotlin tests**, starts disposable infrastructure and sends the [order fixtures](fixtures/orders.txt). It pauses the workflow by stopping Payments, restarts it, forces one refund replay and checks the ledger, stock and Kafka results. Allow a few minutes for cold downloads. The script removes the demo containers, network, volumes and local worker images on exit.

Look for these lines near the end of a successful run.

```text
PASS | Payments stopped | D400 waiting for a refund | 5 units available
PASS | Payments restarted | D400 refunded 3750 cents before releasing 3 units
PASS | Two refund deliveries, one reversal | Net 2500 cents | 8 units available
PASS | Kafka terminal events | A100|COMPLETED,B200|CANCELLED_STOCK,C300|CANCELLED_PAYMENT,D400|CANCELLED_SHIPPING
```

For a fast check without Docker or PowerShell, run the Kotlin tests and package the JAR with Maven.

```sh
mvn -B -ntp -C "-DfailIfNoTests=true" clean verify
```

Expected result is `Tests run: 27, Failures: 0, Errors: 0, Skipped: 0` and `BUILD SUCCESS`. To run just the integration phase afterwards, add `-SkipBuild` to the PowerShell command.

## Running safely

[GitHub Actions](https://github.com/PedroOliveira15/distributed-order-saga-lab/actions/workflows/verify.yml) runs both phases on Linux with read-only repository access. Local passwords are random per run. The isolated Compose network publishes no ports. Broker traffic uses plaintext inside this local network. Keep real customer data and credentials out of the lab.

This is an **at-least-once** workflow with idempotent database effects. There is no live gateway, timeout-based cancellation or multi-broker failover. If a participant stays offline, the order remains pending. See [how to interpret failures](docs/verification.md#troubleshooting) and [what a production deployment would require](SECURITY.md).
