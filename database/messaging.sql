-- Applied once per database. The local worker receives only the grants below.
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO :"worker";

CREATE TABLE inbox (
    order_id varchar(64) NOT NULL,
    kind text NOT NULL,
    quantity integer NOT NULL CHECK (quantity BETWEEN 1 AND 100),
    zone text NOT NULL CHECK (zone IN ('LOCAL', 'REMOTE')),
    deliveries integer NOT NULL DEFAULT 1 CHECK (deliveries > 0),
    PRIMARY KEY (order_id, kind)
);
CREATE TABLE outbox (
    order_id varchar(64) NOT NULL,
    kind text NOT NULL,
    body text NOT NULL CHECK (octet_length(body) BETWEEN 1 AND 1024),
    available_at timestamptz NOT NULL DEFAULT now(),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    published_at timestamptz,
    PRIMARY KEY (order_id, kind)
);
CREATE INDEX pending_outbox ON outbox(available_at, order_id, kind) WHERE published_at IS NULL;
CREATE TABLE quarantine (
    topic text NOT NULL,
    partition_id integer NOT NULL,
    record_offset bigint NOT NULL,
    reason text NOT NULL CHECK (reason IN (
        'INVALID_INPUT', 'KEY_MISMATCH', 'WRONG_CHANNEL', 'CONFLICT', 'UNEXPECTED_STEP'
    )),
    PRIMARY KEY (topic, partition_id, record_offset)
);
GRANT SELECT, INSERT, UPDATE (deliveries) ON inbox TO :"worker";
GRANT SELECT, INSERT, UPDATE (available_at, attempts, published_at) ON outbox TO :"worker";
GRANT INSERT ON quarantine TO :"worker";
