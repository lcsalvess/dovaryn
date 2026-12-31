# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- Durable job history in the new `operations` schema (V39), recording balance reconciliation executions and findings. Run `scripts/db/bootstrap-roles.sql` before migrating.
- Job history is retained for 14 days by default, keeping the last successful execution of each job.
- The last successful reconciliation gauges are restored from the job history at startup.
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
- Integration tests for the V36 identity constraints (`SystemMigrationIdentityTests`, including rejection of a password on `system_migration`), an extended legacy upgrade test covering V36, and a login test confirming that `system_migration` cannot authenticate and receives the generic invalid-credentials response.
- Prometheus metrics endpoint (`/actuator/prometheus`) with a dedicated scraping credential.
- Optional Docker Compose observability stack with Prometheus and Grafana, a provisioned dashboard, and alert rules.

### Changed

- `users.password` is now nullable at the database and entity level. Only `SYSTEM` users may have no password, and a missing stored hash is treated as an incorrect current password in the password change flow.
- Test cleanup removes only `HUMAN` users, preserving the technical `SYSTEM` user.
- **Breaking:** the application schema is now `core` (V37 renames `dovaryn_core`), and previous application versions cannot run against a migrated database.
- **Breaking:** the audit tables and trigger function moved from `core` to the `audit` schema (V38). Run `scripts/db/bootstrap-roles.sql` before migrating.
- **Breaking:** Flyway history now lives in a dedicated `flyway` schema, and Flyway no longer creates schemas automatically. Existing databases require manual steps before migrating (see `docs/OPERATIONS.md`).

### Security

- JWT-based authentication and role-based access control for `ADMIN`, `EMPLOYEE`, and `AUDITOR`.
- BCrypt password hashing and password complexity validation.
- JWT revocation after password changes, user deactivation, role changes, and logout.
- The JWT parser rejects compressed tokens, mitigating decompression-based denial of service.
- Login rate limiting with temporary blocking and `Retry-After` responses.
- HMAC-SHA-256 pseudonymization of attempted usernames in failed and blocked login audit events.
- Database privilege separation between application runtime and Flyway migration roles.
- Flyway metadata is isolated in the `flyway` schema, owned by `dovaryn_migrator` and inaccessible to `dovaryn_api` and `PUBLIC`.
- Privilege callback invariants: the callback now fails the migration if the `core` schema or its objects are not owned by `dovaryn_migrator`, if `next_employee_id()` or the administrative helper lose `SECURITY DEFINER` or their pinned `search_path`, or if `dovaryn_api` or `PUBLIC` gain `USAGE` or `CREATE` on `dovaryn_admin`.
- Runtime privileges are reset for every existing object in `core` (including access inherited from `PUBLIC`) before explicit grants are applied, and default privileges are revoked from `PUBLIC` as well as `dovaryn_api`.
- Hardened `system_migration` technical user (V36): passwordless `SYSTEM` identity with the reserved e-mail `system-migration@internal.invalid`, protected by database constraints that also require the exact canonical username. The identity and reserved-e-mail constraints are translated into `409 Conflict` responses by `DatabaseConstraint` and the data integrity handler, which now uses `Map.ofEntries`.
- A `BEFORE UPDATE OR DELETE` trigger protects the `system_migration` identity (id, username, e-mail, user type, employee ID, full name, role, and active flag), rejecting unauthorized changes even when multiple identity fields are modified in a single statement. It also prevents deletion of the technical user.
- Database-level credential policy by user type: `HUMAN` users require a password and `SYSTEM` users must not have one.
- The reserved `system_migration` e-mail cannot be assigned to any other user, regardless of case and surrounding spaces.
- Database-level protection of append-only audit records.
- Sanitized operational logs: sensitive transaction, client, account, and user data is redacted from log output, and logs carry actor IDs instead of personal identifiers.
- Exception logging restricted to sanitized metadata (exception type only) across the global exception handler, JWT authentication filter, access denied handler, rate limiting, audit trail, daily yield, and balance reconciliation, enforced by a Checkstyle rule and an architecture test.
- Prometheus scraping is disabled by default and isolated from JWT authentication and application users.

[Unreleased]: https://github.com/lcsalvess/dovaryn/compare/v1.0.0...HEAD
