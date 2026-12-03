# Financial Transaction System

**A Spring Boot REST API for money transfers, built to explore idempotency, concurrency control, and failure handling.**

![Java 21](https://img.shields.io/badge/Java-21-orange)
![Spring Boot 4.1.1](https://img.shields.io/badge/Spring%20Boot-4.1.1-6DB33F)
![MySQL 8](https://img.shields.io/badge/MySQL-8-4479A1)
![License: MIT](https://img.shields.io/badge/License-MIT-blue)

[Live API docs](https://financial-transaction-system.onrender.com/swagger-ui/index.html) ·
[Quick start](#quick-start) ·
[Architecture](#architecture) ·
[Failure testing](FAILURE_SCENARIOS.md)

Users register, open accounts, deposit funds, and transfer money. The project focuses on the backend problems behind those operations and is intended for engineers and reviewers interested in transactional system design.

| Problem | Approach |
|---|---|
| A client retries a transfer | `Idempotency-Key` header with a SHA-256 request hash |
| Concurrent transfers touch the same account | Pessimistic row locks in ascending account ID order, plus a version column on accounts |
| A failure occurs halfway through a transfer | Balances, transfer status, ledger entries, and outbox event commit or roll back together |
| An audit event must not be lost after a successful transfer | Database-backed transactional outbox with retries |
| Balances and history drift apart | On-demand reconciliation of transfers, ledger entries, and balances |

> [!IMPORTANT]
> This is a portfolio project, not a banking platform. It has not had a security or compliance audit and offers no availability guarantee. Do not submit real or sensitive data.

## Contents

- [Live demo](#live-demo)
- [Architecture](#architecture)
- [How a transfer works](#how-a-transfer-works)
- [Tech stack](#tech-stack)
- [Quick start](#quick-start)
- [Usage](#usage)
- [Configuration](#configuration)
- [API reference](#api-reference)
- [Design notes](#design-notes)
- [Failure testing and performance](#failure-testing-and-performance)
- [Testing](#testing)
- [Docker and monitoring](#docker-and-monitoring)
- [Deployment](#deployment)
- [Project structure](#project-structure)
- [Limitations and roadmap](#limitations-and-roadmap)
- [Contributing](#contributing)
- [License](#license)

## Live demo

| Resource | URL |
|---|---|
| Swagger UI | [Live API documentation](https://financial-transaction-system.onrender.com/swagger-ui/index.html) |
| Health check | [API health](https://financial-transaction-system.onrender.com/actuator/health) |

The API runs on a Render free-tier instance with an Aiven MySQL database, so the first request after a period of inactivity can be slow.

## Architecture

A single Spring Boot application, organized by feature, backed by MySQL.

```mermaid
flowchart TD
    Client[REST client] --> Security[Rate limit and JWT filters]
    Security --> API[REST controllers]
    API --> Services[Business services]
    Services --> DB[("MySQL<br/>accounts, transfers, ledger,<br/>idempotency, outbox, audit")]
    Worker[Outbox scheduler] -->|polls pending events| DB
    Worker -->|writes audit logs| DB
    Recovery[Reconciliation recovery scheduler] -->|fails stale runs| DB
    Prometheus[Prometheus] -->|scrapes /actuator/prometheus| API
    Grafana[Grafana] -->|queries| Prometheus
```

## How a transfer works

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant S as TransferService
    participant DB as MySQL

    C->>S: POST /transfers with Idempotency-Key
    S->>DB: Look up key
    alt Key completed with the same payload
        S-->>C: Stored response (no second transfer)
    else New key
        S->>DB: Save idempotency record IN_PROGRESS (own transaction)
        S->>DB: Save transfer PENDING (own transaction)
        rect rgba(128, 128, 128, 0.15)
            Note over S,DB: One atomic transaction
            S->>DB: Lock transfer, then accounts by ascending ID
            S->>DB: Validate, debit source, credit destination
            S->>DB: Mark SUCCESS, write DEBIT and CREDIT entries
            S->>DB: Write outbox event
        end
        S->>DB: Mark idempotency record COMPLETED (own transaction)
        S-->>C: 201 Created
    end
```

If processing fails, the atomic transaction rolls back. The service then marks the transfer `FAILED`, marks the idempotency record `FAILED`, and writes a failure audit log. If the final state cannot be confirmed, the record stays `IN_PROGRESS` so a retry can recover it.

## Tech stack

| Area | Technology |
|---|---|
| Language and framework | Java 21, Spring Boot 4.1.1, Spring MVC |
| Persistence | Spring Data JPA, Hibernate, MySQL 8, Flyway |
| Security | Spring Security, JJWT 0.12.6, BCrypt, Bucket4j 8.10.1 |
| API documentation | Springdoc OpenAPI 3.2.0, Swagger UI |
| Observability | Actuator, Micrometer, Prometheus, Grafana |
| Build and test | Maven, JUnit 5, Mockito, Spring Boot Test |
| Packaging | Docker, Docker Compose |

## Quick start

### Prerequisites

- JDK 21
- MySQL 8, running on `localhost:3306`
- Git
- Internet access for the first build (the Maven Wrapper downloads Maven and dependencies)

### 1. Clone

```bash
git clone https://github.com/Omkarpisal2004/financial-transaction-system.git
cd financial-transaction-system
```

### 2. Create the database

```sql
CREATE DATABASE financial_transaction_db;
```

Start with an empty database. Flyway creates the tables on first startup.

### 3. Set environment variables

`JWT_SECRET` must be **at least 32 bytes**, otherwise the application will not start.

**Linux / macOS**

```bash
export DB_PASSWORD="<your-mysql-password>"
export JWT_SECRET="$(openssl rand -base64 48)"
```

**Windows PowerShell**

```powershell
$env:DB_PASSWORD="<your-mysql-password>"
$env:JWT_SECRET="<random-string-of-at-least-32-characters>"
```

The default `dev` profile connects as `root`. To use another MySQL user, also set `SPRING_DATASOURCE_USERNAME`.

### 4. Run

**Linux / macOS**

```bash
sh mvnw spring-boot:run
```

**Windows PowerShell**

```powershell
.\mvnw.cmd spring-boot:run
```

### 5. Verify

| Check | URL |
|---|---|
| Health | [http://localhost:8080/actuator/health](http://localhost:8080/actuator/health) |
| Swagger UI | [http://localhost:8080/swagger-ui/index.html](http://localhost:8080/swagger-ui/index.html) |
| OpenAPI JSON | [http://localhost:8080/v3/api-docs](http://localhost:8080/v3/api-docs) |

## Usage

This walkthrough uses `curl` in a Bash shell. On Windows, use Git Bash or Swagger UI.

> [!NOTE]
> The API allows **10 requests per minute per client address**, including health checks. Swagger UI and OpenAPI routes are exempt. If you receive `429 Too Many Requests`, wait one minute.

**1. Register and log in**

```bash
BASE=http://localhost:8080

curl -X POST "$BASE/users" -H "Content-Type: application/json" \
  -d '{"name":"Example User","email":"user@example.com","password":"change-me-123"}'

curl -X POST "$BASE/auth/login" -H "Content-Type: application/json" \
  -d '{"email":"user@example.com","password":"change-me-123"}'
```

Copy `token` from the login response. Tokens expire after one hour.

```bash
TOKEN="<paste-token>"
```

**2. Create two accounts** (run twice, and note each `id`)

```bash
curl -X POST "$BASE/accounts" -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" -d '{"accountType":"SAVINGS"}'
```

```bash
FROM_ID=<first-account-id>
TO_ID=<second-account-id>
```

**3. Deposit**

```bash
curl -X POST "$BASE/accounts/$FROM_ID/deposit" -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" -d '{"amount":500.00}'
```

**4. Transfer, then retry**

Run this command twice. The second call returns the stored result without moving money again.

```bash
curl -X POST "$BASE/transfers" -H "Authorization: Bearer $TOKEN" \
  -H "Idempotency-Key: demo-transfer-001" -H "Content-Type: application/json" \
  -d "{\"fromAccountId\":$FROM_ID,\"toAccountId\":$TO_ID,\"amount\":200.00}"
```

Response shape:

```json
{
  "transactionId": "<uuid>",
  "fromAccountId": 1,
  "toAccountId": 2,
  "amount": 200.00,
  "status": "SUCCESS"
}
```

Idempotency keys are unique across all users, so choose a new value (such as a UUID) for each new transfer.

**5. Inspect the ledger**

```bash
curl "$BASE/accounts/$FROM_ID/transactions" -H "Authorization: Bearer $TOKEN"
```

## Configuration

### Environment variables

| Variable | Profile | Required | Description |
|---|---|---|---|
| `JWT_SECRET` | all | Yes | HMAC signing key, at least 32 bytes |
| `DB_PASSWORD` | all | Yes | Database password |
| `DB_URL` | `prod` | Yes | JDBC URL |
| `DB_USERNAME` | `prod` | Yes | Database user |
| `SPRING_PROFILES_ACTIVE` | all | No | Defaults to `dev` |
| `PORT` | all | No | Defaults to `8080` |

### Profiles

| Profile | Intended use | Behavior |
|---|---|---|
| `dev` | Local development | Verbose SQL and security logging; `/actuator/prometheus` is **public** |
| `test` | Automated tests | Uses `financial_transaction_test_db` |
| `prod` | Hosted deployment | External database settings; reduced logging; Prometheus endpoint requires `ADMIN` |

> [!WARNING]
> Never expose the `dev` profile publicly. It logs SQL parameter values and leaves the Prometheus endpoint open.

### Application properties

| Property | Default | Description |
|---|---|---|
| `jwt.expiration` | `3600000` | Token lifetime in milliseconds |
| `outbox.processing.interval-ms` | `30000` | Delay between outbox polls |
| `reconciliation.recovery.interval-ms` | `60000` | Delay between recovery checks |
| `reconciliation.recovery.stale-after-minutes` | `15` | Age at which an unfinished run is marked `FAILED` |

### Database migrations

Versioned SQL lives in `src/main/resources/db/migration/`. Hibernate runs with `ddl-auto=validate`, so it checks the schema and never changes it.

The `prod` profile enables `baseline-on-migrate` at version 1 for existing databases that have no Flyway history. Back up the database and review its schema before the first such deployment.

## API reference

Swagger UI shows the request and response schemas.

| Method | Endpoint | Purpose | Access |
|---|---|---|---|
| `POST` | `/users` | Register | Public |
| `POST` | `/auth/login` | Obtain a JWT | Public |
| `GET` | `/users/{id}` | User profile | Self or `ADMIN` |
| `POST` | `/accounts` | Create a `SAVINGS` or `CURRENT` account (INR) | Authenticated |
| `GET` | `/accounts/{id}` | Account details | Owner or `ADMIN` |
| `GET` | `/accounts/{id}/balance` | Balance | Owner or `ADMIN` |
| `GET` | `/accounts/{id}/transactions` | Ledger history | Owner or `ADMIN` |
| `POST` | `/accounts/{accountId}/deposit` | Simulated deposit | Owner |
| `POST` | `/transfers` | Transfer funds (needs `Idempotency-Key`) | Owner of source account |
| `GET` | `/transfers/{transactionId}` | Transfer details | Either account owner or `ADMIN` |
| `PATCH` | `/admin/users/{id}/status` | Set `ACTIVE` or `BLOCKED` | `ADMIN` |
| `GET` | `/admin/reconciliation/transfers` | Run reconciliation and return a report | `ADMIN` |

<details>
<summary><strong>Transaction history parameters</strong></summary>

| Parameter | Default | Description |
|---|---|---|
| `page` | `0` | Zero-based page number |
| `size` | `10` | Page size |
| `sortBy` | `createdAt` | Sort property |
| `direction` | `desc` | `asc` or `desc` |
| `entryType` | none | `CREDIT` or `DEBIT` |
| `startDate` | none | ISO date-time, for example `2026-10-01T00:00:00` |
| `endDate` | none | ISO date-time |

</details>

<details>
<summary><strong>Common error responses</strong></summary>

| Situation | Status |
|---|---|
| Validation failure, unknown account, or insufficient balance | `400` |
| Missing or invalid `Idempotency-Key`, or key reused with a different payload | `400` |
| Bad credentials, or missing or invalid token | `401` |
| Resource or idempotency key belongs to another user | `403` |
| Email already registered | `409` |
| Rate limit exceeded | `429` |
| Retry with the key of a failed transfer | `500` (known issue) |
| Deposit to an inactive account, or unknown `sortBy` property | `500` (known issue) |
| Registration without an `email` field | `500` (known issue) |

</details>

### Creating an administrator

Registration always creates a `USER`. For local testing, promote a user directly in MySQL, then call the admin routes with that user's token:

```sql
UPDATE financial_transaction_db.users
SET role = 'ADMIN'
WHERE email = 'user@example.com';
```

## Design notes

### Idempotency

| Request | Behavior |
|---|---|
| New key | Creates an `IN_PROGRESS` record and processes the transfer |
| Same key and payload, `COMPLETED` | Returns the stored response |
| Same key and payload, `IN_PROGRESS` | Attempts recovery based on the transfer's state |
| Same key and payload, `FAILED` | Rejected; send a new key to try again |
| Same key, different payload | Rejected |
| Same key, different user | Rejected |

Keys are limited to 100 characters.

### Ledger

A successful transfer writes one `DEBIT` on the source account and one matching `CREDIT` on the destination. A deposit writes a single `CREDIT`: the project does not model the offsetting cash or settlement account.

```text
Ledger balance = SUM(CREDIT amounts) - SUM(DEBIT amounts)
```

### Transactional outbox

Successful transfers and deposits write an outbox event in the same transaction as the balance change. A scheduler reads up to 100 due events per poll, locks each one, writes an audit log, and marks it processed. Failures are retried after 1, 2, 4, and 8 minutes; the fifth failure marks the event `FAILED`. No external message broker is used.

### Reconciliation

Each run checks that successful transfers have a correct debit and credit pair, that other transfers have no ledger entries, and that stored balances match ledger-derived balances. Runs and exceptions are persisted. Reconciliation **reports** discrepancies and never repairs them.

### Security

- Stateless JWT authentication with BCrypt password hashing.
- Role checks and resource ownership checks.
- Changing a user's status invalidates that user's existing tokens.
- In-memory rate limiting (Bucket4j).

## Failure testing and performance

- [Failure scenarios](FAILURE_SCENARIOS.md): partial writes, lost updates, deadlocks, duplicate requests, and database outages.
- [Performance notes](PERFORMANCE_NOTES.md): lock contention on a heavily used account.

### HTTP load testing (k6)

Transfer API load testing was performed locally using k6 against the running Spring Boot application and a dedicated MySQL test database.

**Test 1: Concurrent transfer requests**

| Metric | Result |
|---|---:|
| Virtual users | 20 |
| HTTP requests | 100 |
| Successful transfers | 100 |
| Failed transfers | 0 |
| Average response time | 319.86 ms |
| p90 response time | 690.03 ms |
| p95 response time | 694.01 ms |
| HTTP request rate | 45.89 req/s |

**Test 2: Sustained load**

| Metric | Result |
|---|---:|
| Virtual users | 20 |
| Test duration | 30 seconds |
| Completed iterations | 4,504 |
| Successful transfers | 1,000 |
| Failed transfers | 3,524 |
| Average response time | 25.89 ms |
| p90 response time | 104.02 ms |
| p95 response time | 132.30 ms |
| HTTP request rate | 71.59 req/s |

The sustained test exercised the application's rate limiter. Requests exceeding the configured limit received HTTP 429 responses. The k6 success-rate threshold was not met because the test expected HTTP 201 for every request.

The success and failure counters include 20 requests from iterations that were still in progress when the 30-second test ended. Therefore, the outcome counters do not exactly match the completed iteration count.

**Database integrity verification**

Across both runs, database queries verified:

- 1,100 successful persisted transfers.
- 2,200 ledger entries: 1,100 debits and 1,100 matching credits.
- ₹1,10,000 in total debits and ₹1,10,000 in total credits.
- ₹2,00,000 total balance conserved across 40 test accounts.

These are local test results, not production capacity benchmarks. The sustained test also demonstrates rate-limiting behaviour rather than unrestricted backend throughput.

## Testing

The latest recorded Maven test run completed with **41 tests, 0 failures, 0 errors, and 0 skipped**.

Tests include integration tests that need a real MySQL server and write data to it. **Use only disposable local databases.**

1. Create both test databases:

   ```sql
   CREATE DATABASE financial_transaction_test_db;
   CREATE DATABASE financial_transaction_flyway_check;
   ```

2. Set `DB_PASSWORD` and `JWT_SECRET` as in [Quick start](#3-set-environment-variables).
3. Make sure `SPRING_DATASOURCE_URL` is **not** set, because it would redirect tests to that database.
4. Run:

   **Linux / macOS**

   ```bash
   sh mvnw test
   ```

   **Windows PowerShell**

   ```powershell
   .\mvnw.cmd test
   ```

Test classes select the `test` profile themselves where needed. Coverage areas include transfer and deposit rollback, concurrent transfers and deadlocks, same-key concurrency, ledger consistency, outbox retries, Flyway startup, reconciliation, and a basic service-level load test.

## Docker and monitoring

Docker Compose starts the API (in the `dev` profile), Prometheus, and Grafana. **MySQL is not included**; the API connects to your host at `host.docker.internal:3306`.

### Host setup

- Create `financial_transaction_db`.
- MySQL must accept connections from containers, both in its bind address and in the user's allowed host.
- **Linux only:** add this `docker-compose.override.yml` so that the host name resolves:

  ```yaml
  services:
    api:
      extra_hosts:
        - "host.docker.internal:host-gateway"
  ```

### Start

With `DB_PASSWORD` and `JWT_SECRET` set:

```bash
docker build -t financial-transaction-api:1.0 .
docker compose up -d
docker compose logs --tail=100 api
```

Stop with `docker compose down`.

| Service | URL |
|---|---|
| API | [http://localhost:8080](http://localhost:8080) |
| Prometheus | [http://localhost:9090](http://localhost:9090) |
| Grafana | [http://localhost:3000](http://localhost:3000) |

### Grafana

Sign in with the image's default credentials (`admin` / `admin`), change the password, and add a Prometheus data source with the URL `http://prometheus:9090`. The repository does not yet ship a dashboard definition.

### Metrics

| Prometheus metric | Meaning |
|---|---|
| `transfers_success_total` | Successful transfers |
| `transfers_failure_total` | Failed transfers |
| `transfers_processing_duration_seconds` | Processing time (count, sum, max) |

Standard JVM, HTTP, and connection pool metrics are also available. In every profile `/actuator/health` is public and `/actuator/info` and `/actuator/metrics` require `ADMIN`. `/actuator/prometheus` requires `ADMIN` outside the `dev` profile, so a production scraper needs authentication.

## Deployment

The Docker image builds the application with tests skipped, so run the tests first.

```bash
docker build -t financial-transaction-api:1.0 .

docker run -p 8080:8080 \
  -e SPRING_PROFILES_ACTIVE=prod \
  -e DB_URL="jdbc:mysql://<host>:<port>/<database>?sslMode=REQUIRED" \
  -e DB_USERNAME="<database-user>" \
  -e DB_PASSWORD \
  -e JWT_SECRET \
  financial-transaction-api:1.0
```

For a hosted service such as Render, deploy from the `Dockerfile` and set the same variables in the platform's secret settings.

## Project structure

```text
src/main/java/com/financialtransaction/
├── account/          Accounts and deposits
├── audit/            Audit logs
├── auth/             Login
├── config/           Security and OpenAPI configuration
├── exception/        Error handling
├── idempotency/      Idempotency records and request hashing
├── ledger/           Ledger entries and queries
├── outbox/           Outbox processing and scheduler
├── reconciliation/   Reconciliation runs and recovery
├── security/         JWT and rate limit filters
├── transfer/         Transfer initiation, processing, failure handling
└── user/             Registration and administration
src/main/resources/   Profiles and Flyway migrations
src/test/java/        Unit and integration tests
monitoring/           Prometheus configuration
```

## Limitations and roadmap

| Current limitation | Possible next step |
|---|---|
| Rate limit buckets are per instance; behind a reverse proxy, clients may share one bucket | Trusted forwarded headers and a distributed limiter |
| Any user can deposit simulated funds into their own account | Restricted funding flow with a contra ledger account |
| Heavily used accounts serialize on row locks | Measure, then evaluate retry, queuing, or account partitioning |
| Reconciliation loads all records into memory and runs synchronously | Batched, scheduled reconciliation |
| Saved reconciliation runs and exceptions have no read API | Endpoints to list and resolve exceptions |
| Deposits have no idempotency key, so a retried deposit is applied twice | Require `Idempotency-Key` on deposits |
| No API changes an account's status | Admin endpoint to block or close accounts |
| Transaction history page size is not capped, and idempotency records never expire | Page size limit and a cleanup job |
| Most automated tests call services directly; HTTP load testing covers the transfer endpoint, but full API and security integration coverage remains limited | More API-level integration tests, including security and concurrency |
| Failed outbox events need manual attention | Alerting and a replay tool |
| Tests require a manually prepared MySQL server | Testcontainers and continuous integration |
| No independent security review or production load test | Security hardening and benchmarking |

## Contributing

Issues and pull requests are welcome.

1. Open an issue describing the bug or proposal.
2. Create a branch from the default branch.
3. Add or update tests, and run the test suite.
4. Open a pull request that explains the change and how you verified it.

Never commit credentials. Add schema changes as a new Flyway migration; do not edit an applied one.

## License

Released under the [MIT License](LICENSE).

## Author

**Omkar Pisal**, Java backend developer

[GitHub](https://github.com/Omkarpisal2004)