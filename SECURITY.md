# Security model

This is a disposable demonstration for a trusted workstation or a GitHub-hosted runner. Use only synthetic orders. The [verification script](scripts/verify.ps1) does not need a cloud account, broker credentials or a payment provider.

## Controls exercised by the lab

- **Database permissions.** Four restricted logins have `CONNECT` on their own databases. [Schema grants](database/init.sql) permit the payment worker to read and append ledger entries. The worker cannot update or delete them. The test checks these privileges before submitting an order.
- **Data integrity.** Bound SQL parameters, database constraints and a per-step inbox protect the business operations. A duplicate with a changed payload is quarantined. A refund reverses the amount stored on the original charge. The [contract](src/main/kotlin/dev/pedro/saga/messaging/Contract.kt) accepts only known keys, types, channels and roles, valid UTF-8 and a body of at most 1 KiB.
- **Data minimization.** Quarantine stores the topic, partition, offset and rejection reason. The broker still holds the original payload. Never submit credentials or personal information. Review logs before sharing.
- **Runtime isolation.** The [Compose network](compose.yaml) is internal and has no published ports. The four application containers run as UID 10001 with a read-only root filesystem, temporary scratch space, dropped capabilities and no privilege escalation. PostgreSQL credentials come from a new 32-byte random value for each login on each run.
- **Build integrity.** The [workflow](.github/workflows/verify.yml) uses a hosted runner, read-only repository access, no persisted checkout credentials, full action commit hashes, JDK signature verification and strict Maven checksums. Pull requests cannot write to the configured Maven cache. The runtime, Kafka and PostgreSQL images are pinned by digest. The [build context](.dockerignore) includes only the packaged application as input.

## Boundaries and production work

1. A user with Docker access can inspect the environment of local containers. Database initialization and the replay test require a privileged fixture account. Keep that capability out of application deployments. Use a secrets manager, short-lived credentials and separate administrative access.
2. The `local` profile allows plaintext Kafka in the isolated lab. There is no broker authorization in this setup. Topic and routing validation cannot authenticate senders. A production broker needs authenticated connections, encryption and per-service producer, consumer and group ACLs. Enforce database TLS with certificate checks as well.
3. Single-host, ephemeral storage has no disaster recovery guarantees. Plan replication, backups, retention, reconciliation, alerts for stalled orders and monitoring for failed publication attempts. Protect transcripts and limit the lifetime of inbox, outbox and quarantine data in line with the replay window.
4. The simulated ledger participates in a local transaction. A real payment API needs its own idempotency keys and reconciliation whenever the outcome of a charge or refund is uncertain.
5. Pinned versions still need review. Rebuild after checking dependency advisories and image updates. Read the [GitHub Actions security guidance](https://docs.github.com/en/actions/reference/security/secure-use) before adding new workflows.

## Reporting

Report sensitive issues through GitHub private vulnerability reporting when available. Keep credentials, live payloads and exploit details out of public issues. For a non-sensitive defect, include the commit, synthetic order ID and failed verification step.
