# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- RESTful API for authentication, user management, client management, bank accounts, and financial transactions.
- User management with role assignment, filtering, pagination, deactivation, and reactivation.
- Client registration, lookup, listing, and partial updates, including address information.
- Checking and savings accounts with generated account numbers and check digits.
- Deposit, withdrawal, and account-to-account transfer operations.
- Transaction history, public transaction identifiers, and transfer traceability.
- Financial transaction idempotency using the `Idempotency-Key` header.
- Automatic compounded daily savings yield with recovery of missed processing days.
- Read-only account balance reconciliation that compares current account balances with the latest transaction `balance_after` snapshots and validates historical balance chains within a consistent PostgreSQL `REPEATABLE_READ` snapshot.
- Postal code lookup through ViaCEP with BrasilAPI as a fallback provider.
- Append-only audit trail for business operations, authentication events, and relevant HTTP requests.
- Snapshot-based pagination for consistent audit queries.
- Application health monitoring, metrics, and request correlation IDs.
- Interactive API documentation through Swagger UI in the `local` profile.
- Versioned database schema management using Flyway migrations.
- Automated unit and integration tests using PostgreSQL.
- Micrometer metrics for balance reconciliation: run duration, run outcome, reported discrepancies by type, and gauges for the last successful run timestamp and affected accounts.
- Architecture tests (ArchUnit) enforcing package cycle prevention, entity boundaries, and service dependency boundaries.
- Semantic pull request title validation in CI.

### Security

- JWT-based authentication and role-based access control for `ADMIN`, `EMPLOYEE`, and `AUDITOR`.
- BCrypt password hashing and password complexity validation.
- JWT revocation after password changes, user deactivation, role changes, and logout.
- Login rate limiting with temporary blocking and `Retry-After` responses.
- HMAC-SHA-256 pseudonymization of attempted usernames in failed and blocked login audit events.
- Database privilege separation between application runtime and Flyway migration roles.
- Database-level protection of append-only audit records.
- Sanitized operational logs: sensitive transaction, client, account, and user data is redacted from log output, and logs carry actor IDs instead of personal identifiers.
- Exception logging restricted to sanitized metadata (exception type only) across the global exception handler, JWT authentication filter, access denied handler, rate limiting, audit trail, daily yield, and balance reconciliation, enforced by a Checkstyle rule and an architecture test.

[Unreleased]: https://github.com/lcsalvess/dovaryn/compare/v1.0.0...HEAD
