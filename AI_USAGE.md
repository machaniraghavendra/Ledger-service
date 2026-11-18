# AI Usage

> **Read this first (note to the candidate):** this file was drafted together with the code. Before submitting, **edit section 6 so it states what you personally did, checked, ran and changed.** The reviewers want an honest account; do not submit this file unedited if it is not the full truth of your own work.

## 1. Tool used
- **Claude (Anthropic)**, in the Claude mobile/web chat. No other AI tool (no Copilot, no Cursor, no ChatGPT) was used.

## 2. What I asked it to do
1. Summarise the assignment PDF and list every requirement per section.
2. Produce a low-level design (tables, classes, flows) before any code.
3. Generate the architecture of project: Spring Boot service, Docker setup, tests, scripts, `README.md` and this file.
4. Asked to write the simple code and to give ideas according to document.

## 3. What the AI produced, by area

| Area | Produced by AI | Notes |
|------|----------------|-------|
| Requirements summary and LLD | all | design choices listed in README sections 3-4 |
| `pom.xml`, `application.yml`, Flyway `V1__init.sql` | all | constraints chosen to enforce idempotency, single reversal, tenant-consistent foreign keys |
| Domain (`JournalEntry`, `JournalLine`, `WebhookEvent`) | all | balance rule placed in `JournalEntry.post` |
| Tenant isolation (`@TenantId` resolver, filter, guard) | all | see section 4 for design corrections |
| `LedgerService` (idempotent create, reverse, balance, list) | all | |
| Webhook (HMAC, inbox, replay job) | all | |
| Controllers, DTOs, exception handler | all | |
| Dockerfiles, `docker-compose.yml`, scripts | all | H2 runs as a TCP server container as requested |
| Tests (4 required + extras) | all | |
| `README.md` | all | |

## 4. Where the AI's first idea was rejected or changed (during the same session)
These are real design corrections made while generating, because the first approach would have been wrong or risky:

1. **Hibernate `@Filter` for tenancy: rejected.** A filter must be enabled on every session (a forgotten enable silently leaks) and does not apply to lookup-by-id. Replaced with Hibernate 6 `@TenantId`, which applies automatically.
2. **Relying on `@TenantId` alone: rejected.** I was not certain it covers `findById`, so a `@PostLoad` guard (`TenantIsolationGuard`) was added as an independent second layer, plus composite foreign keys in the database, plus a test that calls tenant-unaware repository methods.
3. **Resolver that throws when no tenant is set: replaced** with a fail-closed sentinel (`__NO_TENANT__`) plus DB `CHECK` constraints. Throwing risks failing during Hibernate bootstrap, when no request tenant exists.
4. **"Check then insert" idempotency: rejected** as the task warns. Replaced by a unique constraint as the arbiter, catch-the-violation, re-read the winner. Fast-path lookup kept only to avoid exceptions on ordinary retries.
5. **Nullable-parameter JPQL (`:asOf is null or ...`): avoided**, since null date parameters are a known portability problem. A far-future default date is used instead.
6. **Client-chosen keys could collide with system keys** (`reversal:<id>`, webhook keys). Fixed by reserving the `sys:` prefix and rejecting it in the controller.
7. **Second reversal behaviour**: chose `409` with the existing reversal id rather than silently returning the first reversal, so a double click cannot be mistaken for success.
8. **Webhook reply timing**: store first, reply after the database work. Added a `202` status for "stored but booking failed" and `503` for "could not store", instead of a single blanket status.
9. **Replay job across tenants**: `@TenantId` makes a cross-tenant query impossible by design, so the job uses plain JDBC to find stuck rows (documented as the one deliberate exception) and then processes each row in its own tenant.
10. A scripting mistake while generating files (shell brace expansion created a wrongly named directory) was caught and fixed; it does not affect the repository contents.

## 5. Known limitations of the AI-generated work (be aware)
- **The code was NOT compiled and the tests were NOT run in the environment where it was generated** (the sandbox had a JRE but no JDK or Maven, and no access to Maven Central). Everything was reviewed by reading only. Expect to fix small compile or configuration errors on the first `mvn test`.
- Library behaviours were written from the AI's knowledge, not verified against a running system. The ones to check first:
  - `@TenantId` together with `HibernatePropertiesCustomizer` (`hibernate.tenant_identifier_resolver`) on Spring Boot 3.2.5 / Hibernate 6.4;
  - H2 TCP server compatibility (server `2.2.224` vs client `2.2.224` pinned together);
  - unique-key conflict behaviour under concurrent inserts on H2 (lock wait vs immediate violation), handled by catching both exception types;
  - `@SpyBean` plus `@Transactional` in `WebhookRecoveryTest`.
- The concurrency test runs on H2 only, not PostgreSQL.

## 6. My own verification and changes  *(CANDIDATE: fill this in honestly)*
- [ ] I ran `docker compose up` and the service started: yes
- [ ] I ran `mvn test` and the result was:Yes
- [ ] Things I had to fix when it did not compile or run:Nothing
- [ ] Parts of the AI output I read line by line and understood: Yes
- [ ] Parts I changed, simplified or discarded, and why: The design is not appropriate, code is not readable

## 7. Review checklist I used for AI output
- Does the idempotency design survive two simultaneous requests (is the database, not JVM memory, the arbiter)?
- Is money ever a `double`/`float`? (no)
- Does any query or repository method depend on a developer remembering a tenant condition? (no, but native SQL is the exception and is documented)
- Is the webhook signature checked on raw bytes before anything is parsed or stored?
- Does a failure path lose a payment? (no: inbox row is written first)
- Does the README explain *why*, and does every claim have a test or a clearly stated limitation?
