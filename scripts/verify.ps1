#Requires -Version 7.4
param([switch]$SkipBuild)

Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$project = 'order-saga-' + [guid]::NewGuid().ToString('N')
$compose = @('compose', '--project-name', $project, '--file', 'compose.yaml')
$broker = @('exec', '-T', 'kafka')
$bootstrap = @('--bootstrap-server', 'kafka:9092')
$started = $false
$previous = @{}

function Get-SagaValue([string]$Database, [string]$Query) {
    $lines = docker @compose exec -T postgres psql -X -qAt -v ON_ERROR_STOP=1 -U postgres -d $Database -c $Query
    return $lines -join ','
}

function Assert-SagaValue([string]$Database, [string]$Query, [string]$Expected) {
    $actual = Get-SagaValue $Database $Query
    if ($actual -cne $Expected) { throw "$Database expected [$Expected] but got [$actual] for $Query" }
}

function Wait-SagaValue([string]$Database, [string]$Query, [string]$Expected) {
    $timer = [Diagnostics.Stopwatch]::StartNew()
    do {
        $actual = Get-SagaValue $Database $Query
        if ($actual -ceq $Expected) { return }
        Start-Sleep -Milliseconds 750
    } while ($timer.Elapsed.TotalSeconds -lt 120)
    throw "$Database timed out waiting for [$Expected]. Got [$actual] for $Query"
}

function Send-SagaRecords([string]$Topic, [string[]]$Records) {
    $Records | docker @compose @broker /opt/kafka/bin/kafka-console-producer.sh @bootstrap --topic $Topic --reader-property parse.key=true --reader-property 'key.separator=|'
}

Push-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
try {
    if (-not $SkipBuild) {
        mvn -B -ntp -C "-DfailIfNoTests=true" clean verify
    }
    if (-not (Test-Path -LiteralPath 'target/order-saga.jar' -PathType Leaf)) { throw 'Build the JAR first.' }

    foreach ($role in @('ADMIN', 'ORDERS', 'INVENTORY', 'PAYMENTS', 'SHIPPING')) {
        $key = "LAB_$($role)_PASSWORD"
        $previous[$key] = [Environment]::GetEnvironmentVariable($key)
        $secret = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
        [Environment]::SetEnvironmentVariable($key, $secret)
    }
    docker @compose config --quiet
    $started = $true
    docker @compose up -d --wait --wait-timeout 150 kafka postgres
    $topics = @(
        'saga.submit.v1', 'saga.results.v1',
        'saga.inventory.v1', 'saga.inventory.replies.v1',
        'saga.payments.v1', 'saga.payments.replies.v1',
        'saga.shipping.v1', 'saga.shipping.replies.v1'
    )
    foreach ($topic in $topics) {
        docker @compose @broker /opt/kafka/bin/kafka-topics.sh @bootstrap --create --topic $topic --partitions 1 --replication-factor 1
    }

    $access = @'
SELECT r.rolname, d.datname
FROM pg_roles r CROSS JOIN pg_database d
WHERE r.rolname IN ('orders_app','inventory_app','payments_app','shipping_app')
  AND has_database_privilege(r.rolname, d.datname, 'CONNECT') AND d.datallowconn
ORDER BY r.rolname, d.datname;
'@
    Assert-SagaValue orders $access 'inventory_app|inventory,orders_app|orders,payments_app|payments,shipping_app|shipping'
    Assert-SagaValue payments "SELECT has_table_privilege('payments_app','ledger','UPDATE') OR has_table_privilege('payments_app','ledger','DELETE')" 'f'
    Write-Host 'PASS | Four database roles isolated | Payments ledger is append-only for the worker'

    # Delay Shipping so the test can stop Payments after the charges are durable.
    docker @compose up -d --build --no-deps orders inventory payments
    Send-SagaRecords 'saga.submit.v1' (Get-Content -LiteralPath ./fixtures/orders.txt)
    Send-SagaRecords 'saga.inventory.replies.v1' @('Z900|{"type":"RELEASED","orderId":"Z900","quantity":1,"zone":"LOCAL"}')
    $phases = 'SELECT order_id, phase FROM order_state ORDER BY order_id'
    $available = "SELECT available FROM stock WHERE sku='SENSOR'"
    Wait-SagaValue orders $phases 'A100|AWAITING_SHIPPING,B200|CANCELLED_STOCK,C300|CANCELLED_PAYMENT,D400|AWAITING_SHIPPING'
    Wait-SagaValue orders 'SELECT reason FROM quarantine ORDER BY reason' 'CONFLICT,INVALID_INPUT,KEY_MISMATCH,UNEXPECTED_STEP,WRONG_CHANNEL'
    Assert-SagaValue orders "SELECT deliveries FROM inbox WHERE order_id='D400' AND kind='SUBMIT'" '2'
    Assert-SagaValue orders "SELECT count(*) FROM inbox WHERE order_id='Z900'" '0'
    Assert-SagaValue inventory $available '5'
    Assert-SagaValue payments 'SELECT order_id, entry, amount_cents FROM ledger ORDER BY order_id' 'A100|CHARGED|2500,C300|DECLINED|0,D400|CHARGED|3750'
    Write-Host 'PASS | Stock refusal avoided a charge | Decline released stock | Five bad records quarantined'

    docker @compose stop --timeout 25 payments
    docker @compose up -d --build --no-deps shipping
    Wait-SagaValue orders $phases 'A100|COMPLETED,B200|CANCELLED_STOCK,C300|CANCELLED_PAYMENT,D400|AWAITING_REFUND'
    Wait-SagaValue orders "SELECT count(*) FROM outbox WHERE order_id='D400' AND kind='REFUND' AND published_at IS NOT NULL" '1'
    Assert-SagaValue payments "SELECT count(*) FROM ledger WHERE entry='REFUNDED'" '0'
    Assert-SagaValue inventory $available '5'
    Assert-SagaValue inventory "SELECT status FROM reservation WHERE order_id='D400'" 'RESERVED'
    Write-Host 'PASS | Payments stopped | D400 waiting for a refund | 5 units available'

    docker @compose start payments
    $final = 'A100|COMPLETED,B200|CANCELLED_STOCK,C300|CANCELLED_PAYMENT,D400|CANCELLED_SHIPPING'
    Wait-SagaValue orders $phases $final
    $history = "SELECT emitted FROM transition_log WHERE order_id='D400' ORDER BY seq"
    Assert-SagaValue orders $history 'RESERVE,CHARGE,BOOK,REFUND,RELEASE,CANCELLED_SHIPPING'
    Assert-SagaValue payments "SELECT entry,amount_cents FROM ledger WHERE order_id='D400' ORDER BY entry" 'CHARGED|3750,REFUNDED|-3750'
    Assert-SagaValue inventory $available '8'
    Write-Host 'PASS | Payments restarted | D400 refunded 3750 cents before releasing 3 units'

    # Reopen exactly one synthetic outbox row in this disposable database.
    # This models the redelivery window between a Kafka ack and an SQL update.
    $replay = "UPDATE outbox SET published_at=NULL, available_at=now() WHERE order_id='D400' AND kind='REFUND' AND published_at IS NOT NULL RETURNING kind"
    Assert-SagaValue orders $replay 'REFUND'
    Wait-SagaValue payments "SELECT deliveries FROM inbox WHERE order_id='D400' AND kind='REFUND'" '2'
    Assert-SagaValue payments "SELECT count(*) FILTER (WHERE entry='REFUNDED'), sum(amount_cents) FROM ledger WHERE order_id='D400'" '1|0'
    Assert-SagaValue payments 'SELECT count(*), sum(amount_cents) FROM ledger' '4|2500'
    Assert-SagaValue inventory 'SELECT order_id, status FROM reservation ORDER BY order_id' 'A100|RESERVED,B200|DENIED,C300|RELEASED,D400|RELEASED'
    Assert-SagaValue inventory $available '8'
    Assert-SagaValue shipping 'SELECT order_id, status FROM booking ORDER BY order_id' 'A100|BOOKED,D400|UNDELIVERABLE'
    Assert-SagaValue orders $phases $final
    Assert-SagaValue orders 'SELECT count(*) FROM transition_log' '16'
    Assert-SagaValue payments "SELECT count(*) FROM outbox WHERE order_id='D400' AND kind='REFUNDED'" '1'
    Assert-SagaValue inventory "SELECT deliveries FROM inbox WHERE order_id='D400' AND kind='RELEASE'" '1'
    foreach ($service in @('orders', 'inventory', 'payments', 'shipping')) {
        Wait-SagaValue $service 'SELECT count(*) FROM outbox WHERE published_at IS NULL' '0'
        if ($service -ne 'orders') { Assert-SagaValue $service 'SELECT count(*) FROM quarantine' '0' }
    }
    Write-Host 'PASS | Two refund deliveries, one reversal | Net 2500 cents | 8 units available'

    $results = docker @compose @broker /opt/kafka/bin/kafka-console-consumer.sh @bootstrap --topic saga.results.v1 --from-beginning --timeout-ms 30000 --max-messages 4 --formatter-property print.key=true --formatter-property 'key.separator=|' --command-property group.protocol=classic
    $expectedInputs = @{
        A100 = '2|LOCAL'
        B200 = '11|LOCAL'
        C300 = '5|LOCAL'
        D400 = '3|REMOTE'
    }
    $observed = foreach ($line in $results) {
        # Kafka's CLI can print a protocol advisory alongside the output.
        if ($line -like 'The consumer rebalance protocol (KIP-848)*') { continue }
        if ($line -cnotmatch '^[a-zA-Z0-9_-]{1,64}\|\{') { throw 'Unexpected Kafka output.' }
        $routingKey, $body = $line -split '\|', 2
        $result = $body | ConvertFrom-Json
        if ($routingKey -cne $result.orderId) { throw 'Mismatched Kafka key' }
        if ($expectedInputs[$routingKey] -cne "$($result.quantity)|$($result.zone)") { throw 'Order data changed.' }
        "$routingKey|$($result.type)"
    }
    if ((($observed | Sort-Object) -join ',') -cne $final) { throw 'Unexpected terminal events.' }
    $offset = docker @compose @broker /opt/kafka/bin/kafka-get-offsets.sh @bootstrap --topic 'saga.results.v1'
    if ($offset -cne 'saga.results.v1:0:4') { throw "Unexpected result offset: $offset" }
    Write-Host "PASS | Kafka terminal events | $final"
} catch {
    if ($started) {
        docker @compose logs --no-color --tail 60 orders inventory payments shipping |
            ForEach-Object { $_ -replace '[A-Fa-f0-9]{64}', '[redacted]' }
    }
    throw
} finally {
    try {
        if ($started) { docker @compose down --volumes --rmi local --timeout 15 }
    } finally {
        foreach ($key in $previous.Keys) { [Environment]::SetEnvironmentVariable($key, $previous[$key]) }
        Pop-Location
    }
}
