# Financial Transaction System

A banking-focused REST API built with Java and Spring Boot, implementing secure account management, transactional fund transfers, idempotency, concurrency control, double-entry ledger entries, audit logging, and reconciliation.

The project focuses on backend engineering challenges involved in maintaining financial consistency under concurrent requests and partial failures.

> **Project scope:** This is an interview-focused, production-like engineering demonstration. It is not an independently audited, certified, or production banking system.

## Table of Contents

- [Overview](#overview)
- [Technology Stack](#technology-stack)
- [Architecture](#architecture)
- [Core Features](#core-features)
- [Transfer Lifecycle](#transfer-lifecycle)
- [Idempotency](#idempotency)
- [Concurrency Control](#concurrency-control)
- [Double-Entry Ledger](#double-entry-ledger)
- [Transactional Outbox](#transactional-outbox)
- [Audit Logging](#audit-logging)
- [Reconciliation](#reconciliation)
- [Security](#security)
- [Rate Limiting](#rate-limiting)
- [Monitoring](#monitoring)
- [API Reference](#api-reference)
- [Project Structure](#project-structure)
- [Local Setup](#local-setup)
- [Configuration](#configuration)
- [Running Tests](#running-tests)
- [Docker](#docker)
- [Known Limitations](#known-limitations)
- [Future Improvements](#future-improvements)

## Overview

The Financial Transaction System provides REST APIs for users to register, authenticate, create accounts, deposit funds, and transfer money between accounts.

The main engineering focus is the transfer workflow.

A transfer is not implemented as a simple balance update. It uses independently persisted idempotency and transfer records, an atomic financial-processing transaction, pessimistic database locking, double-entry ledger entries, and a transactional outbox event.

### Engineering Objectives

- Maintain consistency between account balances and transfer records.
- Prevent duplicate financial execution during request retries.
- Handle concurrent transfers safely.
- Reduce deadlock risk through consistent account lock ordering.
- Record financial movements using debit and credit ledger entries.
- Persist completion events atomically with financial changes.
- Enforce authentication, authorization, and account ownership.
- Detect discrepancies through reconciliation.

## Technology Stack

| Category | Technology |
|---|---|
| Language | Java 21 |
| Framework | Spring Boot 4.1.1 |
| Build Tool | Maven |
| Database | MySQL |
| Persistence | Spring Data JPA, Hibernate |
| Database Migrations | Flyway |
| Security | Spring Security |
| Authentication | JWT |
| Password Hashing | BCrypt |
| JWT Library | JJWT 0.12.6 |
| Rate Limiting | Bucket4j 8.10.1 |
| API Documentation | Springdoc OpenAPI |
| Monitoring | Spring Boot Actuator, Micrometer |
| Metrics | Prometheus |
| Dashboards | Grafana |
| Containerization | Docker, Docker Compose |

## Architecture

The application follows a feature-based package structure. Controllers handle HTTP requests, services coordinate business operations, repositories interact with the database, and entities represent persisted domain data.

```mermaid
flowchart TD
    Client[Client]
    Security[Spring Security]
    Controllers[REST Controllers]

    subgraph Application["Spring Boot Application"]
        Users[User and Authentication]
        Accounts[Account Management]
        Transfers[Transfer Processing]
        Idempotency[Idempotency]
        Ledger[Ledger]
        Audit[Audit Logging]
        Outbox[Transactional Outbox]
        Reconciliation[Reconciliation]
    end

    Database[(MySQL)]
    Monitoring[Actuator and Micrometer]
    Prometheus[Prometheus]
    Grafana[Grafana]

    Client --> Security
    Security --> Controllers
    Controllers --> Users
    Controllers --> Accounts
    Controllers --> Transfers

    Transfers --> Idempotency
    Transfers --> Ledger
    Transfers --> Outbox
    Transfers --> Audit

    Users --> Database
    Accounts --> Database
    Transfers --> Database
    Idempotency --> Database
    Ledger --> Database
    Outbox --> Database
    Audit --> Database
    Reconciliation --> Database

    Monitoring --> Prometheus
    Prometheus --> Grafana
```

## Core Features

### User and Account Management

- User registration and authentication.
- BCrypt password hashing.
- JWT-based authentication.
- Savings and current account types.
- Account ownership validation.
- Account status management.
- INR-denominated account operations.

### Deposits

- Deposit validation.
- Account balance updates.
- Corresponding CREDIT ledger entry.
- Transactional persistence.

### Fund Transfers

- Source and destination account validation.
- Same-account transfer prevention.
- Positive amount and supported precision validation.
- Account ownership verification.
- Account status and currency checks.
- Insufficient balance validation.
- Idempotent request processing.
- Concurrent transfer protection.
- Double-entry ledger recording.

## Transfer Lifecycle

The transfer workflow is divided into independently persisted stages and an atomic financial-processing stage.

### High-Level Flow

```mermaid
flowchart TD
    A[Receive Transfer Request] --> B[Authenticate User]
    B --> C[Check Idempotency Key]
    C --> D[Persist IN_PROGRESS]
    D --> E[Create PENDING Transfer]
    E --> F[Process Financial Transaction]

    F --> G{Processing Successful?}

    G -->|Yes| H[Update Account Balances]
    H --> I[Mark Transfer SUCCESS]
    I --> J[Create Debit and Credit Entries]
    J --> K[Persist Outbox Event]
    K --> L[Commit Financial Transaction]
    L --> M[Mark Idempotency COMPLETED]
    M --> N[Return Response]

    G -->|No| O[Rollback Financial Transaction]
    O --> P[Attempt PENDING to FAILED]
    P --> Q[Update Idempotency Status When Appropriate]
    Q --> R[Return Error]
```

### Detailed Processing Stages

**Stage 1 — Idempotency Initialization**

- The authenticated user ID is obtained.
- The request payload is serialized.
- A SHA-256 request hash is calculated.
- The idempotency key is checked.
- A new `IN_PROGRESS` record is persisted using `REQUIRES_NEW`.

**Stage 2 — Transfer Initiation**

- A unique transaction ID is generated.
- Source and destination accounts are loaded.
- A `PENDING` transfer record is created.
- The record is persisted independently using `REQUIRES_NEW`.
- Existing transfers with the same transaction ID are validated and reused rather than inserted again.

**Stage 3 — Atomic Financial Processing**

`TransferProcessingService.processTransfer()` executes within a transactional boundary.

It performs:

1. Locks the transfer row.
2. Verifies that the transfer is `PENDING`.
3. Validates the request against the persisted transfer.
4. Acquires both account locks in ascending account ID order.
5. Validates account ownership, status, currency, and available balance.
6. Debits the source account.
7. Credits the destination account.
8. Marks the transfer `SUCCESS`.
9. Creates the DEBIT and CREDIT ledger entries.
10. Persists a `TRANSFER_COMPLETED` outbox event.

These operations commit or roll back together.

**Stage 4 — Idempotency Completion**

After successful financial processing:

- The response is serialized.
- The idempotency record is updated to `COMPLETED`.
- The response is stored for subsequent retries.
- The stored response can be returned without executing the financial transfer again.

Idempotency completion uses an independent transaction.

**Failure Handling**

If financial processing fails:

1. The financial transaction rolls back.
2. `TransferFailureService` attempts to transition the transfer from `PENDING` to `FAILED`.
3. The failure reason is persisted separately.
4. The idempotency record is marked `FAILED` when the failure transition is confirmed.
5. If the committed transfer state is uncertain, the idempotency record is kept `IN_PROGRESS` for recovery rather than blindly marked failed.

The failure transition cannot overwrite a transfer that is already `SUCCESS` or `FAILED`.

## Idempotency

The transfer API requires an `Idempotency-Key` header.

The implementation uses persistent database records to coordinate retries and prevent duplicate execution.

### Request Validation

Each request is serialized and hashed using SHA-256.

The system compares the incoming request hash with the hash stored against the idempotency key.

| Scenario | Behavior |
|---|---|
| New key | Create an `IN_PROGRESS` record |
| Same key, same payload, completed request | Return stored response |
| Same key, different payload | Reject conflicting request |
| Same key, different user | Reject through ownership validation |
| Existing `IN_PROGRESS` request | Attempt recovery |
| Existing `FAILED` request | Reject previous failed request |

### Idempotency State Transitions

```mermaid
stateDiagram-v2
    [*] --> IN_PROGRESS
    IN_PROGRESS --> COMPLETED
    IN_PROGRESS --> FAILED
```

### Persistence and Concurrency

The idempotency service uses:

- A unique idempotency key constraint.
- SHA-256 request hashing.
- Independently committed state updates using `REQUIRES_NEW`.
- Pessimistic locking when updating an existing record.
- User ownership verification before returning or updating records.

### Recovery Behavior

For an existing `IN_PROGRESS` record:

- If its transfer is missing, the application attempts to create the corresponding `PENDING` transfer.
- If the transfer is `PENDING`, financial processing is attempted again.
- If the transfer is already `SUCCESS`, the response is reconstructed and idempotency completion is attempted.
- If the transfer is `FAILED`, the idempotency record is synchronized to `FAILED` and the request is rejected.

This recovery logic helps handle interruptions between independently persisted stages.

## Concurrency Control

Concurrent transfers can otherwise cause lost updates, overspending, or database deadlocks.

The application uses pessimistic write locking for transfer and account records.

### Transfer Locking

The existing transfer row is acquired using a pessimistic write-locking repository query before processing.

Only `PENDING` transfers can enter financial processing.

### Account Locking

Both accounts are locked in ascending account ID order.

For example:

```text
Transfer A → B:
    Lock A
    Lock B

Transfer B → A:
    Lock A
    Lock B
```

Consistent lock ordering reduces circular lock acquisition and the risk of deadlocks during opposite-direction transfers.

### Financial Consistency

Account balance updates, transfer status, ledger entries, and the completion outbox event are committed in one transaction.

If any operation fails, the financial transaction rolls back.

## Double-Entry Ledger

The system records financial movements using debit and credit ledger entries.

For a successful transfer of ₹1,000:

| Account | Entry Type | Amount |
|---|---|---:|
| Source Account | DEBIT | ₹1,000 |
| Destination Account | CREDIT | ₹1,000 |

Both entries are created within the same financial transaction as the account balance updates.

### Ledger Balance Calculation

```sql
SELECT
    account_id,
    SUM(
        CASE
            WHEN entry_type = 'CREDIT' THEN amount
            WHEN entry_type = 'DEBIT' THEN -amount
            ELSE 0
        END
    ) AS ledger_balance
FROM ledger_entries
GROUP BY account_id;
```

The ledger-derived balance can be compared with the stored account balance during reconciliation.

## Transactional Outbox

The application uses a database-backed transactional outbox.

When a transfer succeeds, a `TRANSFER_COMPLETED` event is persisted in the same transaction as:

- Source account debit.
- Destination account credit.
- Transfer status update.
- Debit ledger entry.
- Credit ledger entry.

This prevents the application from committing the financial changes without also persisting the corresponding outbox event.

### Outbox Processing

The outbox scheduler processes pending events from the database.

The implementation includes:

- Scheduled event processing.
- Pessimistic locking during event processing.
- Processing status management.
- Retry handling.
- Backoff intervals.
- Failed-event state after repeated attempts.

The current implementation uses database-backed processing rather than an external message broker.

## Audit Logging

The application records important operations through audit logs.

Transfer completion also has an after-commit audit listener.

The audit service uses an independent transaction so audit persistence is separated from the original business transaction.

Transfer failure handling also attempts to persist a failure audit record.

## Reconciliation

The reconciliation module compares transfer records, ledger entries, and account balances to identify inconsistencies.

The checks include:

- Successful transfers with the expected debit and credit entries.
- Non-successful transfers with unexpected ledger entries.
- Ledger entries referencing unknown transfers.
- Stored account balances versus ledger-derived balances.

Reconciliation reports discrepancies for investigation.

**Reconciliation does not automatically repair account balances or ledger records.**

The module also includes reconciliation run persistence, exception records, and stale-run recovery mechanisms.

## Security

The application uses Spring Security with stateless JWT authentication.

### Authentication

- JWT-based authentication.
- BCrypt password hashing.
- Stateless session management.
- Custom JWT authentication filter.

### Authorization

- Public user registration and login.
- Authenticated access to protected account and transfer operations.
- Account ownership checks.
- Transfer participant checks.
- ADMIN-only administrative endpoints.

### Transfer Access

A transfer can be viewed by:

- Its source account owner.
- Its destination account owner.
- An ADMIN user.

Other authenticated users are denied access.

### API Documentation Security

Swagger/OpenAPI annotations describe the authentication requirements for API documentation.

Runtime authorization is enforced separately by Spring Security.

## Rate Limiting

Bucket4j is used to limit incoming requests.

Current configuration:

- 10 requests per minute per IP address.
- In-memory bucket storage.

This is a local, application-instance-level implementation, not a distributed rate limiter.

## Monitoring

The application integrates:

- Spring Boot Actuator.
- Micrometer metrics.
- Prometheus.
- Grafana.

### Exposed Actuator Endpoints

| Endpoint | Access |
|---|---|
| `/actuator/health` | Public |
| `/actuator/info` | ADMIN |
| `/actuator/metrics` | ADMIN |
| `/actuator/prometheus` | ADMIN |

### Transfer Metrics

The transfer service records:

- `transfers.success`
- `transfers.failure`
- `transfers.processing.duration`

### Local Monitoring Architecture

```mermaid
flowchart TD
    App[Spring Boot Application]
    Actuator[Actuator and Micrometer]
    Prometheus[Prometheus]
    Grafana[Grafana Dashboard]

    App --> Actuator
    Actuator --> Prometheus
    Prometheus --> Grafana
```

Prometheus scrapes the application's `/actuator/prometheus` endpoint at a configured interval.

Grafana provides dashboards for monitoring application and JVM metrics.

## API Reference

Base URL for local development:

```text
http://localhost:8080
```

### User and Authentication APIs

| Method | Endpoint | Description |
|---|---|---|
| POST | `/users` | Register a user |
| GET | `/users/{id}` | Retrieve user details |
| POST | `/auth/login` | Authenticate and obtain JWT |
| PATCH | `/admin/users/{id}/status` | Update user status |

### Account APIs

| Method | Endpoint | Description |
|---|---|---|
| POST | `/accounts` | Create an account |
| GET | `/accounts/{id}` | Retrieve account details |
| GET | `/accounts/{id}/balance` | Retrieve account balance |
| GET | `/accounts/{id}/transactions` | Retrieve paginated transaction history |
| POST | `/accounts/{accountId}/deposit` | Deposit funds |

### Transfer APIs

| Method | Endpoint | Description |
|---|---|---|
| POST | `/transfers` | Initiate a transfer |
| GET | `/transfers/{transactionId}` | Retrieve transfer details |

### Reconciliation API

| Method | Endpoint | Description |
|---|---|---|
| GET | `/admin/reconciliation/transfers` | Retrieve transfer reconciliation information |

### Transfer Request

`POST /transfers`

Required header:

```http
Idempotency-Key: unique-request-key
Authorization: Bearer <JWT>
Content-Type: application/json
```

Request body:

```json
{
  "fromAccountId": 1,
  "toAccountId": 2,
  "amount": 1000.00
}
```

### Transaction History Filtering

The account transaction history endpoint supports:

| Parameter | Description |
|---|---|
| `page` | Page number |
| `size` | Page size |
| `sortBy` | Sorting field |
| `direction` | Sort direction |
| `entryType` | Filter by ledger entry type |
| `startDate` | Start date filter |
| `endDate` | End date filter |

### Swagger UI

After starting the application:

```text
http://localhost:8080/swagger-ui/index.html
```

OpenAPI specification:

```text
http://localhost:8080/v3/api-docs
```

To test authenticated endpoints:

1. Register a user.
2. Authenticate through `/auth/login`.
3. Copy the JWT from the login response.
4. Select **Authorize** in Swagger UI.
5. Enter the bearer token.
6. Execute the protected endpoints.

## Project Structure

The application uses feature-based packages.

```text
src/
├── main/
│   ├── java/com/financialtransaction/
│   │   ├── account/
│   │   │   ├── controller/
│   │   │   ├── dto/
│   │   │   ├── entity/
│   │   │   ├── repository/
│   │   │   └── service/
│   │   ├── audit/
│   │   │   ├── entity/
│   │   │   ├── repository/
│   │   │   └── service/
│   │   ├── auth/
│   │   │   ├── controller/
│   │   │   ├── dto/
│   │   │   └── service/
│   │   ├── config/
│   │   ├── exception/
│   │   ├── idempotency/
│   │   │   ├── entity/
│   │   │   ├── repository/
│   │   │   ├── service/
│   │   │   └── util/
│   │   ├── ledger/
│   │   │   ├── dto/
│   │   │   ├── entity/
│   │   │   ├── repository/
│   │   │   └── specification/
│   │   ├── outbox/
│   │   │   ├── entity/
│   │   │   ├── repository/
│   │   │   └── service/
│   │   ├── reconciliation/
│   │   │   ├── controller/
│   │   │   ├── dto/
│   │   │   ├── entity/
│   │   │   ├── repository/
│   │   │   └── service/
│   │   ├── security/
│   │   │   ├── filter/
│   │   │   ├── jwt/
│   │   │   └── userdetails/
│   │   ├── transfer/
│   │   │   ├── controller/
│   │   │   ├── dto/
│   │   │   ├── entity/
│   │   │   ├── repository/
│   │   │   └── service/
│   │   └── user/
│   │       ├── controller/
│   │       ├── dto/
│   │       ├── entity/
│   │       ├── repository/
│   │       └── service/
│   └── resources/
│       ├── application.properties
│       ├── application-dev.properties
│       ├── application-prod.properties
│       ├── application-test.properties
│       └── db/migration/
└── test/
    └── java/com/financialtransaction/
```

## Local Setup

### Prerequisites

- Java 21
- Maven or the included Maven Wrapper
- MySQL
- Git

### 1. Clone the Repository

```bash
git clone https://github.com/Omkarpisal2004/financial-transaction-system.git
cd financial-transaction-system
```

### 2. Create the Database

Create a local MySQL database:

```sql
CREATE DATABASE financial_transaction_db;
```

Flyway manages schema migrations when the application starts.

### 3. Configure Environment Variables

Set the required database password and JWT secret.

Windows PowerShell:

```powershell
$env:DB_PASSWORD="your_database_password"
$env:JWT_SECRET="your_secure_jwt_secret"
```

The development profile uses the local MySQL connection configured in `application-dev.properties`.

### 4. Run the Application

Windows:

```powershell
.\mvnw.cmd spring-boot:run
```

Linux/macOS:

```bash
./mvnw spring-boot:run
```

### 5. Verify Application Health

```text
http://localhost:8080/actuator/health
```

Swagger UI:

```text
http://localhost:8080/swagger-ui/index.html
```

## Configuration

Configuration is separated by application profile.

| File | Purpose |
|---|---|
| `application.properties` | Shared application configuration |
| `application-dev.properties` | Local development configuration |
| `application-prod.properties` | Production-profile configuration |
| `application-test.properties` | Test configuration |

### Environment Variables

| Variable | Purpose |
|---|---|
| `JWT_SECRET` | JWT signing secret |
| `DB_PASSWORD` | Database password |
| `DB_URL` | Production JDBC database URL |
| `DB_USERNAME` | Production database username |
| `PORT` | Application listening port |

The application uses:

```properties
spring.jpa.hibernate.ddl-auto=validate
```

Flyway is responsible for schema migrations. Hibernate validates the database schema rather than automatically modifying it.

For a production-profile deployment, configure the external database variables and activate the `prod` profile.

Do not commit real credentials or signing secrets to version control.

## Running Tests

Run the Maven test suite:

```bash
.\mvnw.cmd test
```

On Linux/macOS:

```bash
./mvnw test
```

The test suite contains coverage for areas including:

- Transfer rollback.
- Deposit rollback.
- Concurrent transfers.
- Opposite-direction transfer locking.
- Same-idempotency-key concurrency.
- Ledger consistency.
- Outbox processing and retry behavior.
- Reconciliation persistence and processing.
- Flyway database initialization.

Tests require a correctly configured MySQL test database and matching credentials.

A successful Maven package build should not be interpreted as proof that every test passes. Test results should be evaluated from a fresh execution in the configured environment.

## Docker

The repository includes a multi-stage Dockerfile.

It uses Java 21 for building and running the application.

Build the image:

```bash
docker build -t financial-transaction-system .
```

Run the container with the required environment variables:

```bash
docker run -p 8080:8080 ^
  -e PORT=8080 ^
  -e JWT_SECRET=your_secure_jwt_secret ^
  -e DB_URL=your_jdbc_database_url ^
  -e DB_USERNAME=your_database_username ^
  -e DB_PASSWORD=your_database_password ^
  financial-transaction-system
```

The Docker build uses `-DskipTests`; tests are not executed during image creation.

### Docker Compose — Local Monitoring

The supplied `docker-compose.yml` starts Prometheus and Grafana.

```bash
docker compose up -d
```

Services:

| Service | Local URL |
|---|---|
| Prometheus | `http://localhost:9090` |
| Grafana | `http://localhost:3000` |

The Compose file starts the monitoring services only. It does not start the Spring Boot application or MySQL.

The Prometheus configuration expects the application to be accessible through `host.docker.internal:8080`.

## Known Limitations

The project intentionally documents implementation boundaries rather than presenting every component as production-ready.

- Rate limiting currently uses in-memory storage and is not distributed across application instances.
- The transactional outbox uses database-backed scheduling rather than an external message broker.
- Reconciliation identifies discrepancies but does not automatically repair them.
- The project has not undergone an independent banking security or compliance audit.
- Docker Compose provides local monitoring infrastructure, not a complete production deployment.
- Automated test execution depends on the configured MySQL environment.
- No public production deployment or availability guarantee is claimed here.

## Future Improvements

Potential engineering extensions include:

- Distributed rate limiting.
- External message broker integration for event delivery.
- Stronger outbox observability and operational tooling.
- Expanded reconciliation testing and operational workflows.
- Broader integration and failure-recovery testing.
- Deployment automation and production infrastructure hardening.

## Author

**Omkar Pisal**

Java Backend Developer | Spring Boot | REST APIs | MySQL | Backend Engineering