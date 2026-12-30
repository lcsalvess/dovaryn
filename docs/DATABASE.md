# Database

PostgreSQL is used for persistence, with the database schema versioned through Flyway. Versioned migrations and SQL callbacks are maintained outside application resources in `database/migration` and `database/callback`. In local and production environments, migrations are executed independently through the Flyway Maven Plugin before the API starts. The Spring Boot API does not execute Flyway at startup. Hibernate validates the existing schema against the entities through `spring.jpa.hibernate.ddl-auto=validate`, but does not modify it.

The `test` profile is intentionally different: Spring Boot-managed Flyway remains enabled for automated tests, using the filesystem migration directory and test database credentials.

---

## Migration History

- `V1__create_schema.sql` creates the initial schema: tables, constraints, indexes, and the `account_number_seq` sequence.
- `V2__increase_account_number_length.sql` widens `accounts.account_number` to 20 characters.
- `V3__add_transfer_code_to_transactions.sql` adds the nullable `transfer_code` column to `transactions`.
- `V4__add_transaction_history_index.sql` creates the index `idx_transactions_account_created_id` on `transactions (account_id, created_at DESC, id DESC)`, which supports the transaction history query.
- `V5__normalize_email_uniqueness.sql` lowercases the existing e-mails of `users` and `clients` and replaces the case-sensitive unique constraints with unique indexes on `LOWER(email)` (names kept: `uk_users_email` and `uk_clients_email`).
- `V6__add_transaction_performed_by_user.sql` creates the inactive technical user `system_migration`, adds the `performed_by_user_id` column to `transactions` as nullable, attributes the existing transactions to that user, and then makes the column `NOT NULL` with the foreign key `fk_transactions_performed_by_user`. It also aborts if a `system_migration` user already exists with unexpected data. V6 initializes the technical user's `created_at` and `updated_at` using `CURRENT_TIMESTAMP`.
- `V7__normalize_username_uniqueness.sql` lowercases and trims the existing usernames and replaces the case-sensitive unique constraint with a unique index on `LOWER(username)` (name kept: `uk_users_username`).
- `V8__harden_system_migration_user.sql` replaces the placeholder password of `system_migration` with a BCrypt hash, changes its e-mail to the reserved address `system-migration@invalid.example`, keeps the user inactive, and updates `updated_at` using `CURRENT_TIMESTAMP`. V36 later removes this password and replaces the e-mail with `system-migration@internal.invalid`.
- `V9__add_account_balance_upper_bound.sql` adds the `ck_accounts_balance_max` check constraint (`balance <= 9999999999999.99`).
- `V10__add_user_token_version.sql` adds the `token_version` column to `users` (`INTEGER NOT NULL DEFAULT 0`), the credential version carried by every JWT.
- `V11__keep_system_migration_user_inactive.sql` adds the `ck_users_system_migration_inactive` check constraint, so the `system_migration` user can never be active.
- `V12__daily_yield_processing.sql` adds the `yield_date` column to `transactions` (filled from `created_at` for the existing yields), replaces the `uk_transactions_daily_yield` index so it is based on `(account_id, yield_date)` instead of the creation time, and adds the `ck_transactions_yield_date` check constraint (a `YIELD` must have a `yield_date`, and other types must not).
- `V13__system_transaction_attribution.sql` makes `performed_by_user_id` nullable again, adds the `performed_by_system` column (`BOOLEAN NOT NULL DEFAULT FALSE`), and adds the `ck_transactions_actor` check constraint (a system transaction must be a `YIELD` with no user, and any other transaction must reference a user).
- `V14__track_daily_yield_processing.sql` adds the `last_yield_processed_date` column to `savings_accounts`, the cursor of the daily yield processing. Existing accounts start from the later of their last yield date and the day before the migration (in `America/Sao_Paulo`), so no retroactive yield is granted for the historical period.
- `V15__reserve_system_username.sql` adds the `ck_users_username_not_system` check constraint, so no user can have the reserved username `system`. The migration fails if such a user already exists.
- `V16__add_transaction_balance_after.sql` adds `balance_after` to `transactions`, backfills the running balance for existing transactions in ID order, enforces a non-null value and the `ck_transactions_balance_after_range` constraint, and creates `idx_transactions_account_id_desc` to support latest-transaction lookups.
- `V17__create_transaction_idempotency_requests.sql` creates `transaction_idempotency_requests` to persist idempotency keys per user, the request fingerprint, operation type, and resulting transaction reference; it adds foreign keys, uniqueness constraints, and checks for supported operation types and SHA-256 request hashes.
- `V18__add_created_at_index_to_transaction_idempotency_requests.sql` adds `idx_transaction_idempotency_created_at` to support efficient cleanup of expired idempotency records.
- `V19__create_audit_events.sql` creates the persistent `audit_events` table for audit records, including actor/action/target metadata, a timestamp, and the correlation ID, with database-side protection against `UPDATE`, `DELETE`, and `TRUNCATE`.
- `V20__configure_application_privileges.sql` historically established the initial table and sequence grants using the PostgreSQL role names `banking_app` (runtime) and `banking_migrator` (migration). These names are retained in the already-versioned migration to preserve its checksum. The grants run only when Flyway connects as `banking_migrator`; in new installations, which use `dovaryn_migrator`, the migration skips them with a notice. The effective runtime privilege policy is maintained by `database/callback/afterMigrate__apply_runtime_privileges.sql`, which uses the current roles `dovaryn_api` and `dovaryn_migrator`.
- `V21__allow_runtime_updates_to_checking_accounts.sql` historically grants `UPDATE` on `checking_accounts` to support Hibernate's pessimistic locking with joined inheritance. The current callback supersedes this grant and revokes it because account locking now targets only the base `accounts` table.
- `V22__allow_auditor_user_role.sql` replaces `ck_users_role` so that `users.role` also accepts `AUDITOR`.
- `V23__add_audit_events_query_indexes.sql` adds the indexes that support the audit query API (see below). It uses a plain `CREATE INDEX`, which blocks writes to `audit_events` while each index is built. The migration does not use `IF NOT EXISTS`, so the indexes cannot be pre-created `CONCURRENTLY`: it would fail with "already exists". It is intended for tables small enough to tolerate the lock.
- `V24__use_timezone_aware_timestamps.sql` converts `users.created_at`, `users.updated_at`, `transactions.created_at`, `audit_events.created_at`, and `transaction_idempotency_requests.created_at` to `TIMESTAMP(6) WITH TIME ZONE`. Legacy application timestamps are interpreted in `America/Sao_Paulo`, except for `users.created_at` of the `system_migration` technical user, which V24 initially interpreted as UTC (corrected by V26). V24 also restores `CURRENT_TIMESTAMP` defaults for new `audit_events` and `transaction_idempotency_requests` records.
- `V25__enforce_transaction_row_integrity.sql` strengthens transaction integrity at the database level. It adds `ck_transactions_amount_max` to enforce the maximum transaction amount and `ck_transactions_transfer_code` to require a transfer code for `TRANSFER_SENT` and `TRANSFER_RECEIVED` transactions while rejecting transfer codes on other transaction types. Both check constraints are added as `NOT VALID`, preserving existing rows while enforcing the rules for new or updated records. It also creates the partial unique index `uk_transactions_transfer_code_type` to prevent duplicate transfer directions for the same transfer code. Finally, it reattributes legacy yields performed by `system_migration` as system-generated transactions and strengthens `ck_transactions_actor`: yields must be attributed to the system, while all other transaction types must reference a user.
- `V26__correct_system_migration_created_at_timezone.sql` corrects the historical timezone interpretation of `users.created_at` for the `system_migration` technical user. V24 interpreted the timestamp as UTC, although the original value was generated by V6 using `CURRENT_TIMESTAMP` in a Flyway session configured for `America/Sao_Paulo`, which introduced a three-hour offset. The migration reinterprets the existing instant using the original local-time convention. It updates only `system_migration.created_at`; `updated_at` and timestamps belonging to other users remain unchanged. The update is conditional: if `system_migration` is absent, as can happen in a test database after integration-test fixture cleanup, the migration affects zero rows and completes successfully.
- `V27__make_transactions_append_only.sql` makes `transactions` append-only for every database role, including the table owner, with `BEFORE UPDATE OR DELETE` and `BEFORE TRUNCATE` triggers, the same approach V19 uses for `audit_events`. See "Append-only ledger" below.
- `V28__extend_audit_events_for_security_events.sql` adds the nullable columns `ip_address` (`INET`), `reason` (`VARCHAR(60)`), and `http_status` to `audit_events`, so existing rows are unchanged. New check constraints require `ip_address` to be a single host (`/32` or `/128`), `reason` to match `^[A-Z][A-Z0-9_]{0,59}$`, `http_status` to be between 100 and 599, and every non-`SUCCESS` event to have a `reason`. It also creates the partial index `idx_audit_events_ip_address_created_at`. The runtime privileges are granted per table, so the new columns are covered by the existing `SELECT` and `INSERT` grants.
- `V29__create_audit_event_query_snapshots.sql` creates `audit_event_query_snapshots` and `audit_event_query_snapshot_items`, which materialize the result of an audit query so its pages stay stable (see [API](API_REFERENCE.md#stable-pagination-with-audit-snapshots)). A snapshot stores the owning user, SHA-256 hashes of the filters and the sort, the number of events (at most 10,000), and its creation and expiration times. Its items hold the position of each event, as a primary key on `(snapshot_id, position)`, and a reference to the immutable `audit_events` row (`ON DELETE RESTRICT`). Items are removed with their snapshot (`ON DELETE CASCADE`). The index on `expires_at` serves the scheduled cleanup. The audit events themselves are not changed.
- `V30__simplify_audit_event_query_snapshots.sql` drops the snapshot `page_size` column (any page size can read a snapshot) and the redundant unique constraint on `(snapshot_id, audit_event_id)`, and adds the index on `(actor_user_id, created_at DESC)` that serves the limit of active snapshots per user.
- `V31__validate_transaction_row_integrity.sql` validates the `ck_transactions_amount_max` and `ck_transactions_transfer_code` constraints introduced as `NOT VALID` by V25. Before validation, existing transaction records were checked and no violations were found. Both constraints are now validated against all existing rows, while continuing to enforce the same rules on new and updated records.
- `V32__add_accounts_client_id_index.sql` creates the index `idx_accounts_client_id` on `accounts (client_id)`, which supports listing accounts belonging to a client. It uses a plain `CREATE INDEX`, which blocks writes to `accounts` while the index is built. The migration does not use `IF NOT EXISTS`, so the index cannot be pre-created `CONCURRENTLY`: it would fail with "already exists".
- `V33__add_user_identity_metadata.sql` introduces user identity metadata by adding `user_type`, `employee_id`, and `full_name` to `users`. It distinguishes HUMAN users from SYSTEM users, assigns deterministic employee IDs to existing HUMAN users, and introduces a PostgreSQL sequence and `next_employee_id()` function for generating new employee IDs. Constraints and triggers enforce identity consistency and prevent changes to immutable identity attributes. Legacy HUMAN users may temporarily have a NULL `full_name` until their records are populated. SYSTEM users must have NULL `employee_id` and `full_name`.
- `V34__require_full_name_for_human_users.sql` enforces that every HUMAN user has a non-null `full_name`, while SYSTEM users must retain NULL. It adds the check constraint as `NOT VALID` and validates it separately to reduce the impact of locking during deployment. The constraint assumes all existing HUMAN users have already been populated.
- `V35__move_application_objects_to_dovaryn_core.sql` moves the application database objects from `public` into the dedicated `dovaryn_core` schema. It moves 11 tables, the standalone `account_number_seq` sequence, `employee_id_seq` when it remains in the legacy schema, and 5 functions. It recreates `next_employee_id()` with `SECURITY DEFINER` and a pinned `search_path`, explicitly referencing `dovaryn_core.employee_id_seq`. The migration requires the target schema to exist, the executing migration user to own the source objects, and that user to have `CREATE` on the target schema.
- `V36__harden_system_migration_identity.sql` hardens the technical `system_migration` identity and enforces the credential policy by user type. It creates `dovaryn_core.trim_java(TEXT)`, an immutable and strict function that reproduces Java's `String.trim()` behavior for PostgreSQL text values by removing characters U+0001 through U+0020 from both ends. PostgreSQL text cannot contain U+0000. The function is used to recognize reserved usernames and e-mails consistently with the Java application. The migration locks `users` (`ACCESS EXCLUSIVE`) and validates the existing data first, failing with descriptive errors if there is not exactly one SYSTEM user whose normalized username is `system_migration`, if any HUMAN user has no password, if another SYSTEM user has a password, or if another user already uses the reserved e-mail or username. It then makes `users.password` nullable, normalizes `system_migration` (canonical username, e-mail `system-migration@internal.invalid`, role `EMPLOYEE`, no password, inactive) while preserving its ID and transaction references. It updates the historical V11 and V15 check constraints while preserving their names, adds three new check constraints, and creates the `trg_users_guard_system_migration_identity` trigger (see "User Identity Constraints" below). `user_type` is already `NOT NULL` (V33), and the unique index on `LOWER(username)` (V7) already prevents a case-variant duplicate of `system_migration`.
- `V37__rename_dovaryn_core_to_core.sql` renames the `dovaryn_core` schema to `core`, preserving its objects, ownership, and grants, and recreates `next_employee_id()` and `protect_system_migration_identity()` so their bodies reference `core`. As `dovaryn_migrator`, the rename runs through the restricted helper `dovaryn_admin.rename_core_schema()`, installed by `bootstrap-roles.sql` (which drops it when run again after V37); in the test profile, `dovaryn_tester` renames the schema directly.
- `V38__move_audit_objects_to_audit_schema.sql` moves `audit_events`, `audit_event_query_snapshots`, `audit_event_query_snapshot_items`, and the `audit_events_reject_change()` function from `core` to `audit`. Indexes, constraints, triggers, grants, and the `audit_events_id_seq` sequence move with their tables. The `audit` schema must be provisioned first and owned by the migration user. Applications must reference these tables as `audit.<table>`, because `audit` is not part of any `search_path`.

### Schema and Migration Conventions

- Flyway connections explicitly initialize their session timezone to `America/Sao_Paulo` through the SQL callback `database/migration/afterConnect.sql`. The callback is explicitly included in the Flyway Maven Plugin configuration and in the normal test profile's callback locations. Programmatically configured Flyway instances used by specialized database tests also load the filesystem migration callbacks. This makes SQL migration timestamp handling independent of the PostgreSQL server and JVM default timezone settings. Migrations that use `CURRENT_TIMESTAMP` with timezone-naive columns must follow this explicit session-timezone convention.
- The application tables, sequences, and functions are managed in `core`, and the audit objects in `audit`. Flyway's `flyway_schema_history` is stored separately in the dedicated `flyway` schema. Flyway does not create schemas (`createSchemas` is `false`), so they must be provisioned before the first migration. For existing databases that have not yet applied V35, `prepare-existing-schema.sql` relocates the history table to `flyway` before V35 is applied.
- `beforeEachMigrate.sql` sets the migration session's `search_path` to `public, dovaryn_core, core`, ignoring whichever application schema does not exist. This preserves the resolution order expected by historical migrations V1–V34, while migrations after V37 must explicitly qualify application objects with `core` and audit objects with `audit`, since schema resolution must not depend on the migration session's `search_path`. The `flyway` schema is reserved for migration metadata and is not included in this search path.
- `spring.datasource.hikari.schema` and `hibernate.default_schema` point to `core` for application connections. The Flyway Maven Plugin uses `flyway` as its `defaultSchema` and manages only `flyway` through its `schemas` configuration. Spring Boot-managed Flyway uses the corresponding `spring.flyway.default-schema` and `spring.flyway.schemas` properties from `application.properties`.
- Schema changes must be added as new versioned migrations (`V39__description.sql`, and so on). Migrations that have already been applied must not be edited, because Flyway validates their checksums, comments included. Changes to the runtime role's privilege policy belong in `database/callback/afterMigrate__apply_runtime_privileges.sql`, not in previously applied migrations.

### Index Migrations on Large Tables

Index migrations intended for large tables may require a separate deployment step to pre-create the index with `CREATE INDEX CONCURRENTLY`, avoiding the write lock of a regular index build. Concurrent index creation must run outside a transaction block. The corresponding Flyway migration should use `CREATE INDEX IF NOT EXISTS` to accept an index created beforehand.

Before relying on the existing index, verify that its definition matches the intended migration definition (for example, using `pg_get_indexdef`) and that `pg_index.indisvalid` is true. `IF NOT EXISTS` checks only the relation name; it does not validate the existing index definition. An interrupted concurrent build can leave an invalid index that the clause would silently accept. Such an index must be dropped and rebuilt before applying the migration.

---

## Flyway Execution

Local and production database migrations are executed independently of the Spring Boot API through the Flyway Maven Plugin configured in `pom.xml`.

The plugin configuration establishes:

- `defaultSchema`: `flyway`.
- `schemas`: `flyway`.
- `createSchemas`: `false`.
- `locations`: `filesystem:database/migration`.
- `callbackLocations`: `filesystem:database/migration` and `filesystem:database/callback`.
- `cleanDisabled`: `true`.

The plugin uses the migration role `dovaryn_migrator`. Its connection settings are supplied through environment variables:

- `FLYWAY_URL`: JDBC URL of the target database.
- `FLYWAY_USER`: migration database username (`dovaryn_migrator`).
- `FLYWAY_PASSWORD`: migration database password.

These settings are independent of the Spring Boot datasource configuration. The local and production application profiles use only `dovaryn_api` for runtime database operations.

Execute Flyway commands from the repository root, where the `pom.xml` and `database/` directory are available.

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

For production, set `FLYWAY_URL` to the production JDBC URL and provide the production migration password through the deployment secret configuration.

> [!WARNING]
> Never use the API runtime credentials as migration credentials.

The migration operation must complete successfully, including its configured callbacks, before starting or returning the API to normal operation.

The executable API JAR does not include Flyway runtime dependencies or the migration SQL files. The migration environment must therefore have access to the project Maven configuration and the external `database/` directory.

The test dependencies retain Flyway at test scope. This allows the normal `test` profile to execute Spring Boot-managed migrations without including Flyway in the production API runtime.

---

## User Identity Constraints

`users` carries constraints and a trigger that tie the credential policy to the user type and protect the reserved technical identity. They apply to every database role, including the owner.

| Constraint                                  | Origin | Rule                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| ------------------------------------------- | ------ | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `ck_users_password_by_type`                 | V36    | HUMAN users must have a password; SYSTEM users must not have one.                                                                                                                                                                                                                                                                                                                                                                                     |
| `ck_users_system_migration_identity`        | V36    | A username that is recognized as `system_migration` (`LOWER(core.trim_java(username))`) must be stored exactly as `system_migration` and must belong to a SYSTEM user with role `EMPLOYEE` and e-mail `system-migration@internal.invalid`.                                                                                                                                                                                                            |
| `ck_users_reserved_system_migration_email`  | V36    | The reserved e-mail (compared with `LOWER(core.trim_java(email))`) can only belong to the `system_migration` SYSTEM user.                                                                                                                                                                                                                                                                                                                             |
| `ck_users_system_migration_inactive`        | V11    | `system_migration` can never be active. V36 deliberately does not repeat this rule in the identity constraint (see below).                                                                                                                                                                                                                                                                                                                            |
| `trg_users_guard_system_migration_identity` | V36    | `BEFORE UPDATE OR DELETE` trigger that protects the `system_migration` SYSTEM user, identified by its previous state (`OLD`). It rejects deleting the user and changing its `id`, `username`, `email`, `user_type`, `employee_id`, `full_name`, `role`, or `active` flag. It raises `check_violation` carrying the name of `ck_users_system_migration_identity` (deletion and identity fields) or `ck_users_system_migration_inactive` (active flag). |

The `core.trim_java(TEXT)` function reproduces the normalization behavior of Java's `String.trim()` for values stored in PostgreSQL. It removes leading and trailing characters in the U+0001 through U+0020 range, while preserving those characters when they occur inside the value. This is important because PostgreSQL's default `BTRIM()` only removes ordinary spaces unless an explicit character set is provided. The function is `IMMUTABLE` and `STRICT`, uses a pinned `search_path` (`pg_catalog, pg_temp`), and is granted explicitly to `dovaryn_api` by the runtime privilege callback.

Notes:

- Check constraints only see the new row, so on their own they protect the identity only while the username remains `system_migration`: a single `UPDATE` that renamed the user and changed its e-mail, role, and active flag together would satisfy all of them. The trigger closes this gap by comparing `OLD` and `NEW`, and it also rejects `DELETE`. Its name sorts before `trg_users_prevent_identity_update` (V33), and PostgreSQL fires triggers of the same kind alphabetically, so an attempt to change `user_type` or `employee_id` of `system_migration` is also reported with the mapped identity constraint. `TRUNCATE` is not covered by this trigger; truncating `users` is already blocked while `transactions` references it, and `transactions` rejects `TRUNCATE` itself.
- Because the trigger rejects `DELETE`, test cleanup and any future maintenance must not delete the technical user. Tests remove only `HUMAN` users (`UserTestCleaner.deleteHumanUsers()`).
- The identity constraint requires the exact canonical username. A row cannot be updated to, for example, `' SYSTEM_MIGRATION '`, even if the rest of the identity is valid.
- The reserved-e-mail constraint deliberately compares with `LOWER(core.trim_java(email))`, which is stricter than the `LOWER(email)` unique index of V5. Case variants are already rejected by the unique index; Java-trimmable characters at either end are additionally rejected by this constraint, even though they would not collide in the index.
- Deleting `system_migration`, renaming it, or changing its e-mail, role, user type, employee ID, or full name is reported as `ck_users_system_migration_identity`, and activating it is reported as `ck_users_system_migration_inactive`. Both come from the trigger, which runs before the check constraints, so the names the application maps are the same whichever mechanism rejects the change.
- The inactive status is enforced by `ck_users_system_migration_inactive` (V11) and is intentionally not duplicated in `ck_users_system_migration_identity` (V36). The `trg_users_guard_system_migration_identity` trigger intercepts attempts to change the `active` flag of the `system_migration` user and raises a violation using the V11 constraint name, preserving the application's existing business-error mapping. When adding overlapping constraints, consider PostgreSQL's constraint-reporting order and verify that the reported constraint remains compatible with the application's error handling.
- The V36 constraints and the trigger violations are translated into `409 Conflict` responses by the `DatabaseConstraint` enum and the data integrity handler: `ck_users_system_migration_identity` returns the reserved-username message, `ck_users_reserved_system_migration_email` returns the same message as a duplicate user e-mail (so the reserved status of the address is not revealed), and `ck_users_system_migration_inactive` returns the system-user-cannot-be-reactivated message. `ck_users_password_by_type` is not mapped because the application never creates a human user without a password.
- `users.password` is nullable, but only SYSTEM users may be without a password. The `User` entity declares `password` as `@Nullable`; creating a human user and changing a password still require a non-null value, and the password change flow treats a missing stored hash as an invalid current password.
- The runtime role keeps `UPDATE (password)` on `users`. For `system_migration`, any attempt to set a password is rejected by `ck_users_password_by_type`.

---

## Database Roles and Privileges

### Schema Organization

The database uses five schemas with separate responsibilities:

- `public` is the PostgreSQL default schema and remains available for compatibility with historical migrations V1–V34. Application objects are moved out of this schema by V35. Neither `dovaryn_api` nor `PUBLIC` may create objects in it. `dovaryn_migrator` receives temporary `CREATE` access while legacy migrations still need it; this privilege is revoked automatically by the configured migration callback, after V38 has succeeded.
- `core` contains the application tables, sequences, and functions. In local and production environments, `dovaryn_migrator` owns this schema and its managed objects. The runtime role receives `USAGE` but not `CREATE`. The test profile uses `dovaryn_tester` as the schema and database owner.
- `audit` contains the audit trail and query snapshot tables, their sequence, and the audit trigger function. Ownership and privileges follow the same model as `core`.
- `flyway` contains the `flyway_schema_history` metadata table. In local and production environments, `dovaryn_migrator` owns this schema and its history table and retains `USAGE` and `CREATE`. Neither `dovaryn_api` nor `PUBLIC` receives `USAGE` or `CREATE`.
- `dovaryn_admin` contains narrowly scoped administrative functions used to finalize database privileges. It is owned by the PostgreSQL administrator who runs the bootstrap script. The migration role receives `USAGE` and permission to execute the designated helper function, but cannot create objects in this schema. The runtime role and `PUBLIC` receive neither `USAGE` nor `CREATE`; the privilege callback verifies this on every run.

### Database Roles

The local and production environments use separate PostgreSQL login roles:

- `dovaryn_api` is the runtime role used by the Spring Boot application datasource. It must not own application schema objects, create objects in `public`, `core`, `audit`, or `flyway`, access `flyway` or `dovaryn_admin`, or read Flyway migration metadata.
- `dovaryn_migrator` is the migration role used by the Flyway Maven Plugin. It applies migrations, owns the application objects in `core` and `audit`, and owns `flyway_schema_history` in the dedicated `flyway` schema. It retains `USAGE` and `CREATE` on these managed schemas.
- `dovaryn_tester` is the dedicated test database role used by both the application datasource and Spring Boot-managed Flyway in the test profile. It owns the test database and the application, audit, and Flyway schemas in the test environment and has the permissions required to manage integration-test fixtures.

The `scripts/db/bootstrap-roles.sql` script provisions or hardens the roles and schemas. For existing installations, it renames `banking_app` to `dovaryn_api` and `banking_migrator` to `dovaryn_migrator` when the new role names are not already present. Role renaming preserves PostgreSQL ownership and grants. If both names of a pair exist, the script aborts rather than attempting to merge their privileges.

Passwords are configured separately and are never stored in the bootstrap script.

The bootstrap provisions the application schema (`dovaryn_core` before V37, `core` afterwards), `audit`, `flyway`, and `dovaryn_admin`, configures their ownership and schema privileges, and prevents the runtime role and `PUBLIC` from creating objects in `public` or accessing the Flyway metadata schema. It temporarily grants `CREATE` on `public` to `dovaryn_migrator` when V35 has not yet been applied, allowing the historical migrations to execute. If V35 is already recorded as successful, the bootstrap keeps that privilege revoked.

### Runtime Privilege Policy

The runtime table, column, sequence, and function grants are applied by the Flyway SQL callback `database/callback/afterMigrate__apply_runtime_privileges.sql`.

The callback is configured in the Flyway Maven Plugin through `callbackLocations` and executes as `dovaryn_migrator` during the independent migration operation. It is not part of Spring Boot application startup.

The callback is the single source of truth for the runtime role's object privileges. It runs as one `DO` block, so there is no window in which `dovaryn_api` has lost its grants but not yet received them. Before changing any privilege, it validates the following invariants and fails the migration operation if any of them does not hold:

- Flyway is connected as `dovaryn_migrator`, and that role exists.
- The Flyway history table exists in `flyway` and records a successful V35, V37, and V38. These checks run first, so an outdated database fails with a descriptive message instead of `relation does not exist`.
- `core.next_employee_id()` is owned by `dovaryn_migrator`, is `SECURITY DEFINER`, and has `search_path = pg_catalog, pg_temp`.
- The `core` and `audit` schemas and every table, sequence, view, and function in them are owned by `dovaryn_migrator`. `REVOKE` and `ALTER DEFAULT PRIVILEGES` only take effect on objects the migrator owns; otherwise PostgreSQL emits a warning and silently keeps stale privileges. This also detects legacy objects that `transfer-existing-ownership.sql` did not transfer, and extension objects installed in the schema.
- `dovaryn_admin.revoke_migrator_create_on_public()` is owned by the owner of `dovaryn_admin` (not the migrator), is `SECURITY DEFINER` with a pinned `search_path`, is executable by `dovaryn_migrator`, and is executable neither by `dovaryn_api` nor by `PUBLIC`. In addition, `dovaryn_migrator` must have `USAGE` on `dovaryn_admin`, while neither `dovaryn_api` nor `PUBLIC` may have `USAGE` or `CREATE` on it.
- `dovaryn_admin.rename_core_schema()`, while installed (it is not required after V37), is owned by the owner of `dovaryn_admin`, is `SECURITY DEFINER` with a pinned `search_path`, is executable by `dovaryn_migrator`, and is executable neither by `dovaryn_api` nor by `PUBLIC`.

It then resets the privileges of `PUBLIC` and `dovaryn_api` on both schemas and on all existing tables, sequences, and functions in `core` and `audit` (`REVOKE ALL ... ON ALL ... IN SCHEMA`), instead of revoking from a fixed list. An object that is added later, or that a list would have missed, therefore cannot keep an old grant. Table-level `REVOKE` also removes column-level grants, so no separate column `REVOKE` is needed. The callback grants `USAGE` on `core` and `audit` to `dovaryn_api` and then applies only the explicit table, column, sequence, and function grants required by the application.

The callback explicitly grants `EXECUTE` on `core.trim_java(TEXT)` to `dovaryn_api`, while keeping execution revoked from `PUBLIC`. This function is required by the runtime database policy for consistent reserved-identity normalization. Trigger functions remain inaccessible for direct execution by the runtime role.

Because `PUBLIC` is included in the reset, any additional role (reporting, BI, logical backup) that previously relied on access inherited from `PUBLIC` must receive explicit grants.

It also revokes global and schema-specific default privileges previously granted to `PUBLIC` and `dovaryn_api` for objects created by `dovaryn_migrator`. Consequently, newly created tables and sequences do not automatically become accessible to the runtime role. Any new grants required by the application must be explicitly added to this callback.

Once the invariants above hold, the callback invokes `dovaryn_admin.revoke_migrator_create_on_public()` as its last step.

This administrative helper:

- Is owned by the PostgreSQL administrator who provisions it.
- Uses `SECURITY DEFINER` with a pinned `search_path` (`pg_catalog, pg_temp`).
- Accepts calls only when `session_user` is `dovaryn_migrator`.
- Verifies that `flyway.flyway_schema_history` is an ordinary table and records a successful V35.
- Revokes `CREATE` on `public` from `dovaryn_migrator`.
- Checks that the migration role no longer has effective `CREATE` privileges on `public`.

Only `dovaryn_migrator` receives `USAGE` on `dovaryn_admin` and `EXECUTE` on the helper. The runtime role cannot access the administrative schema or invoke the function.

The callback is executed as part of the Flyway migration operation, not during subsequent API startups. If callback execution fails, the migration command must be treated as unsuccessful for operational purposes. Do not start the API until the database state and intended runtime privileges have been verified.

### Existing Database Upgrades

For upgrades of an **existing database at V19 through V34**, first take a database backup and verify that it can be restored.

Keep all application instances stopped during the database transition.

Then run the following scripts as a PostgreSQL administrator, in this order:

1. `scripts/db/bootstrap-roles.sql` provisions or renames the roles and creates the required schemas.
2. `scripts/db/transfer-existing-ownership.sql` transfers ownership of existing application tables, sequences, Flyway history, and applicable application and trigger functions to `dovaryn_migrator`.
3. `scripts/db/prepare-existing-schema.sql` moves `flyway_schema_history` from its legacy location into the dedicated `flyway` schema.

These preparation steps apply only to databases that have not yet successfully applied V35. For databases at V35 or later, see [Databases Already at V35 or Later](#databases-already-at-v35-or-later).

After these steps, execute the Flyway Maven Plugin from the release workspace containing the corresponding `pom.xml` and `database/` directory. Set `FLYWAY_URL`, `FLYWAY_USER`, and `FLYWAY_PASSWORD` to the target database connection and `dovaryn_migrator` credentials.

Run the migration checks and apply pending migrations:

**Windows (PowerShell):**

```powershell
.\mvnw.cmd flyway:info
.\mvnw.cmd flyway:validate
.\mvnw.cmd flyway:migrate
```

**Linux / macOS:**

```bash
./mvnw flyway:info
./mvnw flyway:validate
./mvnw flyway:migrate
```

Flyway applies V35, which moves the application objects into `dovaryn_core`, and V37, which renames that schema to `core`. During the migration operation, the configured `afterMigrate` callback applies the runtime privileges and removes the migration role's temporary `CREATE` privilege on `public`.

Do not start the new API version until the migration command and callback have completed successfully and the post-migration checks have passed. Start the API using the `dovaryn_api` runtime credentials; migration credentials are not required by the application.

`transfer-existing-ownership.sql` supports databases from V19 through V34. Objects introduced by later migrations in that range are transferred when present. The script changes ownership only; it does not recreate tables or modify application data.

`prepare-existing-schema.sql` requires a successful V19 migration, rejects multiple history tables across `public`, `dovaryn_core`, and `flyway`, and prevents execution after V35. It moves only the Flyway history table; V35 is responsible for moving the application objects.

Fresh databases do not require the ownership-transfer or schema-preparation scripts. The bootstrap provisions the required roles and schemas, and the Flyway Maven Plugin creates the migration history in `flyway`.

#### Databases Already at V35 or Later

These databases keep their Flyway history in `dovaryn_core` and must relocate it before the next migration:

1. Take a database backup and verify that it can be restored.
2. Stop all application instances and Flyway processes.
3. As a PostgreSQL superuser, run `scripts/db/bootstrap-roles.sql`.
4. As a PostgreSQL superuser, run `scripts/db/move-flyway-history-to-metadata-schema.sql`.
5. Run `flyway:info`, `flyway:validate`, and `flyway:migrate` as `dovaryn_migrator`.

The relocation script moves the existing table without rewriting its rows and is safe to run again. It also revokes, for objects later created by `dovaryn_migrator`, the default `EXECUTE` privilege on functions.

The script refuses to run against `dovaryn_test` and `dovaryn_privilege_test`. Persistent test databases that still keep their history in `dovaryn_core` must be dropped and recreated.

### Runtime Table Privileges

The following privileges apply to application tables in `core` and `audit` (the `audit_*` tables). Flyway metadata is stored separately in `flyway.flyway_schema_history` and is not accessible to the runtime role.

| Table                              | SELECT | INSERT | UPDATE                                                                                       | DELETE |
| ---------------------------------- | :----: | :----: | -------------------------------------------------------------------------------------------- | :----: |
| `accounts`                         | Yes    | Yes    | `balance`, `status`                                                                          | No     |
| `addresses`                        | Yes    | Yes    | `city`, `complement`, `neighborhood`, `postal_code`, `state`, `street_name`, `street_number` | No     |
| `audit_event_query_snapshot_items` | Yes    | Yes    | No                                                                                           | Yes    |
| `audit_event_query_snapshots`      | Yes    | Yes    | No                                                                                           | Yes    |
| `audit_events`                     | Yes    | Yes    | No                                                                                           | No     |
| `checking_accounts`                | Yes    | Yes    | No                                                                                           | No     |
| `clients`                          | Yes    | Yes    | `name`, `email`, `phone_number`                                                              | No     |
| `savings_accounts`                 | Yes    | Yes    | `last_yield_date`, `last_yield_processed_date`                                               | No     |
| `transaction_idempotency_requests` | Yes    | Yes    | Yes                                                                                          | Yes    |
| `transactions`                     | Yes    | Yes    | No                                                                                           | No     |
| `users`                            | Yes    | Yes    | `password`, `active`, `token_version`, `updated_at`, `role`                                  | No     |

`checking_accounts` has only the `id` column, and `dovaryn_api` does not receive any `UPDATE` privilege on it. Previously, V21 granted `UPDATE` on this table because Hibernate's pessimistic lock over joined inheritance also locked the subclass table. Account locking now uses an explicit native query in `AccountRepository.lockIdByAccountNumber`, which executes `SELECT id FROM accounts WHERE account_number = :accountNumber FOR UPDATE`. The table name is unqualified on purpose: Hibernate's `default_schema` does not apply to native SQL, so the query resolves `accounts` through the connection's `search_path`, which `spring.datasource.hikari.schema` sets to `core`. After acquiring the lock on the base row, `AccountService` loads the polymorphic entity through `findById`. This preserves transaction-level serialization without requiring `UPDATE` on `checking_accounts`.

PostgreSQL requires `SELECT` and `UPDATE` privileges on at least one column of the table being locked by `SELECT ... FOR UPDATE`. The `balance` and `status` column grants on `accounts` satisfy this requirement. Account operations retain their existing transaction boundaries, and transfers continue to acquire account locks in deterministic account-number order.

Objects created later by `dovaryn_migrator` receive no default privileges for `dovaryn_api`. A new table or sequence is therefore closed to the runtime role until it is explicitly included in the privilege callback. Sequences backing `GENERATED ... AS IDENTITY` columns need no separate grant, because `INSERT` on the table is sufficient; standalone sequences such as `account_number_seq` do.

The callback fails the Flyway migration operation if Flyway is not connected as `dovaryn_migrator`, rather than silently skipping the privilege policy. The regular `test` profile does not register `database/callback`; it uses `dovaryn_tester` for both the application datasource and Spring Boot-managed Flyway so integration tests can manage their fixtures. The dedicated least-privilege integration tests load the callback explicitly while connected as `dovaryn_migrator`, exercising the same policy against a real PostgreSQL instance.

### Privilege Verification

The database constraints of V36 are verified by `SystemMigrationIdentityTests`, which exercises them through JDBC (bypassing application validation) in transactions that are rolled back. `LegacyDatabaseUpgradeTests` verifies that upgrading a legacy database through V37 leaves exactly one canonical, inactive, passwordless `system_migration` user, the `core.trim_java(TEXT)` function, all three validated V36 constraints, the validated V11 inactivity constraint, the updated and validated V15 reserved-username constraint, and the enabled identity protection trigger.

The runtime and migration role separation is verified in CI by `LeastPrivilegeSmokeTests`, which migrates an empty database as `dovaryn_migrator` and checks what `dovaryn_api` can and cannot do, including that new objects are closed by default, `trim_java(TEXT)` is executable by the runtime role but not by `PUBLIC`, its behavior matches Java's `String.trim()` for the tested character boundaries, and ledger and identity trigger functions cannot be executed directly by the runtime role.

`RuntimePrivilegesEndToEndTests` starts the application with the datasource connected as `dovaryn_api` and Flyway as `dovaryn_migrator`. It exercises real application flows, including deposits, withdrawals, transfers, account cancellation, daily yield, password changes, user deactivation, and client and address updates. A flow that modifies a column outside the privilege policy fails with `permission denied` in CI rather than unexpectedly in production.

---

## Database Design Notes

### Naming and Mapping

- Tables use snake_case names, generally plural: `users`, `clients`, `addresses`, `accounts`, `checking_accounts`, `savings_accounts`, `transactions`, `transaction_idempotency_requests`, and `audit_events`.
- Constraints and indexes follow descriptive naming conventions: `uk_<table>_<column>` for conventional unique constraints or indexes, `fk_<table>_<reference>` for foreign keys, and `ck_<table>_<rule>` for check constraints. Composite and partial unique indexes use names that describe the enforced business rule, such as `uk_accounts_client_type_active` and `uk_transactions_daily_yield`.
- The database constraint and index names mapped to business errors are centralized in the `DatabaseConstraint` enum within the Java application code. Each name must match a constraint or index defined by a Flyway migration.
- `Account` uses joined inheritance (`CheckingAccount` and `SavingsAccount` extend it), mapped to the `accounts`, `checking_accounts`, and `savings_accounts` tables.
- Entities subject to column-level runtime UPDATE privileges use Hibernate's `@DynamicUpdate`. This makes generated UPDATE statements include only modified columns, aligning Hibernate's dirty-checking behavior with the PostgreSQL column-level grants. When adding a new mutable entity attribute or update operation, its required column privilege must also be reviewed in the runtime privilege callback.
- Application timestamps migrated by V24 use `TIMESTAMP(6) WITH TIME ZONE` in PostgreSQL and `Instant` in Java, with microsecond precision. Flyway sessions use `America/Sao_Paulo` explicitly when executing migrations. Business dates such as `yield_date` remain date-only values and must not be treated as timestamps.
- Monetary values use `BigDecimal` (`precision = 19`, `scale = 2`).
- Most entities have no public setters: `Client` and `Address` change through domain methods such as `Client.update(...)` and `Address.updateFrom(...)`. `User` changes only through its constructor, which normalizes the username and e-mail, and through `deactivate()`, `reactivate()`, and `changePassword(...)`. `deactivate()` (when the user is active) and `changePassword(...)` increment `tokenVersion`.

### Constraints, Indexes, and Integrity

- Check constraints in the database enforce a non-negative account balance, a positive transaction amount within the maximum allowed value (`9999999999999.99`), and the allowed values of state, role, account type, account status, and transaction type.
- Three partial unique indexes enforce business rules: `uk_accounts_client_type_active` (one active account of each type per client), `uk_transactions_daily_yield` (one yield per account per reference date), and `uk_transactions_transfer_code_type` (at most one transaction per transfer direction for each transfer code).
- `idx_accounts_client_id` indexes `accounts (client_id)` and serves the listing of the accounts of a client (`GET /api/v1/clients/{clientId}/accounts`). Unlike `uk_accounts_client_type_active`, which indexes only active accounts to enforce a business rule, it covers every status, including cancelled accounts.
- `audit_events` has indexes for the audit query filters. Each one ends with the same sort keys as the default listing (`created_at DESC, id DESC`), so the first page is read straight from the index: `idx_audit_events_created_at`, `idx_audit_events_event_type_created_at`, and `idx_audit_events_outcome_created_at`. `idx_audit_events_actor_username_prefix` indexes `lower(actor_username)` with `text_pattern_ops` and serves the case-insensitive prefix search of `actorUsername`; substring search is not supported because it would need the `pg_trgm` extension, and creating an extension requires privileges that `dovaryn_migrator` does not have. `idx_audit_events_entity` and `idx_audit_events_actor` (from V19) serve lookups by affected entity and by actor ID. `idx_audit_events_ip_address_created_at` (from V28) is a partial index on `ip_address` and `created_at DESC`, for investigations such as "what did this IP do"; the audit query API does not filter by IP address.
- The snapshot tables are auxiliary data and are not append-only: the runtime role can `SELECT`, `INSERT`, and `DELETE` them, but not `UPDATE` them. Expired snapshots are deleted by a scheduled job (see [Operations](OPERATIONS.md)).
- `Transaction` has a `transaction_code` column (UUID, not null, not updatable) with the `uk_transactions_code` unique constraint, used as its public identifier.
- `Transaction` also has a `transfer_code` column (UUID, nullable, not updatable). It is filled only for `TRANSFER_SENT` and `TRANSFER_RECEIVED`, and both rows of a transfer share the same value. The `ck_transactions_transfer_code` check constraint requires a non-null value for transfer transactions and rejects it for other transaction types. The `uk_transactions_transfer_code_type` partial unique index prevents duplicate transactions of the same direction for a given transfer code. These database guarantees do not require both transfer directions to exist.
- The `ck_transactions_actor` check constraint enforces transaction actor attribution. `YIELD` transactions must have `performed_by_system = TRUE` and `performed_by_user_id = NULL`. All other transaction types must have `performed_by_system = FALSE` and a non-null `performed_by_user_id`. During V25, legacy yield transactions attributed to `system_migration` were reclassified as system-generated transactions.
- **Append-only ledger.** `trg_transactions_no_update_delete` and `trg_transactions_no_truncate` reject `UPDATE`, `DELETE`, and `TRUNCATE` on `transactions` for every role, so an accidental statement by the table owner or an administrator cannot rewrite financial history. A superuser can still bypass triggers deliberately. A migration that must correct ledger rows has to say so explicitly and restore the protection before it ends: `ALTER TABLE core.transactions DISABLE TRIGGER trg_transactions_no_update_delete;`, the corrective statements, then `ALTER TABLE core.transactions ENABLE TRIGGER trg_transactions_no_update_delete;`. Flyway runs each migration in a transaction, so a failure rolls the `DISABLE` back too. Tests that need to remove ledger rows use `LedgerTestCleaner`, which does the same inside one transaction.

### Concurrency and Transactions

- Concurrency is handled with pessimistic locking. `AccountRepository.lockIdByAccountNumber` executes a native `SELECT ... FOR UPDATE` against the base `accounts` table, and `AccountService` loads the corresponding polymorphic entity after acquiring the lock. Account locking methods require an existing transaction (`Propagation.MANDATORY`), so a lock cannot be acquired and released outside the operation that needs it. Transfers acquire locks in deterministic account-number order to avoid deadlocks.
- User operations use the same mechanism: `UserRepository.findByIdForUpdate` locks the row on deactivation, reactivation, and password change. Deactivating an `ADMIN` also locks every active admin before the last-admin check, so concurrent deactivations always leave at least one active administrator.
- Open Session in View is disabled (`spring.jpa.open-in-view=false`). Account queries that need the client use `JOIN FETCH` to avoid lazy loading outside a transaction.
- Read operations in the services run with `@Transactional(readOnly = true)`, while operations that change data use regular transactions.
- For clients, the transaction boundary is in `ClientPersistenceService`: `ClientService` resolves the address first and only then calls it, so the transaction covers just the persistence work.
