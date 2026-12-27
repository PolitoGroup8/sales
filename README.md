# Sales Service --- Database Design

## Running the project

To run the project, **Docker** must be running and the `.env` file must be configured with the required credentials (use `.env.example` as a reference). All commands are run through the **`deploy`** script located in the **`scripts/`** folder: `deploy.bat` on Windows, `deploy.sh` on Linux and macOS. The scripts work from any directory, because they move to the project root on their own.

On Linux and macOS, make the script executable (only once):

```bash
chmod +x scripts/deploy.sh
```

### 1. Local run (Development)

1. Open a terminal (using **IntelliJ IDEA** is recommended) and run the script to start the local infrastructure:

   **Windows:**

   ```bat
   scripts\deploy.bat local
   ```

   **Linux / macOS:**

   ```bash
   ./scripts/deploy.sh local
   ```

   If you do not specify a parameter, the default mode is `local`. This command starts the **PostgreSQL** and **pgAdmin** containers using the variables defined in the `.env` file.

2. Once the script has finished, start the **Spring Boot** application directly from IntelliJ.

3. On startup, **Flyway** automatically applies the database schema and loads an initial batch of test data.

#### pgAdmin configuration

1. Open pgAdmin in your browser (`http://localhost:5050`) and log in with the email and password set in `.env`.

2. Add a new server (*Add New Server*):

   * **General -> Name**: choose any name (e.g. `Sales DB`).

   * **Connection -> Host name/address**: enter `sales-db` (or `sales-<name of the postgresql container>`).

   * **Connection -> Username / Password**: enter the database credentials defined in `.env`.

---

### 2. Production run

Run the script with the `prod` option:

**Windows:**

```bat
scripts\deploy.bat prod
```

**Linux / macOS:**

```bash
./scripts/deploy.sh prod
```

In this mode:

* The image is built with `--build` (the Gradle build runs inside the Dockerfile).

* The local test data (`dev-data`) is **not** loaded.

* **pgAdmin** is neither downloaded nor started.

* The application is available at `http://localhost:8080`.

---

### 3. Stopping the services

To stop the containers and clean up the environment (including the volumes, for both `local` and `prod` modes):

**Windows:**

```bat
scripts\deploy.bat down
```

**Linux / macOS:**

```bash
./scripts/deploy.sh down
```

**Warning:** this command also removes the volumes, so all database data will be lost.

### 4. Running together with other services

To start Sales together with other microservices (for example `sales_rabbitmq`), use the setup script of the `configuration` repository, which handles cloning, starting and stopping the combined environments.

### 5. Authentication

Every endpoint needs an access token of the `ticketing` realm of Keycloak, in the `Authorization: Bearer` header. Keycloak is in the `authentication` repository, whose README lists the test users and shows how to get a token.

* **401**: the token is missing, expired or not valid. Sales checks signature, issuer, audience (`ticketing-api`) and expiry.
* **403**: the token is valid, but the role is not the right one. The rules are in `security/SecurityConfig.kt`.
* **404**: the role is right, but the resource belongs to another customer. The queries filter by `customer_id`, which is the `sub` of the token.

**A new endpoint is closed (403) until it has a rule in `SecurityConfig.kt`.** Add its row to the matrix in `SecurityIntegrationTest.kt` too. The rules for `/api/v1/orders` are already there.

Sales uses no cookies, so it needs no CSRF protection. CORS is not enabled: browsers cannot call Sales from another origin.

### 6. Creating an order

Use the customer's token and an active hold. Generate one key of 8 to 64
characters for the purchase and keep it for retries. The request accepts
`holdId` and `customerContact` with a required email and an optional name.
Sales takes the customer ID from the token and the prices from the hold.

```bash
IDEMPOTENCY_KEY=$(uuidgen)
curl -i -X POST "http://localhost:8080/api/v1/orders" \
  -H "Authorization: Bearer $ACCESS_TOKEN" \
  -H "Idempotency-Key: $IDEMPOTENCY_KEY" \
  -H "Content-Type: application/json" \
  -d "{\"holdId\":\"$HOLD_ID\",\"customerContact\":{\"email\":\"anna@example.test\"}}"
```

The response is `201 Created` with `Location: /api/v1/orders/{orderId}` and the
order in `PENDING_PAYMENT`. Payment starts separately. For 24 hours, repeating
the same request with the same customer and key returns the original response,
even if the order has since been paid. Use the Location URL for the latest state.

| HTTP status | Cause |
|---|---|
| 400 | Missing or repeated key, invalid JSON, unexpected fields or wrong field types |
| 404 | Unknown hold or another customer's hold |
| 409 | Expired, released or converted hold, or creation in progress for this key |
| 415 | Content type other than JSON |
| 422 | Invalid field values or reuse of the key with a different request |

### 7. Customer order history

```bash
curl -H "Authorization: Bearer $ACCESS_TOKEN" \
  "http://localhost:8080/api/v1/orders?limit=20"
```

The response contains `items`, `limit` and `nextCursor`. Each item has the same
fields as the individual order. Sales returns only the caller's orders, newest
first, with the order ID breaking ties. The default limit is 20 and the allowed
range is 1 to 100. Pass the previous `nextCursor` unchanged as the `cursor` query
parameter until it is null. A malformed query returns 400. An out-of-range limit
or a cursor that does not identify one of the customer's orders returns 422.

### 8. Reading an order after checkout

The browser returns to the frontend with the order ID. The frontend calls
`GET /api/v1/orders/{orderId}` with the customer's Bearer access token. Sales
reads the committed order, including its original seat prices and labels. A
redirect never confirms payment. If the order is still `PENDING_PAYMENT`, the
frontend can retry the GET while Sales processes the payment event. A polling
timeout leaves the order unchanged.

```bash
curl -H "Authorization: Bearer $ACCESS_TOKEN" \
  "http://localhost:8080/api/v1/orders/$ORDER_ID"
```

| HTTP status | Meaning |
|---|---|
| 200 | The customer's current order. Responses use `Cache-Control: no-store`. |
| 401 | Missing or invalid token, or the subject is not a UUID. |
| 403 | The token lacks the `CUSTOMER` role in `realm_access.roles`. |
| 404 | The order ID is invalid, missing from the database, or owned by another subject. |

The API maps the stored status `PAYMENT_FAILED` to `FAILED` and preserves
`CANCELLED` for existing orders. Legacy orders without an email have
`customerContact: null`. Sales stores payment references only, so in this response
`payment` remains null even for a paid order. Use the top-level `status` for confirmation.

### 9. Starting the payment

```bash
curl -i -X POST -H "Authorization: Bearer $ACCESS_TOKEN" \
  "http://localhost:8080/api/v1/orders/$ORDER_ID/payments"
```

The request has no body: Sales sends its stored total to `POST /api/v1/payments` of
Payments (`PAYMENTS_BASE_URL`, default `http://localhost:8083`). Repeating the request
is safe and recovers the same payment, so it is also the way to retry after a 202.

| HTTP status | Meaning |
|---|---|
| 200 | The order with `payment`: send the customer to `payment.paymentUrl`. |
| 202 | Payments did not answer within 3 seconds or is still preparing the payment. Repeat after `Retry-After` seconds. |
| 404 | Unknown order or another customer's order. |
| 409 | `order-not-payable`: the order has a final status, or `paymentStartDeadline` passed before the first request. |

Before calling Payments, Sales saves `payment_requested_at`. From then on **the order no
longer expires by itself**: only the outcome sent by Payments can release its seats.

Payments accepts only Sales, so the call carries a token of Sales (Keycloak client
`sales-service`, secret in `KEYCLOAK_SALES_CLIENT_SECRET`), not the one of the customer. It is
reused until it expires. If Keycloak does not answer, the customer gets a 202 as well.

Not available yet: Payments does not implement `POST /api/v1/payments`, so the answer is
always 202. Payments does not publish `PAYMENT_FAILED` yet, so an order whose payment was requested and never
succeeds keeps its seats `HELD`.

## 1. Relational schema

The diagram shows the relationships internal to the Sales database. The `catalog_*` and `payments_*` identifiers are references to external systems and, intentionally, have no foreign keys. The `sales_*` columns of `order_items` and `order_payments` are data owned by Sales or references to Sales' own tables.

```mermaid
erDiagram
   sales_sessions ||--o{ session_seats : contains
   sales_sessions ||--o{ holds : receives
   sales_sessions ||--o{ orders : receives
   holds ||--|{ hold_items : contains
   holds |o--o| orders : converted_into
   orders ||--|{ order_items : contains
   orders ||--o{ order_payments : has
   orders ||--o{ order_idempotency_keys : created_by
   session_seats ||--o{ hold_items : referenced_by
   session_seats ||--o{ order_items : referenced_by

   sales_sessions {
      UUID id PK
      UUID catalog_event_id
      UUID catalog_session_id UK
      UUID catalog_venue_id
      VARCHAR catalog_event_name
      TIMESTAMPTZ catalog_session_start_at
      TIMESTAMPTZ catalog_sales_start_at
      TIMESTAMPTZ catalog_sales_end_at
      INTEGER catalog_max_tickets_per_order
      VARCHAR catalog_venue_name
      VARCHAR catalog_venue_city
      BIGINT snapshot_version
      TIMESTAMPTZ snapshot_created_at
      TIMESTAMPTZ snapshot_updated_at
   }

   session_seats {
      UUID id PK
      UUID sales_session_id FK
      UUID catalog_sector_id
      UUID catalog_seat_id
      VARCHAR catalog_seat_label
      VARCHAR catalog_sector_name
      VARCHAR status "FREE, HELD, SOLD"
      VARCHAR catalog_price
      CHAR catalog_currency "EUR, USD, JPY, GBP"
   }

   holds {
      UUID id PK
      UUID sales_session_id FK
      UUID customer_id
      VARCHAR total_amount
      CHAR currency "EUR"
      VARCHAR status "ACTIVE, EXPIRED, RELEASED, CONVERTED"
      TIMESTAMPTZ created_at
      TIMESTAMPTZ expires_at
   }

   hold_items {
      UUID id PK
      UUID hold_id FK
      UUID sales_seat_id FK
      VARCHAR unit_price
   }

   orders {
      UUID id PK
      UUID sales_session_id FK
      UUID hold_id FK,UK
      UUID customer_id
      VARCHAR customer_email
      VARCHAR customer_name
      VARCHAR total_amount
      CHAR currency "EUR, USD, JPY, GBP"
      VARCHAR status "PENDING_PAYMENT, PAID, PAYMENT_FAILED, EXPIRED, CANCELLED"
      TIMESTAMPTZ expires_at
      TIMESTAMPTZ payment_requested_at
      TIMESTAMPTZ created_at
      TIMESTAMPTZ updated_at
   }

   order_payments {
      UUID id PK
      UUID sales_order_id FK
      UUID payments_payment_id UK
      TIMESTAMPTZ created_at
   }

   order_items {
      UUID id PK
      UUID sales_order_id FK
      UUID sales_seat_id FK
      VARCHAR sales_seat_label
      VARCHAR sales_unit_price
      CHAR sales_currency "EUR, USD, JPY, GBP"
   }

   order_idempotency_keys {
      UUID customer_id PK
      VARCHAR idempotency_key PK
      CHAR request_hash
      UUID order_id FK
      JSONB response_body
      TIMESTAMPTZ created_at
      TIMESTAMPTZ expires_at
   }

   incoming_messages {
      UUID id PK
      UUID external_message_id UK
      VARCHAR message_type
      JSONB payload
      TIMESTAMPTZ processed_at
   }

   outgoing_messages {
      UUID id PK
      VARCHAR message_type
      JSONB payload
      TIMESTAMPTZ created_at
      TIMESTAMPTZ published_at
   }
```

## 2. Tables

### 2.1 `sales_sessions`

Represents the **local snapshot of a Catalog session** that Sales needs in order to manage sales without querying Catalog during checkout.

| Column | Meaning |
|---|---|
| `id` | Sales-internal UUID identifier |
| `catalog_event_id` | Event ID in Catalog |
| `catalog_session_id` | Session ID in Catalog, unique |
| `catalog_venue_id` | Venue ID in Catalog |
| `catalog_event_name` | Event name, received from Catalog |
| `catalog_session_start_at` | Session start date and time |
| `catalog_sales_start_at` | Sales opening |
| `catalog_sales_end_at` | Sales closing |
| `catalog_max_tickets_per_order` | Maximum number of tickets per order, `> 0` |
| `catalog_venue_name` | Venue name, received from Catalog |
| `catalog_venue_city` | Venue city, received from Catalog |
| `snapshot_version` | Latest Catalog snapshot version applied by Sales, `> 0` |
| `snapshot_created_at` | Snapshot creation |
| `snapshot_updated_at` | Last snapshot update |

The sales window must be valid (`catalog_sales_end_at > catalog_sales_start_at`). `catalog_event_id` is indexed.

### 2.2 `session_seats`

Contains one row for each sellable seat associated with a session. Sales keeps **only the commercial information**, not the floor plan geometry or the seat's graphical data.

| Column | Meaning | Agreed states |
|---|---|---|
| `id` | Internal UUID identifier of the session/seat combination | - |
| `sales_session_id` | FK to `sales_sessions.id` | - |
| `catalog_sector_id` | Identifier of the sector in Catalog | - |
| `catalog_sector_name` | Human-readable sector name, received from Catalog | - |
| `catalog_seat_id` | Identifier of the physical seat in Catalog | - |
| `catalog_seat_label` | Human-readable label of the seat, received from Catalog | - |
| `status` | Commercial availability | `FREE`: available for purchase.<br>`HELD`: locked by an `ACTIVE` hold or by the `PENDING_PAYMENT` order it was converted into.<br>`SOLD`: purchased (order `PAID`). |
| `catalog_price` | Price received from Catalog in the snapshot, non-negative decimal string | - |
| `catalog_currency` | `EUR`, `USD`, `JPY`, `GBP` | - |

The pair (`sales_session_id`, `catalog_seat_id`) is unique. The frontend can combine the seat map returned by Catalog with the availability and prices returned by Sales by using `catalog_seat_id`.

### 2.3 `holds`

Represents a **temporary reservation** of seats by a customer. When a hold is created, its seats move from `FREE` to `HELD` in the same transaction and the hold expires 10 minutes later.

| Column | Meaning | Agreed states |
|---|---|---|
| `id` | UUID identifier | - |
| `sales_session_id` | FK to `sales_sessions.id` | - |
| `customer_id` | Customer that owns the hold | - |
| `total_amount` | Total amount of the held seats, non-negative decimal string | - |
| `currency` | ISO 4217 currency code; currently only `EUR` is accepted | - |
| `status` | Hold status | `ACTIVE`: seats reserved.<br>`EXPIRED`: the time elapsed without confirmation.<br>`RELEASED`: the customer deleted the hold.<br>`CONVERTED`: the customer confirmed it and an order was created. |
| `created_at` | Creation | - |
| `expires_at` | Expiration, must be after `created_at` | - |

The partial index `idx_holds_active_expiration` on (`expires_at`, `id`) `WHERE status = 'ACTIVE'` supports the expiration job.

### 2.4 `hold_items`

Contains one row for each seat reserved by a hold.

| Column | Meaning |
|---|---|
| `id` | UUID identifier |
| `hold_id` | FK to `holds.id` |
| `sales_seat_id` | FK to `session_seats.id`; the pair (`hold_id`, `sales_seat_id`) is unique |
| `unit_price` | Unit price captured when the hold was created, non-negative decimal string |

### 2.5 `orders`

Represents the commercial order. An order is created by **converting an `ACTIVE` hold**: in the same transaction the hold becomes `CONVERTED`, the order is created in `PENDING_PAYMENT` and its seats stay `HELD`.

| Column | Meaning | Agreed states |
|---|---|---|
| `id` | UUID identifier | - |
| `sales_session_id` | FK to `sales_sessions.id` | - |
| `hold_id` | FK to `holds.id`, unique (a hold produces at most one order); nullable | - |
| `customer_id` | Customer identifier | - |
| `customer_email` | Customer contact email given at order creation (max 254 chars); nullable | - |
| `customer_name` | Customer contact name given at order creation (max 200 chars); nullable | - |
| `total_amount` | Total order amount, non-negative decimal string | - |
| `currency` | ISO 4217 currency code (`EUR`, `USD`, `JPY`, `GBP`) | - |
| `status` | Order status | `PENDING_PAYMENT`<br>`PAID`<br>`PAYMENT_FAILED`<br>`EXPIRED`<br>`CANCELLED` |
| `expires_at` | Deadline for the first payment request | - |
| `payment_requested_at` | First payment request; null if the customer never asked to pay | - |
| `created_at` | Creation | - |
| `updated_at` | Last modification | - |

`expires_at` is copied from the hold being converted, so the deadline to start the payment is the same timer that started when the seats were held. The order history index covers `(customer_id, created_at DESC, id DESC)`. Other indexes cover `customer_id`, `sales_session_id`, `status` and `(expires_at, id)` for orders in `PENDING_PAYMENT` with no payment request.

Payment processing is managed by the Payments service. Sales only keeps the reference to the external payment in `order_payments`.

### 2.6 `order_payments`

Tracks the payments of the external Payments service associated with an order. An order can have more than one payment (for example a failed attempt followed by a retry before the order expires).

| Column | Meaning |
|---|---|
| `id` | UUID identifier |
| `sales_order_id` | FK to `orders.id` |
| `payments_payment_id` | Payment ID in Payments, unique, no foreign key |
| `created_at` | Creation |

The unique constraint on `payments_payment_id` prevents the same external payment from being linked more than once. When the link is created from a message or webhook, the insertion must be idempotent.

### 2.7 `order_items`

Contains one row for each seat associated with the order.

| Column | Meaning |
|---|---|
| `id` | UUID identifier |
| `sales_order_id` | FK to `orders.id` |
| `sales_seat_id` | FK to `session_seats.id`; the pair (`sales_order_id`, `sales_seat_id`) is unique |
| `sales_seat_label` | Seat label captured by Sales at the time of the order |
| `sales_unit_price` | Unit price captured by Sales at the time of the order |
| `sales_currency` | ISO 4217 currency code (`EUR`, `USD`, `JPY`, `GBP`) captured by Sales at the time of the order |

Price, currency and seat label are a historical snapshot and do not change if the Catalog data is updated later. When the order is created, Sales copies the seat label, price and currency into `order_items.sales_seat_label`, `sales_unit_price` and `sales_currency`. The same seat can appear in several orders over time (for example after an order expired), but exclusivity at any given moment is guaranteed by `session_seats.status`.

### 2.8 `order_idempotency_keys`

Makes order creation idempotent: a client retrying the same request with the same idempotency key gets back the original response instead of creating a second order.

| Column | Meaning |
|---|---|
| `customer_id` | Customer that sent the request; part of the PK |
| `idempotency_key` | Key chosen by the client (8 to 64 chars); part of the PK |
| `request_hash` | SHA-256 hex of the request body, used to reject reuse of a key with a different request |
| `order_id` | FK to `orders.id` |
| `response_body` | Response returned the first time, JSONB |
| `created_at` | Creation |
| `expires_at` | End of validity, must be after `created_at` |

The primary key is (`customer_id`, `idempotency_key`). Expired keys are deleted periodically by a scheduled job (indexed by `expires_at`).

### 2.9 `incoming_messages`

Records the messages received from the other microservices and already processed by Sales. It guarantees idempotency: if the same message is delivered more than once, Sales recognizes the already-recorded external ID and does not repeat the processing.

| Column | Meaning |
|---|---|
| `id` | Sales-internal UUID identifier, PK, generated by the database |
| `external_message_id` | Message ID assigned by the sender, unique; it is the idempotency key |
| `message_type` | Type of the received message |
| `payload` | Original message content, JSONB |
| `processed_at` | Processing timestamp, set by the application (defaults to the current time) |

The unique constraint on `external_message_id` (`uq_incoming_messages_external_message_id`) is what makes the insertion idempotent. The message is inserted with `INSERT ... ON CONFLICT (external_message_id) DO NOTHING`: if no row is inserted, the message is a duplicate and is ignored without raising an error, so the transaction remains usable.

The transaction is opened by the event handler, so that the inbox insertion, the update of the business data and any insertion into `outgoing_messages` are committed or rolled back together. If processing fails, the inbox row is rolled back as well, the exception propagates to the listener and the broker can redeliver the message.

### 2.10 `outgoing_messages`

Records the messages generated by Sales that must be published to the message broker. It implements the Outbox side of the pattern.

| Column | Meaning |
|---|---|
| `id` | UUID identifier of the message, PK |
| `message_type` | Type of message to publish |
| `payload` | Message content, JSONB |
| `created_at` | Creation time |
| `published_at` | Time of confirmed publication; nullable |

The partial index `idx_outgoing_messages_unpublished` on `created_at` `WHERE published_at IS NULL` lets the publisher find pending messages efficiently.

## 3. Purchase flow and expirations

1. **Seat selection.** The customer selects the seats on the map. The selection is only an intention: nothing is stored and no seat is locked. The map is kept up to date in real time through the seat events published by Sales.

2. **Hold.** In a single transaction Sales:
   * locks the requested `session_seats` rows (always in the same order, to avoid deadlocks);
   * moves them from `FREE` to `HELD` only if all of them are `FREE`; otherwise the whole operation is rolled back and the customer is told which seats are no longer available;
   * creates the `holds` row (`ACTIVE`, expiring after 10 minutes) and the `hold_items` rows with the unit price.

   The customer can delete the hold before expiration (`RELEASED`), which sets the seats back to `FREE`.

3. **Order creation.** The customer converts the hold, sending an idempotency key. In a single transaction Sales checks `order_idempotency_keys` (a repeated request returns the stored response), locks the hold and its seats, creates the `orders` row (`PENDING_PAYMENT`, same `expires_at` as the hold) and the `order_items` rows with the price, currency and seat label snapshot, marks the hold `CONVERTED` and stores the idempotency key.

4. **Payment.** When the Payments service confirms the payment, Sales first records the message in `incoming_messages` (duplicates are ignored). It checks that the order is `PENDING_PAYMENT`, that amount and currency match its total, and that the payment is the one registered in `order_payments`; if none is registered yet, `payment_requested_at` must be set. If a check fails, the order does not change: the event stays in `incoming_messages` and an error `Payment not applied` is logged. Otherwise, in the same transaction, the order becomes `PAID`, the seats become `SOLD`, the payment is linked in `order_payments` and a message is emitted.

5. **Expiration.** A backend process looks for `ACTIVE` holds with `expires_at` in the past, moves them to `EXPIRED` and sets their seats back to `FREE`. Another one does the same for `PENDING_PAYMENT` orders past `expires_at`, but only if `payment_requested_at` is null: after a payment request, only the outcome from Payments decides.

6. **Payment failure.** `PAYMENT_FAILED` means that the payment can no longer succeed: a declined card or a timeout must not produce it. After the same inbox and payment ID checks as the success, Sales moves the order to `PAYMENT_FAILED` and its seats back to `FREE` at once, in the same transaction, without waiting for `expires_at`. No event is published. A failure for an order that already has a final status is ignored. The cancellation of an order (`CANCELLED`) is not implemented yet.

## 4. Correlation ID

The correlation ID is one value that follows a purchase through the logs of all the services. Tickets and Notifications use the same conventions.

* **HTTP**: Sales reads the `X-Correlation-Id` header, or creates an ID, and returns it in the response.
* **`PAYMENT_SUCCESS` and `PAYMENT_FAILED`**: Sales reads the `correlationId` field, next to `eventId`. If it is missing or not valid, Sales creates a new one and handles the payment anyway. Valid IDs have 1 to 100 characters among letters, digits, `.`, `_` and `-`.
* **Logs**: every log line written meanwhile shows the ID in square brackets.
* **`ORDER_PAID`**: carries the same value in `correlationId`. It is stored in `outgoing_messages` with the payload, so it does not change if the publication is retried.

In new code, `CorrelationId.current()` returns the ID of the request or event being handled: copy it in every new event (`correlationId`) and in every HTTP call to another service (`X-Correlation-Id`).

The ID is not used to recognize duplicates: that is the job of `external_message_id`.
