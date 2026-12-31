# Dovaryn Banking Platform

[![Quality](https://github.com/lcsalvess/dovaryn/actions/workflows/quality.yml/badge.svg?branch=master)](https://github.com/lcsalvess/dovaryn/actions/workflows/quality.yml)
[![Security](https://github.com/lcsalvess/dovaryn/actions/workflows/security.yml/badge.svg?branch=master)](https://github.com/lcsalvess/dovaryn/actions/workflows/security.yml)
[![OWASP Dependency-Check](https://github.com/lcsalvess/dovaryn/actions/workflows/dependency-check.yml/badge.svg?branch=master)](https://github.com/lcsalvess/dovaryn/actions/workflows/dependency-check.yml)
[![CodeQL](https://github.com/lcsalvess/dovaryn/actions/workflows/codeql.yml/badge.svg?branch=master)](https://github.com/lcsalvess/dovaryn/actions/workflows/codeql.yml)

## About

**Dovaryn Banking Platform** is a RESTful banking backend built with Java 21, Spring Boot, and PostgreSQL. It provides financial operations, user and client management, authentication and authorization, audit capabilities, external service integration, observability, and automated testing.

The platform follows a modular architecture with a focus on practical backend engineering principles, including separation of responsibilities, business rule enforcement, transactional consistency, database integrity, secure API design, concurrency control, and maintainable software architecture.

Originally developed as a pure Java application, Dovaryn evolved into a modular Spring Boot platform, progressively incorporating persistence, security, validation, external integrations, observability, and automated testing.

The project explores software engineering practices through the development of a realistic banking backend, emphasizing reliability, security, architectural boundaries, and data consistency.

---

## Technologies

| Technology           | Version | Description                                                                    |
| -------------------- | ------- | ------------------------------------------------------------------------------ |
| Java                 | 21      | Programming language                                                           |
| Spring Boot          | 4.2.1   | Backend framework                                                              |
| Spring Web MVC       | —       | REST API development                                                           |
| Spring RestClient    | —       | HTTP communication with external APIs                                          |
| Bean Validation      | —       | Request and parameter validation                                               |
| Spring Data JPA      | —       | Data access and persistence                                                    |
| Hibernate            | —       | JPA implementation and ORM                                                     |
| Spring Security      | —       | Authentication and authorization                                               |
| Spring Events        | —       | Decoupled operation logging                                                    |
| Spring Scheduling    | —       | Scheduled yield processing, balance reconciliation, and idempotency cleanup    |
| Spring Boot Actuator | —       | Health, info, metrics, and probes                                              |
| Micrometer           | —       | Metrics and observability                                                      |
| Prometheus           | —       | Metrics collection and alert rules                                             |
| Grafana              | —       | Metrics dashboards                                                             |
| Docker Compose       | —       | Optional local observability stack                                             |
| JWT (JJWT)           | —       | Stateless authentication                                                       |
| BCrypt               | —       | Password hashing                                                               |
| PostgreSQL           | 18      | Relational database                                                            |
| Flyway               | —       | Versioned database migrations, executed independently through the Maven Plugin |
| springdoc-openapi    | —       | OpenAPI / Swagger UI documentation                                             |
| Maven                | —       | Dependency management and build                                                |
| JUnit                | 6       | Unit and integration testing                                                   |
| Mockito              | 5       | Mocking for tests                                                              |

---

## Architecture

Dovaryn follows a modular layered architecture with clear separation between HTTP endpoints, business logic, persistence, security, and external integrations.

The architecture emphasizes explicit dependency boundaries, maintainable modules, and separation between application concerns.

For the package structure, request flow, and architectural details, see the [Architecture Documentation](docs/ARCHITECTURE.md).

---

## Features

### Authentication and Security

- **Authentication and authorization** with JWT and role-based access: `ADMIN` manages users and metrics, `EMPLOYEE` operates clients, accounts, and transactions, and `AUDITOR` reads the audit trail.
- **Password change**: any authenticated user can change their own password, revoking every previously issued token.
- **Logout**: authenticated users can log out, immediately invalidating previously issued tokens across every session.
- **Password policy**: new passwords must include uppercase and lowercase letters, a digit, and a special character, in addition to the character and UTF-8 byte limits.
- **Token revocation**: every JWT carries a credential version (`tv` claim) checked against the database, so tokens stop working after a password change, user deactivation, role change, or logout.
- **Login rate limiting**: limits login requests per IP and temporarily blocks a username per client IP, and globally at a higher threshold, after repeated failed attempts, returning `429 Too Many Requests` with a `Retry-After` header.
- **Sensitive data protection**: the CPF is masked in every client response.

### User and Client Management

- **User management**: user creation with role assignment, paginated listing with filters, deactivation and reactivation, role changes (an administrator cannot change their own role), and secure password storage using BCrypt.
- **Client management**: registration, listing, lookup, and partial updates (`PATCH`), including address data.
- **Identity normalization**: usernames and e-mails are trimmed and lowercased, so `Admin` and `admin` are the same user and e-mail uniqueness is case-insensitive.
- **Internal address lookup**: client creation and address updates resolve postal codes using ViaCEP, with BrasilAPI as a fallback provider.
- **Provider response validation**: addresses returned by external providers are validated before being used.

### Accounts and Financial Operations

- **Account management**: checking and savings accounts, with generated account numbers and check digits, and listing of a client's accounts filtered by type and status.
- **Transactions**: deposits, withdrawals, transfers between accounts, transaction history per account, and lookup by public identifier.
- **Transaction idempotency**: a required `Idempotency-Key` UUID prevents duplicate financial operations on retries and allows the original result to be recovered.
- **Idempotency cleanup**: removes expired idempotency records daily at 03:30 (`America/Sao_Paulo`) and after application startup, recovering cleanup missed while the application was offline (7-day retention by default).
- **Public transaction identifier**: every transaction has a UUID (`transactionCode`) exposed in responses, while the internal database ID is never returned.
- **Transfer traceability**: the two transactions of a transfer share a `transferCode`, so both legs can be correlated.
- **Transaction actor attribution**: every transaction records who performed it: the authenticated user for API operations (`performed_by_user_id`, including both legs of a transfer), or the system for automatic yields (`performed_by_system`).
- **Concurrency control**: pessimistic row locking (`SELECT ... FOR UPDATE`) on every operation that changes a balance or an account status, with a fixed lock order in transfers to avoid deadlocks.
- **Automatic savings yield**: a scheduled job credits a compounded daily yield to savings accounts, catching up on missed days after downtime and recovering pending days at startup.
- **Balance reconciliation**: a scheduled read-only check detects and logs differences between account balances and transaction balance snapshots.
- **Account cancellation**: validates balance and status, and is safe against concurrent deposits.

### Audit and Observability

- **Audit trail**: an append-only `audit_events` table, protected by database triggers, records business operations in the same transaction as the change, plus login events and the HTTP outcome of relevant requests, with client IP, reason, and HTTP status. `AUDITOR` users query it through `GET /api/v1/audit-events`. Paging uses a short-lived snapshot (`X-Audit-Snapshot` header), so pages stay consistent while new events arrive.
- **Audit growth protection**: repeated client errors are deduplicated, request paths are reduced to known routes, and audit writes pause briefly during database outages, so clients cannot control the size of the table and an outage is not amplified.
- **Decoupled operation logging** using Spring application events.
- **Request tracing** with a correlation ID present in the response header and in every log line.
- **Observability** with Spring Boot Actuator (health, info, metrics, and public liveness/readiness probes) and Micrometer timers, counters, and gauges.
- **Monitoring stack**: optional Docker Compose setup with Prometheus and Grafana, a provisioned dashboard, and alert rules. Metrics are scraped with a dedicated HTTP Basic credential, disabled by default.

### Data Integrity and Validation

- **Versioned database schema** managed by Flyway migrations, executed independently of the API runtime, and validated by Hibernate at application startup.
- **PostgreSQL schema separation**: application objects reside in the dedicated `core` schema, and Flyway migration history in the separate `flyway` schema. The `public` schema is retained for compatibility with historical migrations, while `dovaryn_admin` contains restricted administrative helper functions.
- **Database privilege separation**: separate PostgreSQL roles for application runtime (`dovaryn_api`), Flyway migrations (`dovaryn_migrator`), and isolated tests (`dovaryn_tester`). Runtime access is limited to explicitly granted tables, columns, sequences, and functions; the runtime role does not own application objects or create schemas.
- **Credential policy by user type**: `HUMAN` users must have a password, while `SYSTEM` users must not. The reserved `system_migration` identity is passwordless, inactive, and cannot authenticate.
- **Technical identity protection**: database constraints enforce the canonical `system_migration` username and reserve its internal e-mail address; a database trigger protects its immutable identity fields, prevents reactivation, and rejects deletion.
- **Input validation** using Bean Validation, with custom constraints for CPF, account number, check digit, password complexity, password byte length, and reserved usernames.
- **Strict JSON input types**: text fields reject numbers and booleans, and monetary amounts reject strings.
- **Pagination, sorting, and filtering** on list endpoints, with a whitelist of sortable fields per endpoint, a maximum page size of 100, and the `id` as tie-breaker for a stable order.
- **Global exception handling** with a consistent error response.

### Environment and Documentation

- **Environment profiles** (`local`, `prod`, and `test`) that separate database configuration and API documentation exposure.
- **Independent database migrations**: local and production schema changes are executed through the Flyway Maven Plugin before the API starts. The API runtime does not load Flyway or require migration credentials.
- **Interactive API documentation** with Swagger UI, enabled only in the `local` profile.

---

## Business Rules

Dovaryn enforces explicit business rules for clients, accounts, financial transactions, user management, and automated savings yield.

For detailed rules, validations, financial constraints, and concurrency behavior, see the [Business Rules Documentation](docs/BUSINESS_RULES.md).

---

## Security

The platform uses stateless JWT authentication, role-based authorization, credential-version token revocation, password validation, login rate limiting, and an audit trail of authentication and access events.

For authentication flows, role permissions, token validation, and security controls, see the [Security Documentation](docs/SECURITY.md).

---

## API Reference

The Dovaryn Banking API provides endpoints for authentication, user and client management, bank accounts, financial transactions, and transaction history.

List endpoints support pagination, sorting, and filtering where applicable. Financial operations require an `Idempotency-Key` header.

For the endpoint catalog, access rules, response behavior, and request examples, see the [API Reference](docs/API_REFERENCE.md).

Full request and response schemas are available through Swagger UI when running with the `local` profile.

---

## Operations

Error handling, application logging, correlation IDs, database backup and recovery, migration procedures, Actuator endpoints, custom metrics, the monitoring dashboard, and alert rules are covered in the [Operations Guide](docs/OPERATIONS.md).

---

## Database

Dovaryn uses PostgreSQL for persistence and Flyway for versioned schema migrations.

Migration files are maintained outside the application resources in `database/migration`. SQL callbacks are organized in `database/migration` and `database/callback`.

Application tables, sequences, and functions reside in the dedicated `core` schema. Flyway migration history is maintained in the separate `flyway` schema. Migration V35 moves application objects from the legacy `public` schema into `dovaryn_core`, while `public` remains available for compatibility with historical migrations. Migration V36 hardens the `system_migration` technical identity and enforces the database credential policy by user type, including constraints and a trigger that protect the reserved identity. Migration V37 renames `dovaryn_core` to `core`, and V38 moves the audit objects into the dedicated `audit` schema. V39 adds the `operations` schema with the history of internal job executions.

The restricted `dovaryn_admin` schema contains administrative helper functions used during database provisioning and migration.

In local and production environments, database migrations are executed independently through the Flyway Maven Plugin using `dovaryn_migrator`. The Spring Boot API uses `dovaryn_api` exclusively for runtime database operations and does not execute Flyway during startup.

The `test` profile keeps Flyway enabled for automated tests and uses the isolated `dovaryn_tester` role for both the application datasource and test migrations.

The migration process applies explicit least-privilege grants for runtime operations and restricts access to migration metadata and administrative helpers.

For database design, migrations, indexes, integrity constraints, role privileges, and schema details, see the [Database Documentation](docs/DATABASE.md). For database provisioning and environment configuration, see the [Development Guide](docs/DEVELOPMENT.md).

---

## Getting Started

To run Dovaryn locally, you need Java 21 and PostgreSQL 18.

The [Development Guide](docs/DEVELOPMENT.md) explains how to configure environment variables, create the databases, provision PostgreSQL roles, execute database migrations, select the Spring profile, start the application, and run the tests.

### Quick Start

#### 1. Clone the repository

```bash
git clone https://github.com/lcsalvess/dovaryn.git
cd dovaryn
```

#### 2. Create the databases and configure the environment

Create the empty `dovaryn_local` and `dovaryn_test` databases.

For a fresh local installation, provision the PostgreSQL roles and schemas by running [`scripts/db/bootstrap-roles.sql`](scripts/db/bootstrap-roles.sql) against `dovaryn_local` as an authorized PostgreSQL administrator.

> [!WARNING]
> **Existing databases:** do not use the fresh-install procedure above for a database that already contains the legacy application schema. Follow the ordered upgrade procedure in the [Operations Guide](docs/OPERATIONS.md#existing-database-upgrade).

Configure the following local environment variables:

| Variable               | Purpose                                                     |
| ---------------------- | ----------------------------------------------------------- |
| `DB_LOCAL_URL`         | Local database JDBC URL                                     |
| `DB_LOCAL_USERNAME`    | Runtime user; set to `dovaryn_api`                          |
| `DB_LOCAL_PASSWORD`    | Runtime user password                                       |
| `JWT_SECRET`           | Base64-encoded secret, at least 32 decoded bytes (256 bits) |
| `AUDIT_LOCAL_HMAC_KEY` | Base64-encoded secret, at least 32 decoded bytes (256 bits) |

The runtime credentials (`DB_LOCAL_USERNAME` and `DB_LOCAL_PASSWORD`) are used by the API. The API connects as `dovaryn_api`.

`AUDIT_LOCAL_HMAC_KEY` is an independent secret used for audit username pseudonymization and must not reuse `JWT_SECRET`.

The `dovaryn_migrator` role requires a separate password for database migrations. It is supplied to the Flyway Maven Plugin through `FLYWAY_PASSWORD`, not through the Spring Boot API configuration.

#### 3. Run the database migrations

Execute the migrations from the repository root before starting the API.

The Flyway Maven Plugin reads its connection settings from `FLYWAY_URL`, `FLYWAY_USER`, and `FLYWAY_PASSWORD`.

**Windows (PowerShell):**

```powershell
$env:FLYWAY_URL = $env:DB_LOCAL_URL
$env:FLYWAY_USER = "dovaryn_migrator"
# Set FLYWAY_PASSWORD through your local secret configuration.

.\mvnw.cmd flyway:info
.\mvnw.cmd flyway:validate
.\mvnw.cmd flyway:migrate
```

**Linux / macOS:**

```bash
export FLYWAY_URL="$DB_LOCAL_URL"
export FLYWAY_USER=dovaryn_migrator
# Set FLYWAY_PASSWORD through your local secret configuration.

./mvnw flyway:info
./mvnw flyway:validate
./mvnw flyway:migrate
```

The migration process must complete successfully before starting the application. The same procedure applies to production deployments, using the production database URL and migration password.

#### 4. Start the application

Start the application using the `local` profile.

**Windows (PowerShell):**

```powershell
$env:SPRING_PROFILES_ACTIVE = "local"
.\mvnw.cmd spring-boot:run
```

**Linux / macOS:**

```bash
export SPRING_PROFILES_ACTIVE=local
./mvnw spring-boot:run
```

The application uses `DB_LOCAL_USERNAME` and `DB_LOCAL_PASSWORD` to connect as `dovaryn_api`. It does not need the migration password or Flyway environment variables to start.

The API will be available at `http://localhost:8080`.

#### 5. Start the observability stack (optional)

Prometheus and Grafana run through Docker Compose and require local secret files and metrics scraping enabled in the API. Follow [Observability Stack](docs/DEVELOPMENT.md#observability-stack) in the Development Guide.

### API Documentation

When running with the `local` profile, Swagger UI is available at `http://localhost:8080/swagger-ui/index.html`.

For endpoint descriptions, request examples, authentication requirements, and pagination details, see the [API Reference](docs/API_REFERENCE.md).

### Running Tests

**Windows (PowerShell):**

```powershell
.\mvnw.cmd verify
```

**Linux / macOS:**

```bash
./mvnw verify
```

Tests run against PostgreSQL using the `test` profile. See the [Development Guide](docs/DEVELOPMENT.md#testing) for prerequisites and test coverage.

The `test` profile enables Spring Boot-managed Flyway migrations using the filesystem location `database/migration`. It also discovers the `afterConnect.sql` callback from that location to initialize the migration session timezone to `America/Sao_Paulo`.

The production runtime privilege callback in `database/callback` is intentionally excluded from the `test` profile. Test migrations use `dovaryn_tester`, which also owns the test schema and has the permissions required to manage integration-test fixtures.

For the complete database setup, environment variables, and specialized privilege tests, see the [Development Guide](docs/DEVELOPMENT.md#testing).

---

## Documentation

- [Architecture Documentation](docs/ARCHITECTURE.md)
- [API Reference](docs/API_REFERENCE.md)
- [Business Rules Documentation](docs/BUSINESS_RULES.md)
- [Database Documentation](docs/DATABASE.md)
- [Development Guide](docs/DEVELOPMENT.md)
- [Operations Guide](docs/OPERATIONS.md)
- [Security Documentation](docs/SECURITY.md)
