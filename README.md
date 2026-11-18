# Multi-Tenant Accounting Ledger Service

Spring Boot 3.2 · Java 17 · Spring Data JPA / Hibernate 6 · Flyway · H2 (server mode in Docker)

A small backend that stores double-entry **journal entries** for many separate businesses (**tenants**), guarantees the books always balance, never creates a duplicate entry when a request is retried, keeps tenants apart even when a developer forgets about tenants, and books payments announced by a payment provider's webhook.

---

## 1. How to run

### Option A: with Docker (one command)

```bash
docker compose up
```

This builds and starts two containers:

| Container | What it is | Port |
|-----------|-----------|------|
| `h2`      | H2 database server (TCP mode), data kept in the `h2-data` volume | 9092 |
| `ledger`  | the Spring Boot service; waits for `h2` to be healthy, then Flyway creates the schema | 8080 |

The first run takes a few minutes (Maven downloads dependencies). Use `docker compose up --build` after changing code. Stop with `Ctrl+C`; `docker compose down -v` also deletes the database volume.

Requirements for this option: Docker with Compose v2. Nothing else.

### Option B: without Docker (one command)

Requirements: **JDK 17+** and **Maven 3.8+**. No database install is needed: the service starts with an **in-memory H2 database** by default, and Flyway creates the schema on startup.

```bash
mvn spring-boot:run
```

When the log shows `Started LedgerApplication`, the service is up at `http://localhost:8080`. Everything works exactly as in Docker (API, webhook, replay job, scripts below).

- Data lives in memory, so it is **lost when you stop the app**. To keep data between restarts, use a local H2 file:
  ```bash
  DB_URL="jdbc:h2:file:./data/ledger" mvn spring-boot:run
  ```
  (Windows PowerShell: `$env:DB_URL="jdbc:h2:file:./data/ledger"; mvn spring-boot:run`)
- Change the webhook secret the same way: `WEBHOOK_SECRET=my-secret mvn spring-boot:run`. The test/demo scripts read the same `WEBHOOK_SECRET` variable.
- Port 8080 busy? `mvn spring-boot:run -Dspring-boot.run.arguments=--server.port=8081` (and `BASE=http://localhost:8081/api/v1 ./scripts/demo.sh`, `URL=http://localhost:8081/api/v1/webhooks/payments ./scripts/send-webhook.sh`).
- Alternatively build a jar and run it: `mvn -DskipTests package && java -jar target/ledger-service.jar`.

### Try it

```bash
./scripts/demo.sh                      # create, retry, unbalanced, reverse, balance, tenant isolation
./scripts/send-webhook.sh              # signed payment notification (run it twice: second is absorbed)
./scripts/send-webhook.sh evt_2 globex 99.50
```

Or by hand:

```bash
curl -i -X POST http://localhost:8080/api/v1/journal-entries 
  -H "Content-Type: application/json" -H "X-Tenant-Id: acme-corp" 
  -H "Idempotency-Key: 7f3a9c21-4e88-4b3a-9f01-2c5d8e4a1b77" 
  -d '{"entryDate":"2026-09-15","description":"Customer payment received","lines":[
        {"accountCode":"1000-BANK","amount":"10000.00","direction":"DEBIT"},
        {"accountCode":"4000-SALES","amount":"10000.00","direction":"CREDIT"}]}'
```

### Run the tests

Needs JDK 17+ and Maven (tests use in-memory H2, no Docker needed):

```bash
mvn test
```

Without a local JDK/Maven, use Docker:

```bash
docker run --rm -v "$PWD":/app -w /app maven:3.9-eclipse-temurin-17 mvn -q test
```

### Configuration (environment variables)

| Variable | Default | Meaning |
|----------|---------|---------|
| `WEBHOOK_SECRET` | `dev-shared-secret-change-me` | shared HMAC secret with the payment provider |
| `DB_URL` | in-memory H2 (compose sets `jdbc:h2:tcp://h2:9092/ledger`; file mode example: `jdbc:h2:file:./data/ledger`) | JDBC URL |
| `DB_USER` / `DB_PASSWORD` | `sa` / `sa` | database credentials |

Other settings (`webhook.currency`, `webhook.replay.*`) are in `src/main/resources/application.yml`.

---

## 2. API

All `/api/v1/**` calls except the webhook need header `X-Tenant-Id`. Errors are RFC 7807 problem JSON with a stable `code` field.

| Endpoint | Success | Notable errors |
|----------|---------|----------------|
| `POST /api/v1/journal-entries` (header `Idempotency-Key` required) | `201` created, or `200` + `Idempotent-Replay: true` if the key was already used | `422 UNBALANCED_ENTRY`, `422 IDEMPOTENCY_KEY_REUSED`, `400` validation |
| `GET /api/v1/journal-entries?from&to&page&size` | `200` page of the tenant's entries, newest first (size 1-100) | `400 INVALID_PAGE / INVALID_RANGE` |
| `GET /api/v1/journal-entries/{id}` | `200` entry (includes `reversalOfId` / `reversedById`) | `404` (also for other tenants' ids) |
| `POST /api/v1/journal-entries/{id}/reverse` | `201` the new reversing entry | `404`, `409 ALREADY_REVERSED` (body names the existing reversal) |
| `GET /api/v1/accounts/{code}/balance?asOf=` | `200 {accountCode, asOf, balance}` | |
| `POST /api/v1/webhooks/payments` (header `X-Signature`) | `200` processed / duplicate / rejected, `202` stored, will be retried | `401` bad signature, `400` malformed, `503` database down |

Amounts are JSON **strings** (`"10000.00"`) in and out.

### Differences from the suggested JSON
- Responses add `reversalOfId` and `reversedById` (the reversal link) and `lineNo`.
- `Idempotency-Key` is mandatory (a missing key is a `400`) so a client can never create a duplicate by forgetting it.
- Errors carry a machine-readable `code`.

---

## 3. Low-level design

### 3.1 Layers

```
HTTP → TenantFilter → Controller → Service → Spring Data repository → Hibernate (@TenantId) → H2
                                      │
                                      └── Domain: JournalEntry.post(...)  ← the balance rule lives here
```

### 3.2 Data model

```mermaid
erDiagram
    journal_entry ||--|{ journal_line : "has 2+"
    journal_entry ||--o| journal_entry : "reversal_of_id"
    journal_entry {
        uuid id PK
        varchar tenant_id
        date entry_date
        varchar description
        varchar idempotency_key "UNIQUE with tenant_id"
        varchar request_hash
        timestamptz posted_at
        uuid reversal_of_id "UNIQUE with tenant_id"
    }
    journal_line {
        uuid id PK
        varchar tenant_id
        uuid entry_id FK
        int line_no
        varchar account_code
        decimal amount "DECIMAL(19,4), CHECK > 0"
        varchar direction "DEBIT or CREDIT"
    }
    webhook_event {
        uuid id PK
        varchar tenant_id
        varchar event_id "UNIQUE with tenant_id"
        varchar payload "raw body"
        varchar status "RECEIVED PROCESSED FAILED REJECTED"
        int attempts
        varchar last_error
        uuid journal_entry_id
    }
```

Database-level guarantees (the application is not the only line of defence):
- `UNIQUE (tenant_id, idempotency_key)` - no duplicate entries.
- `UNIQUE (tenant_id, reversal_of_id)` - an entry is reversed at most once.
- Composite foreign keys `(tenant_id, entry_id)` and `(tenant_id, reversal_of_id)` - a line or reversal can never point at another tenant's entry.
- `CHECK (amount > 0)`, `CHECK (direction IN ...)`, `CHECK (tenant_id <> '__NO_TENANT__')`.
- `UNIQUE (tenant_id, event_id)` on the webhook inbox.

### 3.3 Main classes

| Class | Responsibility |
|-------|---------------|
| `JournalEntry` | aggregate root. `post()` validates and builds an entry, `reversalOf()` builds the mirror. `@Immutable`. |
| `LedgerService` | idempotent create, reverse, get, list, balance |
| `WebhookService` | HMAC-verified notification → inbox row → journal entry; replay of failed rows |
| `WebhookReplayJob` | scheduled recovery of stored-but-unprocessed notifications |
| `TenantFilter` / `TenantContext` | read `X-Tenant-Id`, hold it per thread |
| `TenantIdentifierResolver` | tells Hibernate the current tenant (drives `@TenantId`) |
| `TenantIsolationGuard` | `@PostLoad` safety net that refuses to hand out another tenant's entity |
| `SignatureVerifier` | HMAC-SHA256 over raw bytes, constant-time compare |
| `GlobalExceptionHandler` | maps exceptions to problem JSON; cross-tenant access → `404` |

### 3.4 Flow: create a journal entry (controller → database)

1. `TenantFilter` validates `X-Tenant-Id` and stores it in `TenantContext` (400 if missing or malformed).
2. `JournalEntryController` validates request **shape** (Bean Validation: required fields, 2+ lines, amount > 0 with ≤ 4 decimals, enum direction) and the `Idempotency-Key` header (1-128 chars, not starting with `sys:`).
3. `LedgerService.post` computes a SHA-256 **fingerprint** of the business content.
4. Fast path: look up `(tenant, key)`. Found with the same fingerprint → return the stored entry (`200`, replay). Found with a different fingerprint → `422 IDEMPOTENCY_KEY_REUSED`.
5. Not found: `JournalEntry.post(...)` checks the **balance rule** (this is where an unbalanced entry is rejected, before any SQL is issued). Then `saveAndFlush` inside a transaction. Hibernate adds `tenant_id` automatically.
6. If a concurrent request already inserted the key, the unique constraint fails; we re-read the winner's row and return it as a replay.
7. Response `201` with id and `postedAt`.

### 3.5 Flow: payment webhook

```mermaid
sequenceDiagram
    participant P as Provider
    participant C as WebhookController
    participant S as WebhookService
    participant DB as Database
    P->>C: POST body + X-Signature
    C->>C: HMAC over RAW bytes
    alt signature invalid
        C-->>P: 401 (nothing written)
    else valid
        C->>S: receive(rawBody)
        S->>DB: INSERT webhook_event (inbox) UNIQUE(tenant,event)
        S->>DB: post journal entry, key sys:webhook:eventId
        S->>DB: inbox row = PROCESSED
        S-->>C: outcome
        C-->>P: 200 (or 202 if processing failed)
    end
    Note over S,DB: if processing failed, row = FAILED and the replay job retries it
```

---

## 4. Decisions and reasoning

### 4.1 Where the "debits = credits" check lives, and why
In the **domain object** (`JournalEntry.post`), not the controller and not a DTO annotation.
- The rule is a business invariant, not an input-format rule. The REST create, the reversal, and the webhook all build entries; if the check lived in the controller, the other two paths could skip it. Now there is no way to construct an unbalanced `JournalEntry` at all.
- It is checked before any database call, so an unbalanced entry never reaches the database.
- The controller only validates *shape*. Amounts are compared with `BigDecimal.compareTo` (100.0 equals 100.00; `equals` would not).
- The database cannot cheaply enforce a cross-row sum, so it enforces the row-level parts (`amount > 0`, valid direction). Next step if needed: a deferred constraint trigger in PostgreSQL.

### 4.2 Duplicate prevention (the most important requirement)
"Check then insert" is a race: two requests can both check, both find nothing, both insert. So **the database is the arbiter**:
- `UNIQUE (tenant_id, idempotency_key)`. Two simultaneous inserts: exactly one commits, the other gets a constraint violation (the loser blocks on the unique index until the winner commits).
- The loser catches the violation (`DataIntegrityViolationException`, or a lock-timeout `ConcurrencyFailureException`), starts a **new** transaction, reads the winner's entry, and returns it as a replay. Both clients get the same entry id and exactly one row exists.
- The key is scoped by tenant, so two tenants can use the same key without colliding or leaking.
- A **request fingerprint** (SHA-256 of date, description, lines) is stored. Reusing a key with a different body is a client bug and returns `422` instead of silently returning an unrelated entry.
- This works across threads **and instances** because the lock lives in the database, not in JVM memory (no `synchronized`, no in-memory set).
- Test: `identicalRequestsRacingOnManyThreadsCreateExactlyOneEntry` fires 8 simultaneous identical posts and asserts one entry, one "created", eight identical ids.
- Reversal and webhook entries use reserved keys (`sys:reversal:<id>`, `sys:webhook:<eventId>`); clients cannot send keys starting with `sys:`, so they can never collide with system keys.

### 4.3 Money type
`BigDecimal` in Java and `DECIMAL(19,4)` in the database. Binary floating point (`double`) cannot represent 0.1 exactly, so sums drift (0.1 + 0.2 ≠ 0.3), which is unacceptable for books. Integer minor units (paise) would also work but break for currencies with different minor units and for sub-paise amounts. Scale 4 allows fractional amounts (e.g. tax) with exact arithmetic. Amounts travel as JSON strings so no client or JSON parser ever converts them to a float. No `float`/`double` appears anywhere in the code.

### 4.4 Tenant separation
Mechanism: **Hibernate 6 `@TenantId`** on every entity.
- A `CurrentTenantIdentifierResolver` supplies the tenant from `TenantContext`. Hibernate then adds `tenant_id = ?` to **every** generated query on these entities (derived queries, JPQL, joins) and writes `tenant_id` on every insert.
- Repository methods never mention a tenant. A developer who adds `findByDescriptionContaining(...)` and forgets tenants is still safe. Proof: `repositoryMethodsThatForgetTheTenantStillCannotLeakData`.
- I chose this over Hibernate `@Filter` because filters must be enabled per session (one forgotten enable = silent leak) and do not apply to lookups by id.
- **Fail closed:** with no tenant in context the resolver returns a sentinel (`__NO_TENANT__`) that matches no rows; DB `CHECK` constraints reject the sentinel on insert.
- **Second layer:** `TenantIsolationGuard` (`@PostLoad`) throws if any loaded entity's tenant differs from the current tenant, even if some query bypassed the restriction. It maps to `404`.
- **Third layer:** composite foreign keys make cross-tenant links impossible in the database.
- **No existence leak:** another tenant's id and a non-existent id both return the identical `404`.

**How someone could still defeat it** (honest list):
1. **Native SQL / `JdbcTemplate`** bypasses Hibernate entirely. The replay job does this deliberately (to find stuck rows across tenants) and then switches to each row's tenant. Review rule: raw SQL needs explicit justification.
2. **Setting the wrong tenant**: `TenantContext.callAs(...)` or `set(...)` called with a wrong value. The header is trusted (no authentication, as instructed); in production the tenant must come from a verified JWT, not a client-chosen header.
3. **Thread-local leaks**: work handed to another thread (`@Async`, executors) loses the context (fails closed, with the sentinel) and a pooled thread that forgot `clear()` could keep a stale tenant. `TenantFilter` clears in `finally`.
4. **Direct database access** or an admin with SQL.
5. **Hibernate stateless sessions / bulk HQL `update|delete`** might not be covered by the resolver the same way and would need review.
6. Future entities that **forget `@TenantId`** are not protected. An architecture test (ArchUnit) that every `@Entity` has `@TenantId` is on the next-steps list.

### 4.5 Reversal and "reverse twice"
A reversal is a new entry with debit and credit swapped, linked via `reversal_of_id`. The original is never touched (`@Immutable`, and the app never issues `UPDATE`/`DELETE`). The reversal is dated **today** (the correction happened today; the original period stays as it was).

**Reversing twice returns `409 ALREADY_REVERSED`** and names the existing reversal. Reasoning: reversing twice is almost certainly a mistake or a double click, and silently creating a second reversal would flip the books the wrong way (a net negative effect). It is enforced by `UNIQUE (tenant_id, reversal_of_id)`, so even two simultaneous reverse calls produce one reversal and one `409`. Trade-off: a client retrying a timed-out reverse sees `409`, but the body carries the reversal id, so it can recover. A reversal itself can be reversed (that re-instates the original effect); allowed deliberately.

### 4.6 Webhook (the four situations)
1. **Authenticity.** The controller binds the body as `byte[]` and computes `HMAC-SHA256(secret, rawBytes)`, compared in constant time (`MessageDigest.isEqual`). Parsing happens only afterwards. A bad or missing signature gives `401` and **nothing is written**. Tests send deliberately oddly-spaced JSON to prove raw bytes are used. Secret comes from configuration.
2. **Duplicates.** Defence in depth: (a) inbox `UNIQUE(tenant_id, event_id)`; (b) the journal entry uses idempotency key `sys:webhook:<eventId>`, so even two concurrent deliveries that both reach processing create exactly one entry. A duplicate of a processed event returns `200 DUPLICATE`.
3. **Response code and timing.** We reply **after** the database work, never before.

   | Situation | Status | Why |
      |-----------|--------|-----|
   | Booked, or already booked (duplicate) | `200` | done; provider should stop retrying |
   | Stored in inbox but booking failed | `202` | we hold the payment durably and will finish it; a provider retry is not needed |
   | Cannot even store (database down) | `503` + `Retry-After` | we hold nothing, so the provider **must** retry |
   | Bad signature | `401` | not genuine |
   | Signed but malformed | `400` | retrying will not fix it (raw body is logged at WARN) |
   | Unsupported currency | `200` + row `REJECTED` | permanent, stored for a human; a non-2xx would only cause endless retries |

   Replying `200` before writing would lose the payment if the write then failed, because the provider believes it succeeded and never retries.
4. **Failures.** Inbox pattern: the verified payload is written to `webhook_event` **first** (own transaction). Processing then marks the row `PROCESSED`, or `FAILED` with `last_error` and an attempt count. `WebhookReplayJob` runs every 30 s, picks `RECEIVED`/`FAILED` rows (older than 10 s so it does not race an in-flight request, under 10 attempts) and reprocesses them inside the row's tenant. Replay is safe to repeat because of the idempotency key. Rows beyond max attempts stay `FAILED` for an operator. Test: `failedProcessingIsStoredThenRecoveredByTheReplayJob`.

### 4.7 Optional: publishing "entry posted" events to Kafka (design only, not implemented)
Problem: publish to Kafka, then the DB transaction rolls back, and the message is already gone (or the reverse: commit succeeds, publish fails). Two systems cannot share one transaction.

Solution: **transactional outbox**.
1. In the **same** transaction that inserts the journal entry, insert a row into an `outbox` table (`id`, `tenant_id`, `aggregate_id`, `payload`, `created_at`, `published_at`). Both commit or both roll back together, so an event exists if and only if the entry exists.
2. A separate relay publishes unpublished rows (a polling job with `SELECT ... FOR UPDATE SKIP LOCKED`, or CDC such as Debezium) and sets `published_at` after the broker acknowledges.
3. Delivery is **at-least-once** (a crash between publish and marking can resend), so consumers de-duplicate by event id (the outbox row id). Key messages by `tenant_id` + entry id for per-entry ordering.

The webhook inbox already follows the mirror image of this pattern.

---

## 5. Assumptions

1. One currency per tenant. The webhook accepts only `webhook.currency` (INR); others are stored as `REJECTED`.
2. Balance = total debits - total credits, so a revenue account shows a negative balance. A tenant with no lines for an account gets `0.0000`.
3. `asOf` and the list range filter on `entryDate` (the accounting date), inclusive. Order of the list is `postedAt` descending.
4. Amounts must be > 0 with at most 4 decimal places; direction carries the sign. An entry needs at least 2 lines.
5. `entryDate` is accepted as given (including future or back dates). No period locking.
6. The reversal is dated today, with description `Reversal of <id>: <original description>`.
7. The webhook's `settledAt` (UTC date) becomes the entry date. The webhook posts debit `1000-BANK` / credit `4000-SALES`.
8. A tenant id is 1-64 chars from `[A-Za-z0-9._-]`, starting with a letter or digit. A tenant "exists" simply by sending data; there is no tenant registry.
9. The `X-Tenant-Id` header is trusted as instructed (no authentication).
10. A `404` is returned for another tenant's entry, for ids that do not exist, and for reverse attempts on them.
11. The webhook tenant is taken from the signed body (the request is authenticated by the HMAC, so the claim is trustworthy); the shared secret is global, not per tenant.
12. A key used with an identical request returns the original entry (`200`, `Idempotent-Replay: true`); with a different body it returns `422`. Keys are kept forever (no expiry).
13. A signed webhook with unparsable or invalid fields is a `400` and is not stored (only logged), because it cannot be processed and retrying cannot fix it.

---

## 6. What I would do next (specific)

1. **Switch to PostgreSQL** and add Testcontainers tests: H2 is single-node and its lock/isolation behaviour differs, so the concurrency test is only fully convincing on the real database.
2. **Enforce immutability in the database**: triggers (or revoking `UPDATE`/`DELETE` from the app's DB role) on `journal_entry` and `journal_line`. Today it relies on `@Immutable` plus app code.
3. **PostgreSQL row-level security** keyed on `SET LOCAL app.tenant_id` as a database-level tenant backstop that also covers native SQL.
4. **ArchUnit test**: every `@Entity` must carry `@TenantId`; no raw `JdbcTemplate` use outside an allow-list.
5. **Deferred constraint trigger** to enforce `SUM(debit) = SUM(credit)` per entry at commit, as a last line of defence.
6. **Webhook hardening**: timestamp in the signed payload with a tolerance window (replay-attack protection), per-tenant secrets with rotation, and a dead-letter state with an operator endpoint and an alert once `attempts` reaches the maximum.
7. **Outbox + Kafka relay** (section 4.7).
8. **Replay job in a cluster**: claim rows with `SELECT ... FOR UPDATE SKIP LOCKED` so two instances do not process the same row (today safe because processing is idempotent, but wasteful).
9. **Idempotency-key retention**: expire keys after e.g. 24-72 h with a cleanup job, and return `409` for a request whose original is still in flight.
10. **Observability**: structured logs with tenant id, metrics (entries posted, replays, `FAILED` rows), a health endpoint for the container healthcheck.
11. **Load test** the posting path and balance queries (see 8).
12. Replace the `X-Tenant-Id` header with a validated JWT claim.

---

## 7. What I deliberately left out (and why)

Everything the brief said not to build: UI, authentication, account/chart-of-accounts management, currency conversion, CI, cloud deployment, caching, rate limiting. Also not built:
- Kafka/outbox code (described in 4.7; the brief says the written answer is worth as much).
- A cross-row database constraint for balancing and database-level immutability triggers (listed in next steps).
- A manual webhook-replay admin endpoint (would need authentication, which is out of scope); the scheduled job covers recovery.
- Account existence checks: account codes are plain strings.
- Idempotency-key expiry.
- API documentation tooling (OpenAPI); the table in section 2 is the contract.

---

## 8. Weakest parts and scaling (honest assessment)

**Weakest parts**
- **Not run against PostgreSQL**; the concurrency test runs on H2 only.
- **The code was written with AI assistance and I could not compile or run it in the generation environment**; see `AI_USAGE.md`. The first thing to do is `mvn test`.
- Immutability and the balance rule are enforced in application code; a bug or manual SQL could bypass them.
- The tenant guard relies on `@TenantId` behaviour in Hibernate 6.4; the `@PostLoad` guard exists precisely because I did not want to rely on one mechanism.
- The webhook secret is global and has no timestamp (replay of an old signed request is absorbed by dedup, but not rejected).

**What breaks first at 100× traffic**
1. **The balance query** (`SUM` over all lines of an account on every call). Fix: a `account_balance` table or materialised running totals updated in the same transaction, or periodic snapshots plus a delta.
2. **Hot idempotency/unique indexes and one database writer.** Fix: PostgreSQL with connection pooling tuning, then partitioning by tenant; hot tenants can be isolated.
3. **Synchronous webhook processing** holding HTTP threads while writing. Fix: accept → write inbox → return `202`, and let workers drain the inbox in parallel (the inbox already supports this).
4. **List queries** with `OFFSET` pagination get slower on deep pages. Fix: keyset pagination.
5. The replay job scanning `webhook_event` (indexed on status) would need `SKIP LOCKED` to scale across instances.

---

## 9. Project structure

```
docker-compose.yml          h2 + ledger
Dockerfile                  builds the service jar
docker/h2/Dockerfile        H2 TCP server (version pinned to match pom.xml)
scripts/                    demo.sh, send-webhook.sh (signed request builder)
src/main/resources/         application.yml, db/migration/V1__init.sql (Flyway)
src/main/java/com/acme/ledger/
  config/   tenant/   error/   domain/   repo/   service/   web/
src/test/java/com/acme/ledger/
  LedgerApiTest            unbalanced, idempotency, concurrent race, reversal, balance, validation
  TenantIsolationTest      tenant A vs B, forgetful-repository scenario
  WebhookTest              signature, duplicate delivery, rejected, malformed
  WebhookRecoveryTest      failure -> stored -> replayed
```

### Tests: what each proves (the four required behaviours are marked)

| Test | Proves |
|------|--------|
| `unbalancedEntryIsRejectedAndNothingIsStored` ★ | debits ≠ credits → `422`, nothing in the database |
| `sameRequestTwiceCreatesOnlyOneEntry` ★ | a retry returns the same entry, one row |
| `identicalRequestsRacingOnManyThreadsCreateExactlyOneEntry` | the real race: 8 threads, one entry |
| `tenantBCannotReadReverseOrSeeTenantAData` ★ | B cannot read, reverse, list or sum A's data; A unaffected |
| `repositoryMethodsThatForgetTheTenantStillCannotLeakData` | a tenant-unaware repository call is still safe |
| `sameNotificationDeliveredTwiceCreatesExactlyOneEntry` ★ | duplicate webhook → one entry, balance 2500 not 5000 |
| `invalidSignatureIsRejectedAndNothingIsWritten` | `401`, no inbox row, no entry |
| `failedProcessingIsStoredThenRecoveredByTheReplayJob` | a failed booking is not lost and is recovered |
| `reversalMirrorsTheEntryLinksBothAndCanOnlyHappenOnce` | mirror lines, link, balance 0, second reverse → `409` |