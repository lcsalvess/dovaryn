-- ============================================================
-- Dovaryn database role and schema bootstrap
-- ============================================================
-- Provision the runtime and migration roles for the currently
-- connected application database.
--
-- Run as a PostgreSQL administrator after creating the
-- application database.
--
-- Automated tests should use their dedicated test database
-- role and test setup.
--
-- For existing installations, legacy roles are renamed in place:
--   banking_app      -> dovaryn_api
--   banking_migrator -> dovaryn_migrator
--
-- Renaming preserves role ownership and grants because PostgreSQL
-- retains the role identity. If both names of a pair already exist,
-- this script aborts instead of attempting to merge permissions.
--
-- The application schema is provisioned as dovaryn_core before V37
-- and retained as core after V37. The script recognizes either name
-- and aborts if both exist, avoiding an accidental empty schema.
--
-- Passwords are intentionally not stored in this script.

DO
$$
    BEGIN
        -- Runtime role: migrate the legacy name or create the new role.
        IF EXISTS (SELECT 1
                   FROM pg_catalog.pg_roles
                   WHERE rolname = 'banking_app') THEN
            IF EXISTS (SELECT 1
                       FROM pg_catalog.pg_roles
                       WHERE rolname = 'dovaryn_api') THEN
                RAISE EXCEPTION
                    'Both banking_app and dovaryn_api roles exist. Resolve the role conflict manually before running this script.';
            END IF;

            ALTER ROLE banking_app RENAME TO dovaryn_api;
        ELSIF NOT EXISTS (SELECT 1
                          FROM pg_catalog.pg_roles
                          WHERE rolname = 'dovaryn_api') THEN
            CREATE ROLE dovaryn_api LOGIN;
        END IF;

        -- Migration role: migrate the legacy name or create the new role.
        IF EXISTS (SELECT 1
                   FROM pg_catalog.pg_roles
                   WHERE rolname = 'banking_migrator') THEN
            IF EXISTS (SELECT 1
                       FROM pg_catalog.pg_roles
                       WHERE rolname = 'dovaryn_migrator') THEN
                RAISE EXCEPTION
                    'Both banking_migrator and dovaryn_migrator roles exist. Resolve the role conflict manually before running this script.';
            END IF;

            ALTER ROLE banking_migrator RENAME TO dovaryn_migrator;
        ELSIF NOT EXISTS (SELECT 1
                          FROM pg_catalog.pg_roles
                          WHERE rolname = 'dovaryn_migrator') THEN
            CREATE ROLE dovaryn_migrator LOGIN;
        END IF;
    END
$$;

-- ============================================================
-- Role security attributes
-- ============================================================

-- Neither account may administer the cluster or bypass RLS.
ALTER ROLE dovaryn_api
    WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;

ALTER ROLE dovaryn_migrator
    WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;

-- ============================================================
-- Global default privileges
-- ============================================================

-- PostgreSQL grants EXECUTE on newly created functions to PUBLIC by default.
-- Disable this global default for routines created by the migration role.
--
-- This is a global default privilege because a schema-scoped REVOKE cannot
-- cancel PostgreSQL's built-in global EXECUTE grant to PUBLIC.
ALTER DEFAULT PRIVILEGES FOR ROLE dovaryn_migrator
    REVOKE EXECUTE ON FUNCTIONS
    FROM PUBLIC, dovaryn_api;

-- ============================================================
-- Database connection privileges
-- ============================================================

-- Grant connection privileges for the currently connected database.
DO
$$
    BEGIN
        EXECUTE format(
                'GRANT CONNECT ON DATABASE %I TO dovaryn_api, dovaryn_migrator',
                current_database()
                );
    END
$$;

-- ============================================================
-- Dedicated application schema
-- ============================================================

-- Before V37, the application schema is dovaryn_core.
-- After V37, the same schema is named core.
-- Never create a second schema when one of these already exists.
DO
$$
    DECLARE
        application_schema    TEXT;
        legacy_schema_exists  BOOLEAN;
        current_schema_exists BOOLEAN;
    BEGIN
        SELECT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace
                       WHERE nspname = 'dovaryn_core')
        INTO legacy_schema_exists;

        SELECT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace
                       WHERE nspname = 'core')
        INTO current_schema_exists;

        IF legacy_schema_exists AND current_schema_exists THEN
            RAISE EXCEPTION
                'Both dovaryn_core and core schemas exist. Manual reconciliation is required.';

        ELSIF legacy_schema_exists THEN
            application_schema := 'dovaryn_core';

        ELSIF current_schema_exists THEN
            IF pg_catalog.to_regclass(
                    'flyway.flyway_schema_history'
               ) IS NULL THEN
                RAISE EXCEPTION
                    'Schema core exists without the dedicated Flyway history. Manual reconciliation is required.';
            END IF;

            -- Never read a migrator-controlled view or foreign table as
            -- administrator: lock the relation first, then validate its kind.
            LOCK TABLE flyway.flyway_schema_history
                IN ACCESS SHARE MODE;

            IF NOT EXISTS (SELECT 1
                           FROM pg_catalog.pg_class
                           WHERE oid = pg_catalog.to_regclass('flyway.flyway_schema_history')
                             AND relkind = 'r') THEN
                RAISE EXCEPTION
                    'flyway.flyway_schema_history must be an ordinary table.';
            END IF;

            IF NOT EXISTS (SELECT 1
                           FROM flyway.flyway_schema_history
                           WHERE version = '37'
                             AND type = 'SQL'
                             AND success) THEN
                RAISE EXCEPTION
                    'Schema core exists without a successful V37 migration. Manual reconciliation is required.';
            END IF;

            application_schema := 'core';

        ELSE
            application_schema := 'dovaryn_core';

            EXECUTE format(
                    'CREATE SCHEMA %I AUTHORIZATION %I',
                    application_schema,
                    'dovaryn_migrator'
                    );
        END IF;

        EXECUTE format(
                'ALTER SCHEMA %I OWNER TO %I',
                application_schema,
                'dovaryn_migrator'
                );

        -- Remove any schema privileges inherited through PUBLIC.
        EXECUTE format(
                'REVOKE ALL ON SCHEMA %I FROM PUBLIC',
                application_schema
                );

        -- Runtime can resolve application objects but cannot create schema objects.
        EXECUTE format(
                'GRANT USAGE ON SCHEMA %I TO %I',
                application_schema,
                'dovaryn_api'
                );

        EXECUTE format(
                'REVOKE CREATE ON SCHEMA %I FROM %I',
                application_schema,
                'dovaryn_api'
                );

        -- Flyway requires permission to create and alter application objects.
        EXECUTE format(
                'GRANT USAGE, CREATE ON SCHEMA %I TO %I',
                application_schema,
                'dovaryn_migrator'
                );
    END
$$;

-- ============================================================
-- Dedicated audit schema
-- ============================================================

-- V38 moves the audit objects from core into this schema.
CREATE SCHEMA IF NOT EXISTS audit
    AUTHORIZATION dovaryn_migrator;

ALTER SCHEMA audit
    OWNER TO dovaryn_migrator;

REVOKE ALL ON SCHEMA audit
    FROM PUBLIC, dovaryn_api;

-- Runtime can resolve audit objects but cannot create schema objects.
GRANT USAGE ON SCHEMA audit
    TO dovaryn_api;

GRANT USAGE, CREATE ON SCHEMA audit
    TO dovaryn_migrator;

-- ============================================================
-- Dedicated operations schema
-- ============================================================

-- V39 creates the job execution history in this schema.
CREATE SCHEMA IF NOT EXISTS operations
    AUTHORIZATION dovaryn_migrator;

ALTER SCHEMA operations
    OWNER TO dovaryn_migrator;

REVOKE ALL ON SCHEMA operations
    FROM PUBLIC, dovaryn_api;

-- Runtime can resolve operations objects but cannot create schema objects.
GRANT USAGE ON SCHEMA operations
    TO dovaryn_api;

GRANT USAGE, CREATE ON SCHEMA operations
    TO dovaryn_migrator;

-- ============================================================
-- Dedicated Flyway metadata schema
-- ============================================================

CREATE SCHEMA IF NOT EXISTS flyway
    AUTHORIZATION dovaryn_migrator;

ALTER SCHEMA flyway
    OWNER TO dovaryn_migrator;

-- Migration metadata must not be accessible to the runtime role or PUBLIC.
REVOKE ALL ON SCHEMA flyway
    FROM PUBLIC, dovaryn_api;

-- Only the migration role manages Flyway metadata.
GRANT USAGE, CREATE ON SCHEMA flyway
    TO dovaryn_migrator;

-- ============================================================
-- Restricted administrative privilege helper
-- ============================================================

BEGIN;

-- This schema contains narrowly scoped administrative functions.
-- Its owner is the administrator executing this bootstrap script.
CREATE SCHEMA IF NOT EXISTS dovaryn_admin
    AUTHORIZATION CURRENT_USER;

ALTER SCHEMA dovaryn_admin
    OWNER TO CURRENT_USER;

-- The migration role may access the schema but cannot create objects.
-- The runtime role and PUBLIC receive no access.
REVOKE ALL ON SCHEMA dovaryn_admin
    FROM PUBLIC, dovaryn_api, dovaryn_migrator;

GRANT USAGE ON SCHEMA dovaryn_admin
    TO dovaryn_migrator;

-- This function closes the migrator's temporary access to public.
-- It must be owned by an administrator with sufficient authority
-- to revoke CREATE on schema public.
CREATE OR REPLACE FUNCTION dovaryn_admin.revoke_migrator_create_on_public()
    RETURNS VOID
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
AS
$$
BEGIN
    -- Only the migration login may request this operation.
    IF session_user <> 'dovaryn_migrator' THEN
        RAISE EXCEPTION
            'This function can only be invoked by dovaryn_migrator.';
    END IF;

    IF pg_catalog.to_regclass('flyway.flyway_schema_history') IS NULL THEN
        RAISE EXCEPTION
            'Flyway history was not found in flyway.';
    END IF;

    -- The migrator controls this relation and this function runs with
    -- administrator privileges: lock it, then make sure it is a plain table,
    -- so that reading it cannot execute migrator-defined code.
    LOCK TABLE flyway.flyway_schema_history
        IN ACCESS SHARE MODE;

    IF NOT EXISTS (SELECT 1
                   FROM pg_catalog.pg_class
                   WHERE oid = pg_catalog.to_regclass('flyway.flyway_schema_history')
                     AND relkind = 'r') THEN
        RAISE EXCEPTION
            'flyway.flyway_schema_history must be an ordinary table.';
    END IF;

    IF NOT EXISTS (SELECT 1
                   FROM flyway.flyway_schema_history
                   WHERE version = '35'
                     AND type = 'SQL'
                     AND success) THEN
        RAISE EXCEPTION
            'Cannot finalize legacy schema access before V35.';
    END IF;

    -- Execute with the privileges of the function owner.
    REVOKE CREATE ON SCHEMA public
        FROM dovaryn_migrator;

    -- Fail if any effective CREATE privilege remains.
    IF pg_catalog.has_schema_privilege(
            'dovaryn_migrator',
            'public',
            'CREATE'
       ) THEN
        RAISE EXCEPTION
            'dovaryn_migrator still has CREATE on public.';
    END IF;
END;
$$;

-- Explicitly ensure that the function belongs to the administrator.
    ALTER FUNCTION dovaryn_admin.revoke_migrator_create_on_public()
    OWNER TO CURRENT_USER;

-- Functions grant EXECUTE to PUBLIC by default.
-- Restrict execution to the migration role.
REVOKE ALL PRIVILEGES
    ON FUNCTION dovaryn_admin.revoke_migrator_create_on_public()
    FROM PUBLIC, dovaryn_api, dovaryn_migrator;

GRANT EXECUTE
    ON FUNCTION dovaryn_admin.revoke_migrator_create_on_public()
    TO dovaryn_migrator;

-- This function performs the one-time application schema rename in V37.
-- It runs with the administrator's privileges, so dovaryn_migrator does
-- not need permanent CREATE privilege on the database.
CREATE OR REPLACE FUNCTION dovaryn_admin.rename_core_schema()
    RETURNS VOID
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
AS
$$
DECLARE
    migrator_oid      OID;
    core_owner_oid    OID;
    flyway_owner_oid  OID;
    history_owner_oid OID;
    history_relkind   TEXT;
BEGIN
    -- Only the migration login may request this operation.
    IF session_user <> 'dovaryn_migrator' THEN
        RAISE EXCEPTION
            'This function can only be invoked by dovaryn_migrator.';
    END IF;

    SELECT oid
    INTO migrator_oid
    FROM pg_catalog.pg_roles
    WHERE rolname = 'dovaryn_migrator';

    IF migrator_oid IS NULL THEN
        RAISE EXCEPTION
            'Required database role dovaryn_migrator does not exist.';
    END IF;

    -- The source schema must exist and belong to the migration role.
    SELECT nspowner
    INTO core_owner_oid
    FROM pg_catalog.pg_namespace
    WHERE nspname = 'dovaryn_core';

    IF core_owner_oid IS NULL THEN
        RAISE EXCEPTION
            'Application schema dovaryn_core does not exist.';
    END IF;

    IF core_owner_oid <> migrator_oid THEN
        RAISE EXCEPTION
            'Schema dovaryn_core must be owned by dovaryn_migrator.';
    END IF;

    -- The administrative function owner must be able to act as the
    -- schema owner and must have CREATE on the current database.
    -- A superuser satisfies both requirements.
    IF NOT pg_catalog.pg_has_role(
                    current_user,
                    core_owner_oid,
                    'USAGE'
           ) OR NOT pg_catalog.has_database_privilege(
                    current_user,
                    current_database(),
                    'CREATE'
                    ) THEN
        RAISE EXCEPTION
            'The owner of this administrative function must be able to act as dovaryn_migrator and have CREATE on the current database.';
    END IF;

    -- Refuse to overwrite or merge with an existing destination schema.
    IF EXISTS (SELECT 1
               FROM pg_catalog.pg_namespace
               WHERE nspname = 'core') THEN
        RAISE EXCEPTION
            'Target schema core already exists. Manual reconciliation is required.';
    END IF;

    -- Validate the dedicated Flyway metadata schema.
    SELECT nspowner
    INTO flyway_owner_oid
    FROM pg_catalog.pg_namespace
    WHERE nspname = 'flyway';

    IF flyway_owner_oid IS DISTINCT FROM migrator_oid THEN
        RAISE EXCEPTION
            'Flyway schema must be owned by dovaryn_migrator.';
    END IF;

    IF pg_catalog.to_regclass('flyway.flyway_schema_history') IS NULL THEN
        RAISE EXCEPTION
            'Flyway history was not found in flyway.';
    END IF;

    -- Lock before validating, so the relation cannot be swapped between
    -- the checks and the reads below.
    LOCK TABLE flyway.flyway_schema_history
        IN ACCESS SHARE MODE;

    -- Validate the history table before reading it.
    SELECT c.relowner, c.relkind::TEXT
    INTO history_owner_oid, history_relkind
    FROM pg_catalog.pg_class AS c
             JOIN pg_catalog.pg_namespace AS n
                  ON n.oid = c.relnamespace
    WHERE n.nspname = 'flyway'
      AND c.relname = 'flyway_schema_history';

    IF history_relkind IS DISTINCT FROM 'r' THEN
        RAISE EXCEPTION
            'Flyway history must exist as an ordinary table.';
    END IF;

    IF history_owner_oid IS DISTINCT FROM migrator_oid THEN
        RAISE EXCEPTION
            'Flyway history must be owned by dovaryn_migrator.';
    END IF;

    -- V35 and V36 must already have completed successfully.
    IF NOT EXISTS (SELECT 1
                   FROM flyway.flyway_schema_history
                   WHERE version = '35'
                     AND type = 'SQL'
                     AND success) THEN
        RAISE EXCEPTION
            'A successful V35 migration is required before renaming the application schema.';
    END IF;

    IF NOT EXISTS (SELECT 1
                   FROM flyway.flyway_schema_history
                   WHERE version = '36'
                     AND type = 'SQL'
                     AND success) THEN
        RAISE EXCEPTION
            'A successful V36 migration is required before renaming the application schema.';
    END IF;

    -- All managed application relations and routines must belong
    -- to the migration role before the schema is renamed.
    IF EXISTS (SELECT 1
               FROM pg_catalog.pg_class AS c
                        JOIN pg_catalog.pg_namespace AS n
                             ON n.oid = c.relnamespace
               WHERE n.nspname = 'dovaryn_core'
                 AND c.relkind IN ('r', 'p', 'v', 'm', 'f', 'S')
                 AND c.relowner <> migrator_oid) OR EXISTS (SELECT 1
                                                            FROM pg_catalog.pg_proc AS p
                                                                     JOIN pg_catalog.pg_namespace AS n
                                                                          ON n.oid = p.pronamespace
                                                            WHERE n.nspname = 'dovaryn_core'
                                                              AND p.proowner <> migrator_oid) THEN
        RAISE EXCEPTION
            'All application relations and routines must be owned by dovaryn_migrator.';
    END IF;

    -- Rename the existing schema, preserving its objects and ACLs.
    EXECUTE 'ALTER SCHEMA dovaryn_core RENAME TO core';

    -- Verify the resulting schema ownership and runtime access.
    IF NOT EXISTS (SELECT 1
                   FROM pg_catalog.pg_namespace
                   WHERE nspname = 'core'
                     AND nspowner = migrator_oid) OR EXISTS (SELECT 1
                                                             FROM pg_catalog.pg_namespace
                                                             WHERE nspname = 'dovaryn_core') THEN
        RAISE EXCEPTION
            'Application schema rename verification failed.';
    END IF;

    IF NOT pg_catalog.has_schema_privilege(
            'dovaryn_api',
            'core',
            'USAGE'
           ) OR pg_catalog.has_schema_privilege(
               'dovaryn_api',
               'core',
               'CREATE'
                ) THEN
        RAISE EXCEPTION
            'Runtime privileges were not preserved correctly by the schema rename.';
    END IF;
END;
$$;

-- Keep the function under the administrative owner.
    ALTER FUNCTION dovaryn_admin.rename_core_schema()
    OWNER TO CURRENT_USER;

-- Only the migration role may invoke the controlled rename.
REVOKE ALL PRIVILEGES
    ON FUNCTION dovaryn_admin.rename_core_schema()
    FROM PUBLIC, dovaryn_api, dovaryn_migrator;

GRANT EXECUTE
    ON FUNCTION dovaryn_admin.rename_core_schema()
    TO dovaryn_migrator;

-- The rename helper has no use after V37. Drop it so that no unnecessary
-- SECURITY DEFINER function remains installed.
DO
$$
    BEGIN
        IF EXISTS (SELECT 1
                   FROM pg_catalog.pg_namespace
                   WHERE nspname = 'core') THEN
            DROP FUNCTION dovaryn_admin.rename_core_schema();
        END IF;
    END
$$;

COMMIT;

-- ============================================================
-- Legacy schema access during migration transition
-- ============================================================

-- Historical migrations V1-V34 still create or reference objects in public.
-- The migrator needs temporary CREATE access until V35 has been
-- successfully applied.
--
-- Once V35 is recorded, rerunning this script revokes that access.
-- The afterMigrate callback also revokes it when it succeeds.
--
-- The Flyway history table may currently reside in:
--   - flyway: dedicated metadata schema;
--   - dovaryn_core: legacy application schema before V37;
--   - public: legacy location before schema preparation.
--
-- Multiple history tables, or a history table stored in core,
-- indicate an inconsistent database state and require
-- manual reconciliation.
--

DO
$$
    DECLARE
        history_schema      TEXT;
        history_count       BIGINT;
        migration_completed BOOLEAN := FALSE;
    BEGIN
        -- Locate the single authoritative Flyway history table.
        SELECT count(*), min(schema_name)
        INTO history_count, history_schema
        FROM (VALUES ('flyway'),
                     ('dovaryn_core'),
                     ('core'),
                     ('public')) AS candidates(schema_name)
        WHERE to_regclass(
                      format(
                              '%I.flyway_schema_history',
                              schema_name
                      )
              ) IS NOT NULL;

        IF history_count > 1 THEN
            RAISE EXCEPTION
                'Multiple Flyway history tables were found. Manual reconciliation is required.';
        END IF;

        IF history_count = 1 THEN
            -- Never read a migrator-controlled view or foreign table as administrator.
            EXECUTE format(
                    'LOCK TABLE %I.flyway_schema_history IN ACCESS SHARE MODE',
                    history_schema
                    );

            IF NOT EXISTS (SELECT 1
                           FROM pg_catalog.pg_class
                           WHERE oid = to_regclass(
                                   format('%I.flyway_schema_history', history_schema)
                                       )
                             AND relkind = 'r') THEN
                RAISE EXCEPTION
                    'Flyway history in schema % must be an ordinary table.',
                    history_schema;
            END IF;

            EXECUTE format(
                    'SELECT EXISTS (
                        SELECT 1
                        FROM %I.flyway_schema_history
                        WHERE version = %L
                          AND type = ''SQL''
                          AND success
                    )',
                    history_schema,
                    '35'
                    )
                INTO migration_completed;
        END IF;

        -- Neither the runtime role nor PUBLIC may create objects in public.
        REVOKE CREATE ON SCHEMA public
            FROM dovaryn_api, PUBLIC;

        IF migration_completed THEN
            -- V35 is complete: close the migrator's legacy schema access.
            REVOKE CREATE ON SCHEMA public
                FROM dovaryn_migrator;
        ELSE
            -- V1-V34 may still need to create or modify legacy objects.
            GRANT USAGE, CREATE ON SCHEMA public
                TO dovaryn_migrator;
        END IF;

        -- Verify that the migration role is closed out of public after V35.
        IF migration_completed
            AND pg_catalog.has_schema_privilege(
                   'dovaryn_migrator',
                   'public',
                   'CREATE'
                ) THEN
            RAISE EXCEPTION
                'dovaryn_migrator still has CREATE privilege on public after V35.';
        END IF;
    END
$$;
