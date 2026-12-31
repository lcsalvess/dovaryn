# Development Guide

## Prerequisites

- Java 21
- PostgreSQL 18 (reference version)
- Maven (or the included Maven Wrapper)
- Git
- Docker with Docker Compose (optional, only for the observability stack)

PostgreSQL 18 is the reference version for local development and the full CI quality checks. The CI pipeline also runs compatibility tests against PostgreSQL 19, but Checkstyle, SpotBugs, and JaCoCo quality checks are skipped for that compatibility run.

---

## Configuration

### 1. Create the databases

Create the empty databases:

```sql
CREATE DATABASE dovaryn_local;
CREATE DATABASE dovaryn_test;
```

Database migrations are not executed automatically when the Spring Boot application starts in the `local` or `prod` profiles. They are executed independently through the Flyway Maven Plugin before the API starts.

The `test` profile is different: it keeps Spring Boot-managed Flyway enabled for automated tests.

#### Provision the local application and migration roles

From the repository root, run `scripts/db/bootstrap-roles.sql` as a PostgreSQL administrator against the `dovaryn_local` database.

The script creates or hardens the login roles `dovaryn_api` and `dovaryn_migrator`. For existing installations, it renames the legacy roles `banking_app` and `banking_migrator` in place when their new names are not already present. Role renaming preserves existing PostgreSQL ownership and grants.

The bootstrap also provisions the schemas:

- `core`, owned by `dovaryn_migrator`, for application tables, sequences, and functions (provisioned as `dovaryn_core` and renamed by V37).
- `audit`, owned by `dovaryn_migrator`, for the audit tables, sequence, and trigger function (populated by V38).
- `operations`, owned by `dovaryn_migrator`, for job execution history and reconciliation findings (populated by V39).
- `flyway`, owned by `dovaryn_migrator`, for the Flyway migration history. Neither `dovaryn_api` nor `PUBLIC` has access to it.
- `dovaryn_admin`, owned by the PostgreSQL administrator executing the script, for the restricted administrative helper used to finalize privileges.

The runtime role receives `USAGE` on `core`, `audit`, and `operations`, but cannot create objects there. Neither `dovaryn_api` nor `PUBLIC` may create objects in `public`. The migration role receives temporary `CREATE` access to `public` while historical migrations V1–V34 still require it. This privilege is revoked automatically after the migration callback succeeds.

The script intentionally does not set or store passwords.

If `psql` is installed and available in `PATH`, run:

```bash
psql -h localhost -U postgres -d dovaryn_local -v ON_ERROR_STOP=1 -f scripts/db/bootstrap-roles.sql
```

Alternatively, in pgAdmin, connect to `dovaryn_local` as a PostgreSQL administrator, open **Query Tool**, paste the full contents of `scripts/db/bootstrap-roles.sql`, and execute it.

Run this bootstrap script before the first migration. It is safe to rerun for the same roles; existing passwords are not changed by the script. When V35 has already been applied successfully, rerunning the bootstrap keeps the migration role's `CREATE` privilege on `public` revoked. After the migrations complete through V37, run the script again to remove the temporary `dovaryn_admin.rename_core_schema()` helper.

Set passwords separately and securely. For example, use pgAdmin's login-role properties, or connect with `psql` as an administrator and run `\password dovaryn_api` and `\password dovaryn_migrator` to set them through password prompts.

> [!WARNING]
> Do not put real passwords in this script or commit them to source control.

#### Preparing an existing application database

For an **existing application database using the legacy schema layout**, with Flyway V19 or later successfully applied, prepare the database before applying V35.

First, take a database backup and verify that it can be restored. Then run the following scripts as a PostgreSQL administrator, against the existing application database, in this order:

1. `scripts/db/bootstrap-roles.sql` provisions or renames the roles and creates the required schemas.
2. `scripts/db/transfer-existing-ownership.sql` transfers ownership of existing application tables, sequences, Flyway history, and applicable functions to `dovaryn_migrator`.
3. `scripts/db/prepare-existing-schema.sql` moves the Flyway history table into the dedicated `flyway` schema.

The scripts must complete successfully before applying the migration sequence containing V35 or starting the corresponding new API version.

If `psql` is available, run:

```bash
psql -h localhost -U postgres -d dovaryn_local -v ON_ERROR_STOP=1 -f scripts/db/bootstrap-roles.sql
psql -h localhost -U postgres -d dovaryn_local -v ON_ERROR_STOP=1 -f scripts/db/transfer-existing-ownership.sql
psql -h localhost -U postgres -d dovaryn_local -v ON_ERROR_STOP=1 -f scripts/db/prepare-existing-schema.sql
```

Replace `dovaryn_local` with the name of the existing application database when necessary.

Alternatively, connect to the existing application database as a PostgreSQL administrator in pgAdmin, open **Query Tool**, paste and execute the full contents of each script in the same order.

`transfer-existing-ownership.sql` is idempotent and supports legacy databases from V19 through V34. Objects introduced by later migrations in that range are transferred when present. The script changes ownership only; it does not recreate tables or modify application data. It refuses to run against `dovaryn_test` and `dovaryn_privilege_test`.

`prepare-existing-schema.sql` requires a successful V19 migration, rejects multiple Flyway history tables across `public`, `dovaryn_core`, and `flyway`, and prevents execution after V35. It moves only the Flyway history table; V35 is responsible for moving the application tables, sequences, and functions.

> [!WARNING]
> Do not run the ownership-transfer or schema-preparation scripts against a new, empty database or a test database.

#### Databases already at V35 or later

A database that still keeps its Flyway history in `dovaryn_core` must relocate it before the next migration. Stop the application, create and verify a backup, and run the following as a PostgreSQL superuser:

```bash
psql -h localhost -U postgres -d dovaryn_local -v ON_ERROR_STOP=1 -f scripts/db/bootstrap-roles.sql
psql -h localhost -U postgres -d dovaryn_local -v ON_ERROR_STOP=1 -f scripts/db/move-flyway-history-to-metadata-schema.sql
```

Then run `flyway:info`, `flyway:validate`, and `flyway:migrate` as `dovaryn_migrator`.

For a **fresh local installation**, only the bootstrap script is required before the first migration. The Flyway Maven Plugin then applies all pending versioned migrations. V35 moves application objects from `public` into `dovaryn_core`, and V36 hardens the `system_migration` identity, introduces Java-compatible identity normalization, and enforces the credential policy by user type. V37 renames `dovaryn_core` to `core`, V38 moves the audit objects into `audit`, and V39 creates the job history and reconciliation findings in `operations`, including database-enforced job completion and retention controls. The `afterMigrate` callback applies the runtime privileges and removes the migration role's temporary `CREATE` privilege on `public`.

The API must be started only after the migration operation has completed successfully.

For the complete database design, migration history, role privileges, and upgrade procedure, see the [Database Documentation](DATABASE.md).

### 2. Choose the Spring profile

Set the `SPRING_PROFILES_ACTIVE` environment variable to select the active profile. It is required: the application has no default profile, so it cannot start without one.

| Profile | Database        | Swagger UI / OpenAPI | Admin bootstrap required | Migration execution        |
| ------- | --------------- | -------------------- | ------------------------ | -------------------------- |
| `local` | `DB_LOCAL_URL`  | Enabled              | No                       | Flyway Maven Plugin        |
| `prod`  | `DB_PROD_URL`   | Disabled             | Yes                      | Flyway Maven Plugin        |
| `test`  | `DB_TEST_URL`   | Disabled             | No                       | Spring Boot-managed Flyway |

The `local` profile is intended for development, `prod` for production deployments, and `test` for automated tests.

The base `application.properties` file contains shared application configuration, while database connection details, credentials, and the JWT signing secret (`core.security.jwt.secret`) are provided by the profile-specific configuration files. Without an active profile, the application cannot load the secret and fails at startup.

The `local` and `prod` profiles configure only the application datasource. They do not enable Spring Boot Flyway or require migration credentials at application startup.

The Flyway Maven Plugin uses its own connection settings, supplied through the `FLYWAY_URL`, `FLYWAY_USER`, and `FLYWAY_PASSWORD` environment variables when a migration operation is executed.

The `test` profile enables Spring Boot-managed Flyway using the test database credentials.

The `bootstrap.admin.required` property defaults to `true`; only `local` and `test` disable this requirement.

Use the `local` profile for development.

### 3. Configure environment variables

The following table lists the environment variables used by each profile and by the independent migration process.

| Variable                      | Required            | Description                                                                                       |
| ----------------------------- | ------------------- | ------------------------------------------------------------------------------------------------- |
| `SPRING_PROFILES_ACTIVE`      | Yes                 | Active profile (`local`, `prod`, or `test`); the application does not start without one           |
| `DB_LOCAL_URL`                | Local               | JDBC URL of the local PostgreSQL database                                                         |
| `DB_LOCAL_USERNAME`           | Local               | Local runtime datasource username (`dovaryn_api`)                                                 |
| `DB_LOCAL_PASSWORD`           | Local               | Local runtime datasource password                                                                 |
| `DB_PROD_URL`                 | Production          | JDBC URL of the production PostgreSQL database                                                    |
| `DB_PROD_USERNAME`            | Production          | Production runtime datasource username (`dovaryn_api`)                                            |
| `DB_PROD_PASSWORD`            | Production          | Production runtime datasource password                                                            |
| `FLYWAY_URL`                  | Migration operation | JDBC URL used by the Flyway Maven Plugin                                                          |
| `FLYWAY_USER`                 | Migration operation | Migration database username (`dovaryn_migrator`)                                                  |
| `FLYWAY_PASSWORD`             | Migration operation | Password of the migration database user                                                           |
| `DB_TEST_URL`                 | Test                | JDBC URL of the PostgreSQL test database                                                          |
| `DB_TEST_USERNAME`            | Test                | Test database username (`dovaryn_tester`), used by both the application datasource and Flyway     |
| `DB_TEST_PASSWORD`            | Test                | Test database password, used by both the application datasource and Flyway                        |
| `JWT_SECRET`                  | Yes                 | Base64-encoded secret used to sign JWTs, with at least 256 bits of key material                   |
| `AUDIT_LOCAL_HMAC_KEY`        | Local               | Base64-encoded secret for audit username pseudonymization (at least 256 bits)                     |
| `AUDIT_PROD_HMAC_KEY`         | Production          | Base64-encoded secret for audit username pseudonymization (at least 256 bits)                     |
| `AUDIT_TEST_HMAC_KEY`         | Test                | Base64-encoded secret for audit username pseudonymization (at least 256 bits)                     |
| `ADMIN_FULL_NAME`             | Conditional         | Full name of the initial administrator                                                            |
| `ADMIN_USERNAME`              | Conditional         | Username of the initial administrator                                                             |
| `ADMIN_EMAIL`                 | Conditional         | Email address of the initial administrator                                                        |
| `ADMIN_PASSWORD`              | Conditional         | Password of the initial administrator                                                             |
| `PROXY_IP_HEADER`             | No                  | Header with the original client IP behind a reverse proxy (for example, `X-Forwarded-For`)        |
| `TRUSTED_PROXIES`             | No                  | Regular expression with the IPs of the trusted proxies; without it the header is ignored          |
| `PROMETHEUS_SCRAPE_ENABLED`   | No                  | Enables the `/actuator/prometheus` scraping credential (default `false`)                          |
| `PROMETHEUS_SCRAPE_PASSWORD`  | Conditional         | Scraping password, required when scraping is enabled: 32 random bytes as unpadded URL-safe Base64 |

`Local`, `Production`, and `Test` indicate that the corresponding variables are required when running with that profile.

`Migration operation` indicates variables required only when executing a Flyway migration operation. They are not required to start the Spring Boot API.

The PostgreSQL role `dovaryn_migrator` continues to exist and is responsible for database migrations. Its username and password are supplied directly through `FLYWAY_USER` and `FLYWAY_PASSWORD`. The plugin uses `FLYWAY_URL` to connect to the target database. These variables are not used by the Spring Boot application profiles.

For local migrations, configure `FLYWAY_USER` as `dovaryn_migrator`. For production migrations, use the same role name with the production database connection and the corresponding production password. Keep the migration password in the environment-specific secret configuration.

Each application profile requires its corresponding audit pseudonymization key. The key must be Base64-encoded and contain at least 32 decoded bytes (256 bits). Use a different randomly generated key for each environment, and do not reuse `JWT_SECRET`.

Keep each key stable to preserve consistent pseudonyms across audit events. Rotating the key changes the pseudonyms generated for subsequent events; existing append-only audit records are not rewritten.

> [!WARNING]
> Never commit local or production keys to source control. In CI, the GitHub Actions workflow generates the test key ephemerally for each run, so no test key is stored in the repository.

For the `ADMIN_*` variables, `Conditional` means they are required only when no `ADMIN` account exists and `bootstrap.admin.required=true`. When bootstrap is optional, they may be omitted.

Database credentials are separated according to their responsibilities:

- `DB_LOCAL_USERNAME` and `DB_LOCAL_PASSWORD`, or their `DB_PROD_*` equivalents, identify the runtime database user (`dovaryn_api`). This user performs application operations and should receive only the table, column, sequence, and function privileges required by the application. It should not own database objects or have privileges to change the database schema.
- `FLYWAY_USER` and `FLYWAY_PASSWORD` identify the migration database user (`dovaryn_migrator`). This user applies schema migrations and owns the application objects in `core`, `audit`, and `operations`, as well as the Flyway history in `flyway`. It has `USAGE` and `CREATE` on the managed schemas. Its temporary `CREATE` privilege on `public` is removed automatically after the migration callback succeeds.
- In the `test` profile, `DB_TEST_USERNAME` and `DB_TEST_PASSWORD` are used by both the application datasource and Spring Boot-managed Flyway. The dedicated `dovaryn_tester` role owns the test database and the schemas provisioned for tests. A separate migration user is not required.

The Flyway Maven Plugin is configured independently in `pom.xml`:

- `defaultSchema` is `flyway`.
- `schemas` are `flyway`, and `createSchemas` is `false`.
- Versioned migrations are loaded from `filesystem:database/migration`.
- SQL callbacks are loaded from `filesystem:database/migration` and `filesystem:database/callback`.
- `clean` is disabled.

The Flyway connection settings must be supplied when invoking the plugin. For a local database, configure the migration connection as follows.

**Windows (PowerShell):**

```powershell
$env:FLYWAY_URL = $env:DB_LOCAL_URL
$env:FLYWAY_USER = "dovaryn_migrator"
# FLYWAY_PASSWORD must be provided through the local secret configuration.
```

**Linux / macOS:**

```bash
export FLYWAY_URL="$DB_LOCAL_URL"
export FLYWAY_USER=dovaryn_migrator
# FLYWAY_PASSWORD must be provided through the local secret configuration.
```

For production migrations, use the production database URL and migration password instead:

- `FLYWAY_URL` receives the production JDBC URL from `DB_PROD_URL`.
- `FLYWAY_USER` is set to `dovaryn_migrator`.
- `FLYWAY_PASSWORD` receives the production password for that role.

> [!WARNING]
> Do not reuse production migration credentials in local or test environments.

Before starting the application in `local` or `prod`, provision the roles and schemas with `scripts/db/bootstrap-roles.sql`, set the role passwords securely, and complete the required migration operation using `dovaryn_migrator`.

For an existing database using the legacy schema layout, also complete the ownership-transfer and schema-preparation steps described in [Preparing an existing application database](#preparing-an-existing-application-database) before applying V35.

#### Runtime privilege callback

The callback `database/callback/afterMigrate__apply_runtime_privileges.sql` is configured in the Flyway Maven Plugin through `callbackLocations`.

During the migration operation, Flyway executes this callback as `dovaryn_migrator`. It first validates its prerequisites: V35, V37, V38, and V39 must be recorded as successful; `dovaryn_migrator` must own the `core`, `audit`, and `operations` schemas and every managed object in them; and the security configuration of `core.next_employee_id()`, the operations cleanup function, and the administrative helpers must be valid. It then resets the privileges of `PUBLIC` and `dovaryn_api` on every existing table, sequence, and function in `core`, `audit`, and `operations`, and applies the runtime role's explicit table, column, sequence, and function privileges. It also removes default privileges that could otherwise expose newly created tables, sequences, or functions to the runtime role or `PUBLIC`.

The callback verifies that `operations.delete_expired_job_executions(BIGINT)` is owned by `dovaryn_migrator`, is declared `SECURITY DEFINER`, and has the pinned `search_path` `pg_catalog, pg_temp`. It grants `EXECUTE` on this function to `dovaryn_api`, while keeping execution revoked from `PUBLIC`. The function is the only runtime path for deleting expired job history: `dovaryn_api` does not receive direct `DELETE` or `TRUNCATE` privileges on `operations.job_executions`.

The callback explicitly grants `EXECUTE` on `core.trim_java(TEXT)` to `dovaryn_api`, while keeping execution revoked from `PUBLIC`. The function is required by the database constraints that enforce Java-compatible normalization of reserved usernames and e-mails. Trigger functions, including `protect_system_migration_identity()` and the operations trigger functions, remain inaccessible for direct execution by the runtime role.

As its last step, the callback invokes the restricted administrative helper in `dovaryn_admin` to revoke the migration role's temporary `CREATE` privilege on `public`. No separate post-migration administrator action is required.

When adding a table, sequence, or function to `core`, `audit`, or `operations`, add its grants to this callback explicitly. If the callback aborts with an ownership error, transfer the offending object to `dovaryn_migrator` as a PostgreSQL superuser (`ALTER TABLE|SEQUENCE|FUNCTION ... OWNER TO dovaryn_migrator`) instead of weakening the check. Any other role that needs access to these schemas, such as a reporting or backup role, must receive explicit grants because the callback revokes access inherited from `PUBLIC`.

The callback is part of the independent Flyway migration operation. It is not executed during Spring Boot application startup.

If Flyway connects as any user other than `dovaryn_migrator`, the callback fails with an explicit error instead of silently applying an incomplete privilege policy. Verify the migration credentials if this happens. The Maven migration operation must complete successfully before starting or returning the API to normal operation.

The regular `test` profile does not register the `database/callback` privilege callback. It uses the test database credentials for both Flyway and the application datasource, keeping test fixture permissions separate from local and production privileges. The dedicated least-privilege integration tests load it explicitly while connected as `dovaryn_migrator`.

#### Flyway session timezone

Flyway connections explicitly initialize their session timezone to `America/Sao_Paulo` through the SQL callback `database/migration/afterConnect.sql`:

```sql
-- Initialize every Flyway connection with the business timezone.
SET TIME ZONE 'America/Sao_Paulo';
```

The Flyway Maven Plugin explicitly includes `filesystem:database/migration` in its callback locations. The `test` profile also explicitly includes this directory through `spring.flyway.callback-locations`.

Programmatically configured Flyway instances used by specialized database tests also use the filesystem migration and callback locations.

This ensures consistent SQL migration timestamp handling independently of the PostgreSQL server and JVM default timezone settings.

Migrations that use `CURRENT_TIMESTAMP` with `TIMESTAMP WITHOUT TIME ZONE` columns, or that interpret legacy timezone-naive timestamps, must follow this explicit session-timezone convention.

Do not rely on the PostgreSQL server timezone or the JVM default timezone as an implicit substitute for this configuration.

Database passwords must be provided through environment variables or the run configuration and must not be committed to source control.

#### Initial administrator bootstrap

The initial administrator bootstrap checks for an active `ADMIN` account before proceeding:

- If at least one active administrator exists, bootstrap is skipped.
- If administrator accounts exist but none are active, application startup fails in every profile. Administrator access must be restored using the documented recovery procedure. The application does not automatically create another administrator in this situation.
- If no administrator account exists, the initial administrator is created when all four `ADMIN_FULL_NAME`, `ADMIN_USERNAME`, `ADMIN_EMAIL`, and `ADMIN_PASSWORD` variables are configured. The supplied credentials are validated using the same rules applied to regular user creation.

When no administrator account exists and the required credentials are missing or blank, the application logs a warning and continues starting in the `local` and `test` profiles, where bootstrap is optional. In other profiles, including `prod`, startup fails because administrator bootstrap is required.

`ADMIN_PASSWORD` must satisfy the same password policy used for user creation, including complexity and size limits.

The initial administrator can manage users but cannot operate on clients, accounts, or transactions. Create an `EMPLOYEE` user to perform those operations. See the [API examples](API_REFERENCE.md#examples).

#### Secrets generation

Generate a suitable JWT secret with:

```bash
openssl rand -base64 32
```

The JWT lifetime (`core.security.jwt.expiration`, in seconds) and issuer (`core.security.jwt.issuer`) are defined in `application.properties`. The signing secret is provided through the `JWT_SECRET` environment variable.

Generate a separate audit pseudonymization key. Do not reuse the JWT secret.

**Windows (PowerShell):**

```powershell
$bytes = [byte[]]::new(32)
[System.Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
[Convert]::ToBase64String($bytes)
```

Store the generated value in the environment-specific secret configuration.

### 4. Additional configuration

The scheduled jobs use the `America/Sao_Paulo` time zone and are configured through Spring cron expressions:

| Job                    | Default schedule        | Property                                    | Notes                                                                                                                                                                                                                                         |
| ---------------------- | ----------------------- | ------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Daily yield            | 00:05 (`0 5 0 * * *`)    | `core.yield.daily.cron`                     | —                                                                                                                                                                                                                                             |
| Balance reconciliation | 03:00                   | `core.balance.reconciliation.cron`          | Diagnostic only; does not modify balances or transaction history. Also runs asynchronously after startup, except in the `test` profile.                                                                                                      |
| Job history cleanup    | 03:45                   | `core.operations.history.cleanup-cron`      | Deletes eligible history older than `core.operations.history.retention` (minimum 14 days), preserving the latest successful execution for each job. The database controls `finished_at` and authorizes deletion through a restricted cleanup function. Also runs at startup. |
| Idempotency cleanup    | 03:30                   | `core.transaction.idempotency.cleanup-cron` | Retention set by `core.transaction.idempotency.retention-days` (default 7). Expired records are also cleaned up asynchronously after startup, so cleanup missed while the application was offline does not wait for the next scheduled run.                 |
| Audit snapshot cleanup | Every 5 minutes          | `core.audit.snapshot.cleanup-cron`          | A snapshot expires 15 minutes after creation, and queries ignore expired snapshots even before cleanup removes them. The `test` profile disables the schedule (`-`).                                                                         |

The balance reconciliation job checks account balances against the latest transaction snapshots and detects breaks in the historical balance chain.

The job history cleanup job calls `operations.delete_expired_job_executions(BIGINT)` rather than deleting rows directly. The database enforces a 14-day minimum retention, assigns `finished_at` when an execution leaves `RUNNING`, prevents updates after completion, and preserves the latest successful execution for each job during cleanup.

The base URLs for the address lookup providers are defined in `application.properties`:

- `external.address.viacep.base-url`
- `external.address.brasilapi.base-url`

---

## Running

Clone the repository:

```bash
git clone https://github.com/lcsalvess/dovaryn.git
cd dovaryn
```

### 1. Execute database migrations

Before starting the API with the `local` or `prod` profile, execute the Flyway Maven Plugin from the repository root.

The plugin reads its connection settings from `FLYWAY_URL`, `FLYWAY_USER`, and `FLYWAY_PASSWORD`.

**Windows (PowerShell):**

```powershell
$env:FLYWAY_URL = $env:DB_LOCAL_URL
$env:FLYWAY_USER = "dovaryn_migrator"
# FLYWAY_PASSWORD must already be supplied through the local secret configuration.

.\mvnw.cmd flyway:info
.\mvnw.cmd flyway:validate
.\mvnw.cmd flyway:migrate
```

**Linux / macOS:**

```bash
export FLYWAY_URL="$DB_LOCAL_URL"
export FLYWAY_USER=dovaryn_migrator
# FLYWAY_PASSWORD must already be supplied through the local secret configuration.

./mvnw flyway:info
./mvnw flyway:validate
./mvnw flyway:migrate
```

`flyway:info` displays the migration status, `flyway:validate` checks the available migrations against the database history, and `flyway:migrate` applies pending migrations.

The commands must be executed from the repository root so Flyway can access `database/migration` and `database/callback`.

The migration process must complete successfully before starting or deploying the corresponding API version. If migration or callback execution fails, do not proceed with the API startup.

### 2. Start the application

After the migration operation succeeds, start the API using the `local` profile.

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

The application connects using `DB_LOCAL_USERNAME` and `DB_LOCAL_PASSWORD`, identifying the `dovaryn_api` runtime role.

The API does not load Flyway at runtime and does not require the migration credentials to start.

The API will be available at `http://localhost:8080`.

---

## API Documentation

With the application running under the `local` profile, open Swagger UI at `http://localhost:8080/swagger-ui/index.html`.

Use the **Authorize** button and enter the JWT returned by `/api/v1/auth/login` to call protected endpoints.

In the `prod` profile, the OpenAPI documentation and Swagger UI are disabled.

For request examples, see the [API reference](API_REFERENCE.md).

---

## Observability Stack

`compose.yaml` runs Prometheus and Grafana locally. The API is not part of the Compose project: it runs on the host, and Prometheus reaches it at `host.docker.internal:8080`.

| Service    | URL                       | Credential                                   |
| ---------- | ------------------------- | -------------------------------------------- |
| Prometheus | `http://localhost:9090`   | None                                         |
| Grafana    | `http://localhost:3000`   | `admin` and the Grafana admin password file  |

Both ports are bound to `127.0.0.1` only.

### 1. Create the secret files

Compose reads two files from `.secrets/`, which is ignored by Git. Run the commands from the repository root.

**Windows (PowerShell):**

```powershell
New-Item -ItemType Directory -Force .secrets | Out-Null

function New-Secret {
    $bytes = [byte[]]::new(32)
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    [Convert]::ToBase64String($bytes).TrimEnd([char]'=').Replace('+', '-').Replace('/', '_')
}

[System.IO.File]::WriteAllText("$PWD\.secrets\prometheus_scrape_password", (New-Secret))
[System.IO.File]::WriteAllText("$PWD\.secrets\grafana_admin_password", (New-Secret))
```

**Linux / macOS:**

```bash
mkdir -p .secrets

for name in prometheus_scrape_password grafana_admin_password; do
  openssl rand -base64 32 | tr '+/' '-_' | tr -d '=\n' > ".secrets/$name"
done
```

The containers run as non-root users and must be able to read these files. On Linux, restricting them to the owner (`chmod 600`) prevents the services from reading them.

### 2. Start the API with scraping enabled

The API must receive the same password stored in `.secrets/prometheus_scrape_password`. Set these variables in addition to the ones described above.

**Windows (PowerShell):**

```powershell
$env:PROMETHEUS_SCRAPE_ENABLED = "true"
$env:PROMETHEUS_SCRAPE_PASSWORD = Get-Content .secrets\prometheus_scrape_password -Raw
.\mvnw.cmd spring-boot:run
```

**Linux / macOS:**

```bash
export PROMETHEUS_SCRAPE_ENABLED=true
export PROMETHEUS_SCRAPE_PASSWORD="$(cat .secrets/prometheus_scrape_password)"
./mvnw spring-boot:run
```

### 3. Start the services

```bash
docker compose up -d
docker compose ps
```

In Prometheus, **Status > Target health** must show the `dovaryn` job as `UP`. In Grafana, open the **Dovaryn** folder to find the provisioned dashboard.

| Symptom                      | Likely cause                                                               |
| ---------------------------- | -------------------------------------------------------------------------- |
| Target returns `401`         | Scraping disabled, or the API password differs from the secret file       |
| Target connection refused    | API not running on port 8080, or a host firewall blocking the container   |
| Grafana rejects the password | The password file changed after the `grafana_data` volume was initialized |

To stop the services, run `docker compose down`. Metrics and Grafana data are kept in named volumes. `docker compose down -v` also deletes them.

---

## Testing

Database-backed integration tests run against PostgreSQL using the `test` profile and the `dovaryn_test` database. Flyway applies the same versioned migrations used by the application, and Hibernate validates the resulting schema.

Unlike the `local` and `prod` profiles, the `test` profile keeps Spring Boot-managed Flyway enabled. The Flyway dependencies are available at test scope and are not included in the production API runtime.

The test configuration uses:

- `filesystem:database/migration` for versioned migrations and migration discovery.
- `filesystem:database/migration` for SQL callbacks.
- `flyway` as the Flyway default schema.
- `flyway` as the only schema managed by Flyway, with schema creation disabled.
- `DB_TEST_USERNAME` and `DB_TEST_PASSWORD` for both the application datasource and Flyway.

The `afterConnect.sql` callback remains available through `database/migration`, so test migrations use the same explicit `America/Sao_Paulo` session timezone.

The production runtime privilege callback in `database/callback` is intentionally excluded from the normal `test` profile.

### Test organization

Test classes are organized by test scope and responsibility:

- **`unit`** contains isolated tests for individual components and business rules. Dependencies are replaced with mocks or controlled test doubles whenever appropriate. These tests do not require the full application context or a database connection.
- **`integration`** contains tests that verify interactions between application components and framework infrastructure. This includes Spring MVC slice tests (`@WebMvcTest`), full application context tests (`@SpringBootTest`), HTTP client tests using a local HTTP server, and PostgreSQL integration tests.
- **`architecture`** contains ArchUnit tests that enforce architectural boundaries and dependency rules in production and test code.
- **`support` packages** contain shared test fixtures, factories, cleanup utilities, configuration, and assertions. They are organized in shared or suite-specific support packages and are not an independent test category.

Integration tests are further organized by domain and responsibility, keeping related scenarios together and making the test structure reflect the production application architecture.

The test classification is based on the behavior and infrastructure exercised, not merely on the name of the production class being tested.

### Test database setup

For a fresh local setup, create a dedicated database role for tests and make it the owner of `dovaryn_test`. Run the following commands as a PostgreSQL administrator, replacing the example password with a secure local value:

```sql
CREATE ROLE dovaryn_tester LOGIN PASSWORD 'replace-with-a-local-secret';
ALTER DATABASE dovaryn_test OWNER TO dovaryn_tester;
```

Flyway does not create schemas. Before the first test run, connect to `dovaryn_test` as a PostgreSQL administrator and provision them:

```sql
CREATE SCHEMA flyway AUTHORIZATION dovaryn_tester;
CREATE SCHEMA dovaryn_core AUTHORIZATION dovaryn_tester;
CREATE SCHEMA audit AUTHORIZATION dovaryn_tester;
CREATE SCHEMA operations AUTHORIZATION dovaryn_tester;
```

Create the application schema as `dovaryn_core`: V35 moves the objects into it and V37 renames it to `core`. V38 moves the audit objects into `audit`, and V39 creates the job history tables, reconciliation findings, and database-side job history controls in `operations`.

A test database that still keeps its Flyway history in `dovaryn_core` must be dropped and recreated.

Configure the test environment variables as follows, replacing the example password with the password configured for `dovaryn_tester`.

The commands below generate two independent Base64-encoded secrets for the current shell session: `AUDIT_TEST_HMAC_KEY` for audit username pseudonymization and `JWT_SECRET` for JWT signing. Each key contains 32 randomly generated bytes (256 bits). The keys must have different values and must never be reused across local, test, and production environments. To preserve the same test keys across sessions, store them in your IDE run configuration or local secret configuration. Never commit their values.

**Windows (PowerShell):**

```powershell
$env:DB_TEST_URL = "jdbc:" + "postgresql://localhost:5432/dovaryn_test"
$env:DB_TEST_USERNAME = "dovaryn_tester"
$env:DB_TEST_PASSWORD = ...

function New-Base64Secret {
    $bytes = [byte[]]::new(32)
    [System.Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
    return [Convert]::ToBase64String($bytes)
}

$env:AUDIT_TEST_HMAC_KEY = New-Base64Secret
$env:JWT_SECRET = New-Base64Secret
```

**Linux / macOS:**

```bash
DB_PROTOCOL="postgresql"
export DB_TEST_URL="jdbc:${DB_PROTOCOL}://localhost:5432/dovaryn_test"
export DB_TEST_USERNAME=dovaryn_tester
export DB_TEST_PASSWORD=...

export AUDIT_TEST_HMAC_KEY="$(openssl rand -base64 32)"
export JWT_SECRET="$(openssl rand -base64 32)"
```

The `test` profile uses `DB_TEST_USERNAME` and `DB_TEST_PASSWORD` for both the application datasource and Flyway. The role must be able to apply migrations and clean up integration-test fixtures. Do not use the runtime `dovaryn_api` credentials, whose production-style grants intentionally prohibit physical deletion from business tables and transaction history.

The GitHub Actions workflow uses a dedicated `dovaryn_tester` user and a separate `dovaryn_test` database. The `afterMigrate__apply_runtime_privileges.sql` privilege callback is not registered in the regular `test` profile, keeping test fixture permissions separate from local and production privileges. The dedicated least-privilege integration tests load it explicitly.

### Specialized database privilege tests

The runtime role's least-privilege grants are verified by the least-privilege smoke test suite (`*SmokeTests`), and application flows are exercised under that role by `RuntimePrivilegesEndToEndTests`.

Both tests use dedicated `PRIVILEGE_TEST_*` environment variables.

The least-privilege smoke test suite (`*SmokeTests`) does not start the Spring application context. Through `AbstractLeastPrivilegeSmokeTest`, it creates Flyway instances programmatically (with `filesystem:database/migration` and `filesystem:database/callback`) to migrate the privilege-test database once per JVM and validate the production privilege callback. It verifies that `dovaryn_api` can execute `core.trim_java(TEXT)` and `operations.delete_expired_job_executions(BIGINT)`, that `PUBLIC` cannot execute either function, that the runtime role cannot directly delete or truncate job history or modify `finished_at`, that the database rejects a cleanup retention below 14 days, that `trim_java(TEXT)` matches Java's `String.trim()` behavior for the tested character boundaries, and that the runtime role cannot directly execute the identity, ledger, or operations trigger functions.

`RuntimePrivilegesEndToEndTests` starts the full application with the datasource connected as `dovaryn_api` and Flyway as `dovaryn_migrator`. It also explicitly configures `flyway` as the Flyway default schema.

For local execution, create an empty `dovaryn_privilege_test` database. Run `scripts/db/bootstrap-roles.sql` as a PostgreSQL administrator against that database, then set the passwords for `dovaryn_migrator` and `dovaryn_api` to match the corresponding `PRIVILEGE_TEST_*` environment variables.

The tests apply the database migrations themselves. `dovaryn_api` has no direct `DELETE` privilege on job history, so the end-to-end test leaves its fixtures in the database, with identifiers unique per run.

> [!WARNING]
> Use a throwaway database for these tests.

Run the following commands from the repository root, in this order. The smoke test verifies the migrations from an empty database, so it must run before the end-to-end test, which leaves the database migrated.

**Windows (PowerShell):**

```powershell
$env:PRIVILEGE_TEST_DB_URL = "jdbc:"+ "postgresql://localhost:5432/dovaryn_privilege_test"
$env:PRIVILEGE_TEST_MIGRATOR_USER = "dovaryn_migrator"
$env:PRIVILEGE_TEST_MIGRATOR_PASSWORD = ...
$env:PRIVILEGE_TEST_APP_USER = "dovaryn_api"
$env:PRIVILEGE_TEST_APP_PASSWORD = ...

.\mvnw.cmd test "-Dtest=LeastPrivilegeSmokeTests"
.\mvnw.cmd test "-Dtest=RuntimePrivilegesEndToEndTests"
```

**Linux / macOS / Git Bash:**

```bash
PRIVILEGE_DB_PROTOCOL="postgresql"
export PRIVILEGE_TEST_DB_URL="jdbc:${PRIVILEGE_DB_PROTOCOL}://localhost:5432/dovaryn_privilege_test"
export PRIVILEGE_TEST_MIGRATOR_USER=dovaryn_migrator
export PRIVILEGE_TEST_MIGRATOR_PASSWORD=...
export PRIVILEGE_TEST_APP_USER=dovaryn_api
export PRIVILEGE_TEST_APP_PASSWORD=...

./mvnw test -Dtest=LeastPrivilegeSmokeTests
./mvnw test -Dtest=RuntimePrivilegesEndToEndTests
```

Use passwords configured specifically for this throwaway test database. Do not reuse production credentials.

`LegacyDatabaseUpgradeTests` validates the database upgrade path using dedicated legacy database fixtures. It applies V20–V34 first, then V35 and V36, then V37, V38, and V39, followed by the final privilege callback. It verifies the migration history, object ownership and placement, the existence of `core.trim_java(TEXT)`, the hardened `system_migration` identity, the operations job history objects and cleanup routine, all five validated constraints relevant to the reserved identity and credential policy (including the updated V11 and V15 constraints), the identity protection trigger, and the final runtime privileges. Before V37, it moves the history back to `dovaryn_core`, reruns `bootstrap-roles.sql`, and verifies that `move-flyway-history-to-metadata-schema.sql` relocates it unchanged and can be run again. After V37, it verifies that the script rejects history stored in `core`.

### Running the tests

**Windows (PowerShell):**

```powershell
.\mvnw.cmd verify
```

**Linux / macOS:**

```bash
./mvnw verify
```

Tests require a local PostgreSQL instance and the `DB_TEST_URL`, `DB_TEST_USERNAME`, `DB_TEST_PASSWORD`, `JWT_SECRET`, and `AUDIT_TEST_HMAC_KEY` environment variables. The `test` profile obtains its database connection details from these environment variables through `application-test.properties`.

### Test coverage

The test suite contains more than 1,000 test methods, including parameterized tests, and covers the following areas:

- **Service unit tests** using JUnit and Mockito for accounts, clients, persistence operations, transactions, daily yield processing, users, password changes, logout, JWTs, authentication, user details loading, address resolution, and address provider orchestration.
- **Daily yield processing tests** for scheduler batching, retries, per-account failure isolation, chronological catch-up, interrupted runs, asynchronous startup recovery, executor hand-off, and the default dedicated thread.
- **Transaction integration tests** (`integration/transaction`) against PostgreSQL, organized by domain:
  - **Constraints** (`constraints`): database integrity rules for transaction amounts, transfer codes, human and system actors, and append-only ledger operations.
  - **Concurrency** (`concurrency`): withdrawals that must not overdraw an account, deposits that must not be lost, mixed deposits and withdrawals, opposite transfers without deadlocks, multiple transfers into the same account, transfers constrained by available balance, concurrent daily yield processing, and account cancellation racing with deposits.
  - **Historical balance** (`balance`): start-of-day balance reconstruction, including rejection of the stored snapshot when a backdated yield was recorded after newer transactions.
  - **Daily yield** (`yield`): recovery of pending dates with compounded yields, and atomic persistence of the yield transaction and its audit event.
  - **Reconciliation** (`reconciliation`): balance snapshots after each operation, divergence between account balance and ledger, broken or corrupted balance chains, and operations job-history retention behavior, including database-assigned completion timestamps, immutable completed executions, the minimum retention period, cascading finding cleanup, and preservation of the latest successful execution per job.
  - **Query snapshots** (`snapshot`): stable pagination when transactions are inserted between page requests, including an initially empty history.
- **User integration tests** against PostgreSQL. `PasswordChangeTests` covers password changes, login using the new password, token revocation after password changes, validation failures, deactivated users, tokens remaining revoked after reactivation, and concurrent password changes. `UserDeactivationConcurrencyTests` verifies that concurrent administrator deactivations leave one active administrator and that simultaneous duplicate deactivations are idempotent. `UserRoleChangeConcurrencyTests` verifies that administrators demoting each other concurrently never leave the system without an active administrator, and covers self role change rejection, token revocation, and the audit event with the previous and new role.
- **Transaction idempotency tests** against PostgreSQL and unit tests. `IdempotencyIntegrationTests` covers repeated requests, replay of the original result, conflicts when a key is reused with different data, rollback behavior, and concurrent requests. `IdempotencyCleanupTests` verifies retention cleanup against PostgreSQL. `CleanupStartupRecoveryTests` verifies asynchronous startup scheduling, cleanup execution, and handling of unexpected failures.
- **System identity tests** (`SystemMigrationIdentityTests`) against PostgreSQL. They insert, update, and delete users directly through JDBC to verify that the database rejects HUMAN users without a password, SYSTEM users with a password, the reserved e-mail on another identity (including case variants and Java-trimmable characters at either end), setting a password on `system_migration`, changes to its ID, e-mail, role, username, or full name, reactivating it, changes to its user type or employee ID, deleting it, and a single update that changes the username, e-mail, role, and active flag together (which check constraints alone would not catch). They also verify that valid HUMAN and SYSTEM users are accepted and that JPA loads `system_migration` without a password. Tests that reset users use `UserTestCleaner.deleteHumanUsers()`, which preserves the technical SYSTEM user.
- **Database tests** (`DatabaseLockTimeoutTests`) for lock timeouts applied to pooled connections and the maximum balance constraint. `ReservedUsernameConstraintTests` verifies that PostgreSQL rejects the reserved username regardless of case and Java-trimmable characters at either end, including leading tabs and trailing newlines, while accepting names that merely contain the reserved term.
- **Specification integration tests** (`AccountSpecificationsTests`) against PostgreSQL. They cover the isolation of a client's accounts from other clients, filters by type and status and their combination, page counts, and sorting by `type` on the joined-inheritance `Account` entity.
- **Security tests** for JWT generation and validation, secret and issuer validation, token expiration, credential version, malformed version claims, public routes, token validation, method security, Actuator access, public liveness and readiness probes, correlation IDs on error responses, and the authentication entry point.
- **Login rate-limiting tests** at three levels. Unit tests for the protection service cover IP token consumption and refill, malformed IPs, attempt counting per username and IP and per username, lock expiry without extension, window reset, successful-login reset, attempt cancellation, isolation between IPs and users, `Retry-After` rounding, metrics, and parallel requests that must not exceed the limit. Unit tests for `AuthenticationService`, the global exception handler, and `LoginRateLimitProperties` cover the rejection path, the `429` response with `Retry-After`, and configuration validation. `AuthenticationControllerTests` exercises the limits end to end against PostgreSQL, including that a legitimate user can still sign in from another IP while an attacker's IP is locked, and that a login attempt as the passwordless, inactive `system_migration` user is rejected with the same generic invalid-credentials `401` as any other failure.
- **Controller tests** using `MockMvc` for clients, accounts, the accounts of a client, transactions, and authentication. They include account number and digit validation, transaction lookup by public transaction code, invalid UUID handling, password changes, and logout with token revocation.
- **Provider client tests** for ViaCEP and Brasil API using a local HTTP server. These cover response mapping, postal codes not found, invalid responses, error statuses, timeouts, and unreachable providers.
- **JSON coercion tests** that import `JacksonConfig` into a controller test slice and verify that wrongly typed fields are rejected.
- **Validation tests** for CPF, account numbers, account digits, password size in bytes, password complexity (including passwords containing line breaks), and reserved usernames.
- **Correlation ID filter tests** for ID generation, reuse, lowercase normalization, rejection of non-canonical values, and MDC cleanup.
- **Other unit tests** for the global exception handler, database constraint mapping, pagination tie-breakers, and the administrator bootstrap runner.
- **Application infrastructure integration tests** (`ApplicationExecutorTests`) for executor bean configuration and thread naming.

The tests use the `test` Spring profile and the `dovaryn_test` database. They do not use an in-memory substitute for PostgreSQL.
