# Verification guide

[English](../README.md) · [Português](../README.pt-BR.md) · [CI history](https://github.com/PedroOliveira15/distributed-order-saga-lab/actions/workflows/verify.yml) · [Executable checks](../scripts/verify.ps1)

## What to inspect

Run `pwsh -NoProfile -File ./scripts/verify.ps1` from the repository root. The script returns a nonzero exit code on a failed check. It uses one isolated Compose project per run and queries actual Kafka records and PostgreSQL rows. For evidence tied to a commit, select a run in **CI history** and open the two verification steps.

| Layer | Evidence |
| --- | --- |
| [OrderFlowTest](../src/test/kotlin/dev/pedro/saga/OrderFlowTest.kt) | 12 cases for the four paths, invalid transitions, terminal states and policy boundaries |
| [ContractTest](../src/test/kotlin/dev/pedro/saga/ContractTest.kt) | 15 cases covering routing, invalid keys, malformed or oversized payloads, numeric types and limits |
| Docker Compose | Four orders, a service outage, a replay after acknowledgment, five quarantined records and database privilege checks |

The 27 JUnit results exclude the Docker checks. Kafka uses eight single-partition topics, and PostgreSQL starts with ten units of a single product. One unit costs 1,250 cents. The simulator declines charges over 5,000 cents. Only the `LOCAL` zone can be booked.

## Reproduce the failure

1. Orders, Inventory and Payments start first. Submit the [fixtures](../fixtures/orders.txt). Orders A100 and D400 wait for shipping, while B200 and C300 have already been cancelled. Two units are allocated to A100 and three to D400.
2. Stop the Payments container and then start Shipping. Shipping accepts A100 and rejects D400. The outbox records a successful Kafka publish of `REFUND`. Orders is now in `AWAITING_REFUND` for D400. There are zero refunds and five available units.
3. Restart Payments. The pending command appends the reversal. The coordinator waits for `REFUNDED` before requesting the stock release. The reservation moves to `RELEASED` and eight units become available.
4. The test uses its local database administrator to reopen only the D400 refund outbox row. This simulates loss of the publication marker after the broker acknowledgment. The second delivery reaches the same inbox. It creates no additional ledger entry, refund reply or stock release.

The outage is a real container stop. The replay is an injected condition. The test does not rely on a crash happening at a particular instruction.

## Observed state after replay

| Check | Expected value |
| --- | --- |
| D400 command and outcome history | `RESERVE → CHARGE → BOOK → REFUND → RELEASE → CANCELLED_SHIPPING` |
| D400 payment ledger in cents | `CHARGED +3750` and `REFUNDED -3750`, net 0 |
| D400 refund deliveries / refund ledger entries / release deliveries | 2 / 1 / 1 |
| Stock across all orders | 8 available, 2 allocated to the single completed order |
| All payment entries | Four entries, including a zero-value decline, net 2,500 cents |
| Coordinator history | 16 transitions across four orders |
| Unpublished outbox rows | 0 in each of the four databases |
| Results topic | Four keyed records with original quantities and zones, end offset 4 |

```text
PASS | Four database roles isolated | Payments ledger is append-only for the worker
PASS | Stock refusal avoided a charge | Decline released stock | Five bad records quarantined
PASS | Payments stopped | D400 waiting for a refund | 5 units available
PASS | Payments restarted | D400 refunded 3750 cents before releasing 3 units
PASS | Two refund deliveries, one reversal | Net 2500 cents | 8 units available
PASS | Kafka terminal events | A100|COMPLETED,B200|CANCELLED_STOCK,C300|CANCELLED_PAYMENT,D400|CANCELLED_SHIPPING
```

## Rejection paths

An identical D400 submission increments its delivery count to two. The next submission changes the quantity and goes to quarantine. The remaining rejected records exercise zero quantity, an attempted reply on the submission topic, a mismatched key and a release reply for unknown order Z900. Z900 has no committed inbox entry. The script checks the exact set of rejection reasons in Orders and empty quarantine tables in the other services.

## Troubleshooting

- **Maven compilation fails.** Run `mvn -version` and check that the Java runtime is JDK 21. The first build must be able to reach Maven Central.
- **PowerShell is unavailable.** Install PowerShell 7.4 or later and use `pwsh`. Windows PowerShell 5.1 cannot run the verification script.
- **Compose reports missing variables.** Start the script from the repository root. It creates all local passwords for you. Running Compose directly skips this step.
- **A service fails or a wait expires.** Check Docker capacity for a broker, PostgreSQL and four JVMs. Review the failing query and the recent service output before retrying. The script removes its resources on normal exit and handled errors.
- **The terminal closed abruptly.** Use `docker compose ls -a` to identify the unique `order-saga-` project printed by your run. Remove only that project through Docker Desktop. Do not prune shared Docker resources.
