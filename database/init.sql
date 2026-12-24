-- Run only on a fresh local PostgreSQL cluster.
\set ON_ERROR_STOP on
REVOKE CONNECT ON DATABASE postgres FROM PUBLIC;
REVOKE CONNECT ON DATABASE template1 FROM PUBLIC;

\getenv secret ORDERS_PASSWORD
CREATE ROLE orders_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT PASSWORD :'secret';
CREATE DATABASE orders;
REVOKE ALL ON DATABASE orders FROM PUBLIC;
GRANT CONNECT ON DATABASE orders TO orders_app;

\getenv secret INVENTORY_PASSWORD
CREATE ROLE inventory_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT PASSWORD :'secret';
CREATE DATABASE inventory;
REVOKE ALL ON DATABASE inventory FROM PUBLIC;
GRANT CONNECT ON DATABASE inventory TO inventory_app;

\getenv secret PAYMENTS_PASSWORD
CREATE ROLE payments_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT PASSWORD :'secret';
CREATE DATABASE payments;
REVOKE ALL ON DATABASE payments FROM PUBLIC;
GRANT CONNECT ON DATABASE payments TO payments_app;

\getenv secret SHIPPING_PASSWORD
CREATE ROLE shipping_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT PASSWORD :'secret';
CREATE DATABASE shipping;
REVOKE ALL ON DATABASE shipping FROM PUBLIC;
GRANT CONNECT ON DATABASE shipping TO shipping_app;
\unset secret

\connect orders
\set worker orders_app
\ir schema/messaging.sql
CREATE TABLE order_state (
    order_id varchar(64) PRIMARY KEY,
    quantity integer NOT NULL CHECK (quantity BETWEEN 1 AND 100),
    zone text NOT NULL CHECK (zone IN ('LOCAL', 'REMOTE')),
    phase text NOT NULL CHECK (phase IN (
        'AWAITING_STOCK', 'AWAITING_PAYMENT', 'AWAITING_SHIPPING', 'AWAITING_REFUND',
        'RELEASING_AFTER_DECLINE', 'RELEASING_AFTER_REFUND',
        'COMPLETED', 'CANCELLED_STOCK', 'CANCELLED_PAYMENT', 'CANCELLED_SHIPPING'
    ))
);
CREATE TABLE transition_log (
    seq bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id varchar(64) NOT NULL REFERENCES order_state,
    received text NOT NULL,
    phase text NOT NULL,
    emitted text NOT NULL,
    UNIQUE (order_id, received)
);
GRANT SELECT, INSERT, UPDATE (phase) ON order_state TO orders_app;
GRANT INSERT ON transition_log TO orders_app;

\connect inventory
\set worker inventory_app
\ir schema/messaging.sql
CREATE TABLE stock (
    sku text PRIMARY KEY,
    available integer NOT NULL CHECK (available BETWEEN 0 AND 10)
);
INSERT INTO stock VALUES ('SENSOR', 10);
CREATE TABLE reservation (
    order_id varchar(64) PRIMARY KEY,
    quantity integer NOT NULL CHECK (quantity BETWEEN 1 AND 100),
    zone text NOT NULL CHECK (zone IN ('LOCAL', 'REMOTE')),
    status text NOT NULL CHECK (status IN ('RESERVED', 'DENIED', 'RELEASED'))
);
GRANT SELECT, UPDATE (available) ON stock TO inventory_app;
GRANT SELECT, INSERT, UPDATE (status) ON reservation TO inventory_app;

\connect payments
\set worker payments_app
\ir schema/messaging.sql
CREATE TABLE ledger (
    order_id varchar(64) NOT NULL,
    entry text NOT NULL,
    quantity integer NOT NULL CHECK (quantity BETWEEN 1 AND 100),
    zone text NOT NULL CHECK (zone IN ('LOCAL', 'REMOTE')),
    amount_cents integer NOT NULL,
    PRIMARY KEY (order_id, entry),
    CHECK ((entry = 'CHARGED' AND amount_cents > 0)
        OR (entry = 'REFUNDED' AND amount_cents < 0)
        OR (entry = 'DECLINED' AND amount_cents = 0))
);
GRANT SELECT, INSERT ON ledger TO payments_app;

\connect shipping
\set worker shipping_app
\ir schema/messaging.sql
CREATE TABLE booking (
    order_id varchar(64) PRIMARY KEY,
    zone text NOT NULL CHECK (zone IN ('LOCAL', 'REMOTE')),
    status text NOT NULL CHECK (status IN ('BOOKED', 'UNDELIVERABLE'))
);
GRANT INSERT ON booking TO shipping_app;
