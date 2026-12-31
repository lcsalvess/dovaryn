# Operations

## Error Handling

Errors are handled by a single global exception handler (`GlobalExceptionHandler`), and business rule violations extend a common `BusinessException`. All error messages are centralized in `ApiErrorMessages`.

Application errors return a consistent structure:

```json
{
  "status": 400,
  "message": "O valor informado é maior do que o saldo.",
  "timestamp": "2026-12-17T15:04:05Z"
}
```

Validation errors also include the invalid fields. The same structure is used for request bodies, path parameters, and query parameters:

```json
{
  "status": 400,
  "message": "Erro de validação.",
  "timestamp": "2026-12-17T15:04:05Z",
  "errors": {
    "postalCode": "O CEP deve conter exatamente 8 dígitos."
  }
}
```

| Scenario                                                                                                                                | Status                      |
| --------------------------------------------------------------------------------------------------------------------------------------- | --------------------------- |
| Business rule violation                                                                                                                 | Defined by each exception   |
| Bean Validation failure, invalid parameters, malformed body, or wrong JSON type                                                         | `400 Bad Request`           |
| Invalid credentials, invalid or revoked token, or deactivated user                                                                      | `401 Unauthorized`          |
| Access denied because the role is not allowed for the endpoint                                                                          | `403 Forbidden`             |
| Duplicate CPF, email, or username, including concurrent requests, or state conflicts such as deactivating the last active administrator | `409 Conflict`              |
| Login rate limit reached, with a `Retry-After` header                                                                                   | `429 Too Many Requests`     |
| Unexpected error                                                                                                                        | `500 Internal Server Error` |
| Address provider or database unavailable, row-lock wait timeout, or authentication infrastructure unavailable                           | `503 Service Unavailable`   |

Database integrity violations are translated by constraint name through the `DatabaseConstraint` enum. A duplicate client CPF or email, a duplicate username or user email, a second active account of the same type, a balance above the limit, a reserved username or e-mail, or an attempt to activate the `system_migration` user returns `409 Conflict` with a message identifying the problem. Other integrity violations return `500 Internal Server Error` with a generic message.

Only the SQLState and constraint name are logged for database integrity violations, never the exception detail, because database details may contain row values. The constraint is identified by the name reported by the database, not by the exception message.

---

## Logging

Operations are logged through Spring application events:

- Services publish events after creating or changing data: client `CREATED`/`UPDATED`, account `CREATED`/`CANCELLED`, user `CREATED`/`DEACTIVATED`/`REACTIVATED`/`PASSWORD_CHANGED`/`ROLE_CHANGED`, and transactions (deposit, withdrawal, transfer, and yield, with `SYSTEM` as the actor for yield).
- Listeners use `@TransactionalEventListener` in the `AFTER_COMMIT` phase, so an operation is logged as successful only after its database transaction commits.
- The daily yield job logs the start and end of each run, including a summary of the results (`attempted`, `applied`, `alreadyProcessed`, `notEligible`, `noYield`, `balanceLimitReached`, `unknown`, `skippedAccounts`, `failed`, and `retries`) and a status of `completed`, `completed with failures`, or `aborted`.
- The balance reconciliation job logs an `INFO` message when it finds no discrepancies. Otherwise, it logs one `ERROR` per affected account (account ID and first chain break transaction ID, never balances or account numbers) and an `ERROR` summary with the number of affected accounts. An unexpected failure is logged at `ERROR`.
- The rate limiter logs each rejection with its operation, scope, and subject (the client IP for login rejections by IP, or `user:<id>` for password changes), never the username (see [Login Rate Limiting](SECURITY.md#login-rate-limiting) and [Password Change Rate Limiting](SECURITY.md#password-change-rate-limiting)).
- Audit trail writes for security and HTTP events are best-effort. A failed write is logged at `ERROR` with the event type and outcome, and counted in `audit.detached.write.failures`. While the 5-second pause after a database availability failure is active, skipped events are counted and logged at `DEBUG` only (see [Audit of Security Events](SECURITY.md#audit-of-security-events)).
- The audit query snapshot cleanup logs successful executions at `INFO` when snapshots are deleted, including the number of deleted snapshots and the cleanup timestamp. Executions with no deletions are logged at `DEBUG`. Metric publication failures are logged at `WARN` with the exception type only and do not affect the cleanup outcome.
- The transaction idempotency cleanup logs successful executions at `INFO`, including the number of deleted records and the retention period. Startup recovery logs unexpected failures at `ERROR` with the exception type only. Metric publication failures are logged at `WARN` with the exception type only and do not affect the cleanup outcome.
- The global exception handler logs business errors, authentication and authorization failures, data integrity violations, address provider failures, and unexpected errors.
- The application log level is controlled by `logging.level.com.lcsalvess.dovaryn` (`INFO` by default). SQL logging is disabled.

### Correlation ID

- Every request has a correlation ID, read from the `X-Correlation-ID` header.
- The header value is reused only when it is a canonical UUID and is normalized to lowercase. A missing, blank, or invalid value is replaced by a new random UUID.
- The ID is returned in the `X-Correlation-ID` response header, stored in the logging MDC as `correlationId`, included in log lines, and removed when the request ends.

---

## Administrator Bootstrap and Recovery

At least one active `ADMIN` account is required for administrator-managed operations. Startup may continue without an active administrator only when no `ADMIN` account exists and bootstrap is optional. The startup behavior is determined by the administrator bootstrap configuration described in the [Development Guide](DEVELOPMENT.md#initial-administrator-bootstrap).

During startup, `AdminBootstrapRunner` checks for an active administrator:

- If an active administrator exists, bootstrap is skipped.
- If administrator accounts exist but none are active, startup fails. The application does not automatically create another administrator.
- If no administrator account exists, bootstrap follows the configuration described in the [Development Guide](DEVELOPMENT.md#initial-administrator-bootstrap).

### Recovering Access When All Administrators Are Inactive

The regular user reactivation endpoint (`PATCH /api/v1/users/{employeeId}/reactivate`) requires an authenticated `ADMIN` account. It cannot be used when all administrators are inactive.

In this situation, administrator access must be restored through a controlled database recovery procedure:

1. Stop all application instances to prevent concurrent application operations.
2. Create a database backup before making changes.
3. Identify an existing, trusted human administrator using the `employee_id`, full name, and username. Do not create another administrator or reactivate an account without verifying its ownership.
4. Connect to PostgreSQL using an authorized administrative database account, not the application's runtime credentials (`dovaryn_api`).
5. Reactivate only the selected account after confirming that it belongs to a human user with the `ADMIN` role and is currently inactive. Update `core.users`, setting its `active` status and `updated_at`, and increment `token_version` to invalidate previously issued tokens.
6. Insert a corresponding `USER_REACTIVATED` event into the append-only `audit.audit_events` table in the same database transaction. Use `OPERATIONAL_RECOVERY` as the reason and identify the affected user through the internal database ID. Set the actor type to `ANONYMOUS`, with `actor_user_id` and `actor_username` set to `NULL`, because the operation did not originate from an authenticated application user.
7. Verify that exactly one user was updated and that the audit event was inserted successfully. Commit the transaction only after these checks succeed; otherwise, roll it back.
8. Record the database operator, recovery reason, affected employee ID, and change reference in the operational change log.
9. Restart the application and verify that startup succeeds, readiness is healthy, and the restored administrator can authenticate.

This procedure restores an existing administrator account; it does not reset its password or create a new administrator. Password recovery, when necessary, must follow a separate authorized procedure.

After recovery, normal user management should be performed through the application API.

---

## Database Operations

### Database Layout and Roles

The application uses PostgreSQL with a dedicated application schema and separate database roles for runtime operations and schema migrations.

| Schema          | Purpose                                                                                    | Access                                                                                                           |
|-----------------|--------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------|
| `core`          | Application tables, sequences, and functions                                               | Owned and managed by `dovaryn_migrator`; accessed by `dovaryn_api` through explicitly granted runtime privileges |
| `audit`         | Audit trail and query snapshot tables, sequence, and trigger function                      | Owned and managed by `dovaryn_migrator`; accessed by `dovaryn_api` through explicitly granted runtime privileges |
| `operations`    | History of internal job executions and reconciliation findings                             | Owned and managed by `dovaryn_migrator`; accessed by `dovaryn_api` through explicitly granted runtime privileges |
| `flyway`        | Flyway migration history (`flyway_schema_history`)                                         | Owned by `dovaryn_migrator`; no access for `dovaryn_api` or `PUBLIC`                                             |
| `public`        | Retained for compatibility with historical migrations V1–V34                               | Not used for new application objects; runtime and public roles must not have `CREATE` privileges                 |
| `dovaryn_admin` | Restricted administrative helper functions used during database provisioning and migration | Not accessible to the runtime role; only the required migration access is granted                                |

The database roles have separate responsibilities:

| Role               | Responsibility                                                                                                                 |
| ------------------ | ------------------------------------------------------------------------------------------------------------------------------ |
| `dovaryn_api`      | Runtime database access. Receives only the table, column, sequence, and function privileges required by the application.       |
| `dovaryn_migrator` | Executes Flyway migrations and owns application objects and Flyway history. It is not used by application runtime connections. |
| `dovaryn_tester`   | Isolated test database access. Owns the test database and test schemas and is used by the test profile.                        |

The runtime role must never own application objects or receive schema creation privileges. The migration role must not be used as the application's datasource credential.

The `public` schema remains in the database to preserve compatibility with the historical migration sequence. Migration V35 moves the application objects into `dovaryn_core`, and V37 renames that schema to `core`. V38 then moves the audit objects from `core` into `audit`. After V38 succeeds, the migration callback uses the restricted administrative helper to revoke the migration role's temporary `CREATE` privilege on `public`.

The `afterMigrate` callback first validates ownership of the `core`, `audit`, and `operations` objects and the security configuration of the `SECURITY DEFINER` functions, and fails the migration if any invariant does not hold. In particular, it verifies that `operations.delete_expired_job_executions(BIGINT)` is owned by `dovaryn_migrator`, is `SECURITY DEFINER`, and has the pinned `search_path` `pg_catalog, pg_temp`. It then resets and reapplies explicit runtime grants and removes default privileges that could expose newly created functions to `PUBLIC` or the runtime role. The callback explicitly grants `EXECUTE` on `core.trim_java(TEXT)` and `operations.delete_expired_job_executions(BIGINT)` to `dovaryn_api`, while keeping execution revoked from `PUBLIC`. The first function is required for the runtime database constraints that enforce reserved-identity normalization; the second is the only runtime entry point for controlled job-history retention. Trigger functions, including `protect_system_migration_identity()`, are not directly executable by the runtime role; only functions required by application operations receive the corresponding execution privilege.

The regular test profile does not execute the production/local privilege callback. Test database permissions are managed independently through `dovaryn_tester`; the dedicated least-privilege tests load the callback explicitly.

See [Database](DATABASE.md) for the schema design, migration history, privilege model, and detailed database configuration.

### Independent Migration Execution

Database migrations are executed independently of the Spring Boot API through the Flyway Maven Plugin configured in `pom.xml`.

The plugin:

- Loads versioned migrations from `filesystem:database/migration`.
- Loads SQL callbacks from `filesystem:database/migration` and `filesystem:database/callback`.
- Uses `flyway` as the default schema and manages only `flyway`, without creating schemas.
- Disables the `clean` operation.
- Receives its database connection settings through `FLYWAY_URL`, `FLYWAY_USER`, and `FLYWAY_PASSWORD`.

The `dovaryn_migrator` PostgreSQL role is used for migration operations. Its credentials are supplied directly through `FLYWAY_USER` and `FLYWAY_PASSWORD`; the Spring Boot application does not load or require these credentials.

The `local` and `prod` application profiles configure only the `dovaryn_api` datasource. Flyway is not started automatically when the API starts.

The normal `test` profile is intentionally different: it retains Spring Boot-managed Flyway using the `dovaryn_tester` credentials. The production privilege callback in `database/callback` is not registered in that profile; the dedicated least-privilege tests load it explicitly.

The migration files are maintained outside the application resources. The migration execution environment must have access to the project `pom.xml` and the `database/` directory. Do not expect the executable API JAR to contain the migration SQL files or to execute migrations itself.

### Backups and Restore Verification

Create a database backup before database migrations, role or ownership changes, and other operations that may affect persistent data.

Use PostgreSQL's custom archive format so the backup can be inspected and restored with `pg_restore`.

Example PowerShell commands:

```powershell
$Database = "dovaryn_local"
$BackupDirectory = ".\backups"
$BackupFile = Join-Path $BackupDirectory (
    "$Database-$(Get-Date -Format 'yyyyMMdd-HHmmss').dump"
)

New-Item -ItemType Directory -Force -Path $BackupDirectory | Out-Null

pg_dump --format=custom --file="$BackupFile" --dbname="$Database"

if ($LASTEXITCODE -ne 0) {
    throw "Database backup failed."
}

pg_restore --list "$BackupFile" | Out-Null

if ($LASTEXITCODE -ne 0) {
    throw "The generated backup archive could not be inspected."
}
```

The commands use the PostgreSQL connection settings available in the environment. Use an authorized database account with the permissions required to back up the database.

PostgreSQL roles are cluster-level objects and are not included in an ordinary `pg_dump` database archive. When the recovery plan requires preserving role definitions, back them up separately using `pg_dumpall --globals-only`. Protect that file as sensitive operational material because it may contain password hashes and other role configuration.

A successful `pg_dump` or `pg_restore --list` command does not prove that a backup can be restored correctly. Periodically restore backups into an isolated database and verify the schema, migration history, ownership, privileges, and application data.

> [!WARNING]
> Do not use the production database as a restore test target.

Before restoring a database, ensure that the required PostgreSQL roles exist. Preserve the intended object ownership and grants; do not use `--no-owner` as a shortcut when the restored database must retain the Dovaryn ownership model.

### Existing Database Upgrade

Upgrading an existing database from the legacy `public` schema layout to the dedicated `core` schema requires a controlled sequence.

> [!WARNING]
> Do not skip or reorder the preparation scripts.

**Before starting:**

- Schedule a maintenance window.
- Stop all application instances and scheduled application workloads that could modify the database.
- Confirm that the existing database has a successful Flyway migration history from V19 through V34. For databases at V35 or later, see [Databases Already at V35 or Later](#databases-already-at-v35-or-later).
- Create a database backup and verify that it can be inspected and restored.
- Confirm that the database administrator performing the upgrade has the authority required to create and alter roles, schemas, privileges, and object ownership.

Run the following scripts against the target application database, using an authorized PostgreSQL administrative account:

1. `scripts/db/bootstrap-roles.sql`
2. `scripts/db/transfer-existing-ownership.sql`
3. `scripts/db/prepare-existing-schema.sql`

Example PowerShell commands:

```powershell
$Database = "dovaryn_local"

psql -X -v ON_ERROR_STOP=1 -d $Database `
    -f scripts/db/bootstrap-roles.sql

if ($LASTEXITCODE -ne 0) {
    throw "Database role and schema bootstrap failed."
}

psql -X -v ON_ERROR_STOP=1 -d $Database `
    -f scripts/db/transfer-existing-ownership.sql

if ($LASTEXITCODE -ne 0) {
    throw "Existing database ownership transfer failed."
}

psql -X -v ON_ERROR_STOP=1 -d $Database `
    -f scripts/db/prepare-existing-schema.sql

if ($LASTEXITCODE -ne 0) {
    throw "Existing database schema preparation failed."
}
```

The scripts perform different operations:

- `bootstrap-roles.sql` provisions or updates the dedicated roles and schemas. It also establishes the temporary migration privileges required to complete the transition.
- `transfer-existing-ownership.sql` transfers ownership of the legacy application objects and Flyway history to `dovaryn_migrator`. It does not copy or modify application data.
- `prepare-existing-schema.sql` moves the existing Flyway history table into the dedicated `flyway` schema.

After all three scripts complete successfully, execute the migration sequence using the Flyway Maven Plugin from the release workspace containing the corresponding `pom.xml` and `database/` directory.

Configure the plugin to connect to the target database using the migration role:

**Windows (PowerShell):**

```powershell
$env:FLYWAY_URL = $env:DB_LOCAL_URL
$env:FLYWAY_USER = "dovaryn_migrator"
# Provide FLYWAY_PASSWORD through the local secret configuration.

.\mvnw.cmd flyway:info
.\mvnw.cmd flyway:validate
.\mvnw.cmd flyway:migrate
```

**Linux / macOS:**

```bash
export FLYWAY_URL="$DB_LOCAL_URL"
export FLYWAY_USER=dovaryn_migrator
# Provide FLYWAY_PASSWORD through the local secret configuration.

./mvnw flyway:info
./mvnw flyway:validate
./mvnw flyway:migrate
```

For production, set `FLYWAY_URL` to the production JDBC URL and supply the production migration password through the deployment secret configuration. Keep migration credentials separate from the API runtime credentials.

Flyway applies V35, which moves the application objects into `dovaryn_core`, followed by subsequent pending migrations, including V36, which hardens the `system_migration` identity and enforces the credential policy by user type, V37, which renames `dovaryn_core` to `core`, V38, which moves the audit objects into `audit`, and V39, which creates the operations job-history tables and database-enforced retention controls. During the migration operation, the configured `afterMigrate` callback applies the runtime privileges and removes the temporary `CREATE` privilege on `public`.

Do not start the new API version until the migration command and callback have completed successfully and the post-migration checks have passed.

When starting the API, use only the runtime database credentials for `dovaryn_api`. Migration credentials are not required by the application process.

Do not manually move application tables, sequences, functions, or Flyway history as a substitute for these scripts.

> [!WARNING]
> These upgrade scripts are for existing application databases. They must not be run against `dovaryn_test` or `dovaryn_privilege_test`.

### Upgrading to V37

V37 renames `dovaryn_core` to `core`, so previous application versions cannot run against the migrated database. For any existing database:

1. Stop all application instances and Flyway processes.
2. Create a backup and verify that it can be restored.
3. As a PostgreSQL superuser, run `scripts/db/bootstrap-roles.sql`, which installs `dovaryn_admin.rename_core_schema()`. Then, if the database requires other preparation scripts, run them as described in their sections.
4. Run `flyway:migrate` as `dovaryn_migrator`.
5. As a PostgreSQL superuser, run `scripts/db/bootstrap-roles.sql` again to remove `dovaryn_admin.rename_core_schema()`.
6. Start the new application version after the post-migration checks pass.

### Upgrading to V38

V38 moves the audit objects from `core` to `audit`, so previous application versions cannot run against the migrated database. For any existing database:

1. Stop all application instances and Flyway processes.
2. Create a backup and verify that it can be restored.
3. As a PostgreSQL superuser, run `scripts/db/bootstrap-roles.sql`, which provisions the `audit` schema.
4. Run `flyway:migrate` as `dovaryn_migrator`.
5. Start the new application version after the post-migration checks pass.

### Upgrading to V39

V39 creates the `operations` schema tables, the database-side execution-state and retention triggers, and the controlled job-history cleanup function. The new application version requires these objects, and the privilege callback requires V39.

1. Stop all application instances and Flyway processes.
2. Create a backup and verify that it can be restored.
3. As a PostgreSQL superuser, run `scripts/db/bootstrap-roles.sql`, which provisions the `operations` schema.
4. Run `flyway:migrate` as `dovaryn_migrator`.
5. Start the new application version.

### Databases Already at V35 or Later

Databases that still keep their Flyway history in `dovaryn_core` must relocate it before the next migration. Stop all application instances and Flyway processes, create and verify a backup, and then run the following as a PostgreSQL superuser:

```powershell
$Database = "dovaryn_local"

psql -X -v ON_ERROR_STOP=1 -d $Database `
    -f scripts/db/bootstrap-roles.sql

if ($LASTEXITCODE -ne 0) {
    throw "Database role and schema bootstrap failed."
}

psql -X -v ON_ERROR_STOP=1 -d $Database `
    -f scripts/db/move-flyway-history-to-metadata-schema.sql

if ($LASTEXITCODE -ne 0) {
    throw "Flyway history relocation failed."
}
```

Then run `flyway:info`, `flyway:validate`, and `flyway:migrate` as `dovaryn_migrator`.

### Fresh Database Provisioning

A fresh database does not require the existing database ownership-transfer or history-preparation scripts.

The provisioning sequence is:

1. Create the empty application database.
2. Execute `scripts/db/bootstrap-roles.sql` using an authorized PostgreSQL administrative account.
3. Set passwords separately for `dovaryn_api` and `dovaryn_migrator`.
4. Configure the runtime datasource variables and the Flyway migration connection variables.
5. Execute `flyway:info` and `flyway:validate` using the Flyway Maven Plugin.
6. Execute `flyway:migrate` using `dovaryn_migrator`.
7. Execute `scripts/db/bootstrap-roles.sql` again, using the same administrative account, to remove `dovaryn_admin.rename_core_schema()`.
8. Verify that the migration history and privilege callback completed successfully.
9. Start the API using the `local` or `prod` profile and the `dovaryn_api` runtime credentials.

> [!WARNING]
> Do not execute `transfer-existing-ownership.sql` or `prepare-existing-schema.sql` for a fresh database.

The Flyway commands must run from the repository or release workspace containing the `pom.xml` and `database/` directory.

For local provisioning, configure the migration connection as follows:

**Windows (PowerShell):**

```powershell
$env:FLYWAY_URL = $env:DB_LOCAL_URL
$env:FLYWAY_USER = "dovaryn_migrator"
# Provide FLYWAY_PASSWORD through the local secret configuration.

.\mvnw.cmd flyway:info
.\mvnw.cmd flyway:validate
.\mvnw.cmd flyway:migrate
```

After successful migration and privilege verification, start the API:

```powershell
$env:SPRING_PROFILES_ACTIVE = "local"
.\mvnw.cmd spring-boot:run
```

The API connects as `dovaryn_api`. It does not need the migration password or Flyway environment variables.

Detailed database creation, role configuration, and environment variable instructions are available in the [Development Guide](DEVELOPMENT.md).

### Post-Migration Verification

After a database upgrade or fresh provisioning, verify the migration history and effective privileges before returning the application to normal operation.

Confirm that Flyway records V35 through V39 as successful:

```sql
SELECT
    installed_rank,
    version,
    description,
    success
FROM flyway.flyway_schema_history
ORDER BY installed_rank DESC
LIMIT 5;
```

Verify that the runtime role cannot access the Flyway schema or create objects in the application or legacy schema, and that the migration role no longer has temporary `CREATE` access to `public`:

```sql
SELECT
    has_schema_privilege('dovaryn_api', 'flyway', 'USAGE') AS api_can_use_flyway,
    has_schema_privilege('dovaryn_api', 'flyway', 'CREATE') AS api_can_create_in_flyway,
    has_schema_privilege('dovaryn_api', 'core', 'CREATE') AS api_can_create_in_core,
    has_schema_privilege('dovaryn_api', 'audit', 'CREATE') AS api_can_create_in_audit,
    has_schema_privilege('dovaryn_api', 'operations', 'CREATE') AS api_can_create_in_operations,
    has_schema_privilege('dovaryn_api', 'public', 'CREATE') AS api_can_create_in_public,
    has_schema_privilege('dovaryn_migrator', 'public', 'CREATE') AS migrator_can_create_in_public;
```

All seven results must be `false` after V39 and its privilege callback have completed successfully.

Verify that the runtime role cannot directly delete job history or modify its database-assigned completion timestamp:

```sql
SELECT
    has_table_privilege(
        'dovaryn_api',
        'operations.job_executions',
        'DELETE'
    ) AS api_can_delete_job_executions,
    has_table_privilege(
        'dovaryn_api',
        'operations.job_executions',
        'TRUNCATE'
    ) AS api_can_truncate_job_executions,
    has_column_privilege(
        'dovaryn_api',
        'operations.job_executions',
        'finished_at',
        'INSERT'
    ) AS api_can_insert_finished_at,
    has_column_privilege(
        'dovaryn_api',
        'operations.job_executions',
        'finished_at',
        'UPDATE'
    ) AS api_can_update_finished_at;
```

All four results must be `false`. The runtime role may execute the controlled cleanup function, but it cannot bypass the database retention policy with direct deletion or truncation, or by inserting or changing `finished_at`.

After rerunning `bootstrap-roles.sql`, verify as the PostgreSQL administrator that the temporary rename helper was removed:

```sql
SELECT to_regprocedure('dovaryn_admin.rename_core_schema()') IS NULL AS helper_removed;
```

The result must be `true`.

Verify the intended runtime function privileges:

```sql
SELECT
    has_function_privilege(
        'dovaryn_api',
        'core.next_employee_id()',
        'EXECUTE'
    ) AS api_can_execute_next_employee_id,
    has_function_privilege(
        'dovaryn_api',
        'core.trim_java(text)',
        'EXECUTE'
    ) AS api_can_execute_trim_java,
    has_function_privilege(
        'dovaryn_api',
        'operations.delete_expired_job_executions(bigint)',
        'EXECUTE'
    ) AS api_can_execute_job_history_cleanup,
    has_function_privilege(
        'dovaryn_api',
        'audit.audit_events_reject_change()',
        'EXECUTE'
    ) AS api_can_execute_audit_trigger,
    has_function_privilege(
        'dovaryn_api',
        'core.protect_system_migration_identity()',
        'EXECUTE'
    ) AS api_can_execute_identity_trigger;
```

The runtime role must be able to execute `next_employee_id()`, `trim_java(TEXT)`, and `delete_expired_job_executions(BIGINT)` when required by application operations, but must not have direct execution privileges on the audit or identity trigger functions.

Verify that `PUBLIC` cannot execute the normalization function:

```sql
SELECT EXISTS (
    SELECT 1
    FROM pg_proc AS p
             JOIN pg_namespace AS n
                  ON n.oid = p.pronamespace
             CROSS JOIN LATERAL aclexplode(
            COALESCE(p.proacl, acldefault('f', p.proowner))
                                ) AS privilege
    WHERE n.nspname = 'core'
      AND p.proname = 'trim_java'
      AND pg_get_function_identity_arguments(p.oid) = 'text'
      AND privilege.grantee = 0
      AND privilege.privilege_type = 'EXECUTE'
) AS public_can_execute_trim_java;
```

The result must be `false`. The callback explicitly grants `EXECUTE` to `dovaryn_api` while keeping it revoked from `PUBLIC`.

Verify that `PUBLIC` cannot execute the job-history cleanup function:

```sql
SELECT EXISTS (
    SELECT 1
    FROM pg_proc AS p
             JOIN pg_namespace AS n
                  ON n.oid = p.pronamespace
             CROSS JOIN LATERAL aclexplode(
            COALESCE(p.proacl, acldefault('f', p.proowner))
                                ) AS privilege
    WHERE n.nspname = 'operations'
      AND p.proname = 'delete_expired_job_executions'
      AND pg_get_function_identity_arguments(p.oid) = 'bigint'
      AND privilege.grantee = 0
      AND privilege.privilege_type = 'EXECUTE'
) AS public_can_execute_job_history_cleanup;
```

The result must be `false`. The function must be owned by `dovaryn_migrator`, have `SECURITY DEFINER` enabled, and use the pinned `search_path` `pg_catalog, pg_temp`. It enforces the 14-day minimum retention and preserves the latest successful execution for each job.

Verify that the technical `system_migration` identity was hardened by V36:

```sql
SELECT
    username,
    email,
    user_type,
    role,
    active,
    password IS NULL AS has_no_password
FROM core.users
WHERE LOWER(core.trim_java(username)) = 'system_migration';
```

The query must return exactly one row: username `system_migration`, e-mail `system-migration@internal.invalid`, type `SYSTEM`, role `EMPLOYEE`, `active` false, and no password. The constraints `ck_users_password_by_type`, `ck_users_system_migration_identity`, `ck_users_reserved_system_migration_email`, `ck_users_system_migration_inactive`, and `ck_users_username_not_system` must exist and be validated. The trigger `trg_users_guard_system_migration_identity` must exist, be enabled, and reference `core.protect_system_migration_identity()`.

Also verify that:

- Application tables, sequences, and functions are located in `core`, except the audit objects, which are located in `audit`, and the job history, which is located in `operations`.
- Flyway history is located only in `flyway.flyway_schema_history`.
- The migration role owns the application objects.
- The runtime role has only its intended application privileges.
- The runtime role and `PUBLIC` cannot use or create objects in the restricted administrative schema.
- Application startup, readiness, authentication, and representative database operations succeed.

Do not return the application to normal operation until the migration state and effective database privileges have been verified.

### Failed or Interrupted Database Upgrade

If an upgrade fails:

1. Keep application instances stopped.
2. Record the error and determine which upgrade step failed.
3. Inspect the Flyway history and actual database schema before taking further action.
4. Do not manually edit Flyway history or move database objects to force the expected version.
5. Do not restart the entire upgrade sequence without checking which scripts and migrations have already completed.
6. Use the verified pre-upgrade backup as the recovery point when a consistent rollback is required.

Migrations V35, V36, and V37 change object schemas, schema names, and the credential model of the technical user, so reverting only the application binary is not a complete database rollback strategy. Any restoration must account for both the database state and the application version being deployed.

If the migration command fails, do not start the API. Determine whether the failure occurred in a versioned migration or in a callback, and inspect both the Flyway history and actual database state before attempting recovery.

If the versioned migration completed but the privilege callback failed, do not assume that runtime permissions are correct. Keep the application out of normal operation until the database state and callback results have been reviewed and the intended privileges have been restored through a controlled migration procedure.

> [!WARNING]
> Do not manually modify the Flyway history table to mark a failed migration as successful or to bypass a callback failure.

---

## Observability

### Actuator and Probes

- Spring Boot Actuator exposes `health`, `info`, `metrics`, and `prometheus`. The `health` and `info` endpoints require an `EMPLOYEE` or `ADMIN` token, while `metrics` requires `ADMIN`. Health details are shown only to authorized users.
- `/actuator/prometheus` accepts only the dedicated scraping credential and only when scraping is enabled. See [Prometheus Metrics Scraping](SECURITY.md#prometheus-metrics-scraping).
- The liveness (`/actuator/health/liveness`) and readiness (`/actuator/health/readiness`) probes are explicitly enabled and publicly accessible, allowing infrastructure health checks without authentication. They never expose health details. Other `/actuator/health/**` paths remain denied.
- Readiness becomes `ACCEPTING_TRAFFIC` only after the startup listeners return. Daily yield recovery and transaction idempotency cleanup submit their work to the dedicated `startupRecoveryExecutor`, so neither task blocks application readiness. The executor runs these tasks on a single background thread.

### Scheduled Jobs

- **Transaction idempotency cleanup:** runs daily at 03:30 in the `America/Sao_Paulo` time zone and once after application startup. The startup execution recovers cleanup missed while the application was offline. The job removes records older than the configured retention period (`core.transaction.idempotency.retention-days`, 7 days by default) and logs the number of deleted records and the retention period. Custom Micrometer metrics track execution counts, deleted records, and execution duration, distinguishing scheduled executions from startup recovery and successful executions from failed ones.
- **Audit query snapshot cleanup:** runs every 5 minutes by default in the `America/Sao_Paulo` time zone and can be configured through `core.audit.snapshot.cleanup-cron`. The scheduled job delegates execution to the cleanup service, which invokes the transactional deletion operation. Expired snapshots are deleted in a database transaction, and dependent snapshot items are removed through the `ON DELETE CASCADE` foreign key. Custom Micrometer metrics track execution outcomes, the cumulative number of deleted snapshots, and execution duration.
- **Balance reconciliation:** runs on the schedule defined by `core.balance.reconciliation.cron`, in the application time zone. It compares each account balance with its latest `balance_after` value and checks the historical transaction balance chain for breaks. The job only reports inconsistencies and never corrects balances. An unexpected failure is logged and does not propagate beyond the scheduled task.
- **Job history:** balance reconciliation records each execution in `operations.job_executions` and its discrepancies in `operations.reconciliation_findings`. Recording is best-effort and never stops the job. An execution still `RUNNING` when the application starts is marked `ABANDONED`, which assumes a single application instance. When an execution leaves `RUNNING`, PostgreSQL assigns `finished_at` using its database clock, and the row cannot subsequently be updated. A daily job (03:45, also run at startup) removes executions older than `core.operations.history.retention` (14 days by default, with a database-enforced minimum of 14 days), together with their findings, and always keeps the most recent successful execution of each job. The application invokes `operations.delete_expired_job_executions(BIGINT)` for cleanup: `dovaryn_api` cannot delete job history directly, and the `SECURITY DEFINER` function enforces the retention floor and preserves the latest successful execution. A database trigger also rejects direct deletion of executions that have not passed the 14-day retention floor. A row whose completion could not be written also stays `RUNNING` until then, so `ABANDONED` means that no completion was recorded, not necessarily that the job was interrupted.

### Custom Micrometer Timers

| Timer                             | Description                                                                                                                                                                                                               |
| --------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `address.lookup`                  | Total time of an address lookup                                                                                                                                                                                           |
| `address.provider.lookup`         | Time of each provider query, tagged by `provider`                                                                                                                                                                         |
| `balance.reconciliation.duration` | Execution time of a balance reconciliation run, including failed runs                                                                                                                                                     |
| `client.persistence.create`       | Client creation inside the transaction, excluding the commit                                                                                                                                                              |
| `client.persistence.update`       | Client update inside the transaction, excluding the commit                                                                                                                                                                |
| `yield.processing.duration`       | Execution time of each daily yield processing run, tagged by `outcome` (`completed`, `completed_with_failures`, or `aborted`). Includes runs with no pending processing periods.                                          |
| `idempotency.cleanup.duration`    | Execution time of each transaction idempotency cleanup run, tagged by `trigger` (`scheduled` or `startup`) and `outcome` (`success` or `failure`). Measures the repository deletion operation, including failed attempts. |
| `audit.snapshot.cleanup.duration` | Execution time of each audit query snapshot cleanup run, tagged by `outcome` (`success` or `failure`). Includes the cleanup transaction and commit, but excludes metric publication.                                      |

### Custom Micrometer Counters

| Counter                                       | Description                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
|-----------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `security.rate_limit.rejected`                | Requests rejected by the security rate limiter, tagged by `operation` (`login` or `password_change`) and `scope` (`client_ip`, `username_ip`, `username`, or `user_id`)                                                                                                                                                                                                                                                                                                                      |
| `audit.detached.write.failures`               | Security and HTTP audit events that could not be written, including events skipped during the 5-second pause after a database failure. A sustained rise means the audit store is unavailable.                                                                                                                                                                                                                                                                                                |
| `audit.detached.deduplicated`                 | Security and HTTP audit events skipped as repeats of the same event within the one-minute window. A sudden rise indicates repeated blocked or failing requests.                                                                                                                                                                                                                                                                                                                              |
| `balance.reconciliation.runs`                 | Balance reconciliation executions, tagged by `outcome` (`success` or `failure`). A failure means the run could not complete, not that discrepancies were found.                                                                                                                                                                                                                                                                                                                              |
| `balance.reconciliation.discrepancies`        | Discrepancies reported by balance reconciliation, tagged by `type` (`balance_mismatch` or `transaction_chain_break`). The value accumulates on every successful run, so an account that stays inconsistent is counted again on the next run, and an account with both types is counted once in each. It measures findings reported over time, not distinct accounts; use the affected accounts gauge for the current number. Alert on its increase over a window, not on its absolute value. |
| `yield.processing.runs`                       | Daily yield processing executions, tagged by `outcome` (`completed`, `completed_with_failures`, or `aborted`). Executions with no pending processing periods are also counted.                                                                                                                                                                                                                                                                                                               |
| `yield.processing.periods`                    | Daily yield processing periods grouped by `result` (`applied`, `already_processed`, `not_eligible`, `no_yield_available`, `balance_limit_reached`, `failed`, or `unknown`).                                                                                                                                                                                                                                                                                                                  |
| `yield.processing.periods.attempted`          | Number of daily yield processing periods whose execution was started.                                                                                                                                                                                                                                                                                                                                                                                                                        |
| `yield.processing.retries`                    | Additional processing attempts after transient infrastructure failures. An interrupted retry delay is not counted.                                                                                                                                                                                                                                                                                                                                                                           |
| `yield.processing.accounts.skipped`           | Savings accounts skipped because they are inactive during daily yield processing.                                                                                                                                                                                                                                                                                                                                                                                                            |
| `idempotency.cleanup.runs`                    | Transaction idempotency cleanup executions, tagged by `trigger` (`scheduled` or `startup`) and `outcome` (`success` or `failure`). A failure indicates that the repository deletion operation failed, not that metrics publication failed.                                                                                                                                                                                                                                                   |
| `idempotency.cleanup.deleted`                 | Number of transaction idempotency records deleted, tagged by `trigger` (`scheduled` or `startup`). Counts records only after a successful repository deletion. The value accumulates over time and represents deleted records, not the current number of retained records.                                                                                                                                                                                                                   |
| `audit.snapshot.cleanup.runs`                 | Audit query snapshot cleanup executions, tagged by `outcome` (`success` or `failure`). A failure indicates that the cleanup execution did not complete successfully; metric publication failures do not change the cleanup outcome.                                                                                                                                                                                                                                                          |
| `audit.snapshot.cleanup.deleted`              | Number of expired audit query snapshots deleted. Counts snapshots only after a successful transaction commit. The value accumulates over time and represents deleted snapshots, not the current number of retained snapshots. It does not count snapshot items removed through the `ON DELETE CASCADE` foreign key.                                                                                                                                                                          |
| `operations.job.execution.recording.failures` | Failures while writing or recovering the job history, tagged by `operation` (`start`, `succeed`, `fail`, `recover`, or `cleanup`).                                                                                                                                                                                                                                                                                                                                                                      |

### Custom Micrometer Gauges

| Gauge                                                          | Description                                                                                                                                                                                                                                                                                                              |
|----------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `balance.reconciliation.last.successful.run.affected.accounts` | Distinct accounts with a balance mismatch or chain break in the most recent successful run. A failed run leaves the value unchanged. Restored from the job history at startup; reads `0` while no successful run is known, so check the timestamp gauge before trusting it. Any value above zero requires investigation. |
| `balance.reconciliation.last.successful.run.timestamp`         | Unix time, in seconds, of the most recent successful run, restored from the job history at startup; `0` while none is known. Use it to alert when reconciliation has not completed within the expected interval.                                                                                                         |
| `yield.processing.last.successful.run.timestamp`               | Unix time, in seconds, of the most recent daily yield run with `completed` outcome; `0` until the first completed run after startup. Runs with `completed_with_failures` or `aborted` outcomes do not update it. Skipped inactive accounts do not prevent a run from being classified as `completed`.                    |

### Prometheus and Grafana

Setup is described in [Observability Stack](DEVELOPMENT.md#observability-stack).

| Item                 | Configuration                                                                      |
| -------------------- | ---------------------------------------------------------------------------------- |
| Scrape job           | `dovaryn`, `/actuator/prometheus`, every 15 seconds, 10-second timeout             |
| Rule evaluation      | Every 15 seconds (`monitoring/prometheus/alerts.yml`)                              |
| Metric retention     | 15 days                                                                            |
| Grafana data source  | `Prometheus`, provisioned and not editable in the UI                               |
| Dashboard            | `monitoring/grafana/dashboards/dovaryn-overview.json`, provisioned from repository |
| Common metric label  | `application="dovaryn"`                                                            |
| HTTP latency buckets | Histogram enabled for `http.server.requests`                                       |

The dashboard is organized into API (status, traffic, errors, and latency), business and security (reconciliation, audit write failures, rate limiting, and yield runs), and infrastructure (connection pool, CPU, and JVM memory) panels. Change it in the JSON file and commit the change.

In Prometheus, Micrometer names use underscores, counters end in `_total`, and time values carry the `_seconds` suffix. For example, `audit.detached.write.failures` becomes `audit_detached_write_failures_total`.

### Alert Rules

| Alert                 | Condition                                                  | Severity   | First check                                                |
| --------------------- | ---------------------------------------------------------- | ---------- | ---------------------------------------------------------- |
| `BalanceDiscrepancy`  | Last successful reconciliation reported affected accounts  | `critical` | Reconciliation logs for the affected account IDs           |
| `ReconciliationStale` | No successful reconciliation for 26 hours, held for 10 min | `warning`  | Reconciliation failures in the logs                        |
| `AuditWriteFailures`  | Detached audit write failures increased in the last 5 min  | `warning`  | Database availability                                      |
| `ApiDown`             | Scrape of the API failing for 2 minutes                    | `critical` | API process, scraping configuration, and scrape credential |

No Alertmanager is configured: alerts are visible in the Prometheus UI and send no notifications.

### Monitoring Limitations

- Counters and gauges are held in memory and reset when the API restarts, except the last successful reconciliation gauges, which are restored from the job history.
- `increase()` and `rate()` measure changes between samples. An event counted before the first scrape, such as the yield recovery run at startup, does not appear in them. Query the counter itself to see it.
- `ReconciliationStale` ignores a timestamp of `0`, so it does not fire while no successful reconciliation is known.
- There is no alert for daily yield processing or for failed reconciliation runs.
- The yield runs panel adds all outcomes together. Query `yield_processing_runs_total` by `outcome` to tell failures apart.
