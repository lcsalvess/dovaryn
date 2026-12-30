-- ============================================================================
-- Relocate Flyway history for databases that have already applied V35 or later.
--
-- Preconditions:
--   1. Take and verify a restorable database backup before execution.
--   2. Stop the Dovaryn application and all Flyway migration processes.
--   3. Run as a PostgreSQL superuser after scripts/db/bootstrap-roles.sql.
--   4. The database must have successfully applied V35 or a later migration.
--      If the application schema is core, V37 must also have succeeded.
--   5. Exactly one application schema must exist:
--      dovaryn_core (before V37) or core (after V37).
--      It must be owned by dovaryn_migrator.
--   6. The flyway schema must exist and be owned by dovaryn_migrator.
--   7. dovaryn_migrator must own the existing Flyway history table.
--
-- The supported application schema names are:
--   - dovaryn_core: databases migrated through V36.
--   - core: databases migrated through V37 or later.
--
-- The supported history locations are:
--   - flyway.flyway_schema_history
--   - dovaryn_core.flyway_schema_history, only before V37
--
-- History inside core is rejected: V37 requires it to already be in flyway,
-- and bootstrap-roles.sql does not accept that state.
--
-- The destination is flyway.flyway_schema_history.
-- If the history is already in flyway, the script is idempotent and only
-- reapplies and verifies the metadata access policy.
--
-- The script moves the existing table. It does not recreate it, rewrite rows,
-- or alter migration versions, checksums, timestamps, or execution history.
-- Application objects are not modified.
--
-- It also disables PostgreSQL's global default EXECUTE grant for future
-- functions/procedures created by dovaryn_migrator in this database. This is
-- intentional: PostgreSQL cannot revoke that built-in global default only
-- for one schema.
--
-- Do not run this script against dovaryn_test or dovaryn_privilege_test.
-- This script is not the pre-V35 preparation path; use
-- prepare-existing-schema.sql for databases from V19 through V34.
-- ============================================================================

BEGIN;

SET LOCAL lock_timeout = '5s';
SET LOCAL search_path = pg_catalog;

DO
$relocate_post_v35_flyway_history$
    DECLARE
        v_application_schema_count     BIGINT;
        v_application_schema           TEXT;
        v_history_count                BIGINT;
        v_history_schema               TEXT;
        v_history_relkind              TEXT;
        v_history_owner                TEXT;
        v_v35_success                  BOOLEAN;
        v_v37_success                  BOOLEAN;
        v_api_has_schema_privileges    BOOLEAN;
        v_public_has_schema_privileges BOOLEAN;
        v_api_has_table_privileges     BOOLEAN;
        v_public_has_table_privileges  BOOLEAN;
    BEGIN
        -- Prevent accidental execution against automated test databases.
        IF pg_catalog.current_database() IN (
                                             'dovaryn_test',
                                             'dovaryn_privilege_test'
            ) THEN
            RAISE EXCEPTION
                'Post-V35 Flyway history relocation must not run against test database %.',
                pg_catalog.current_database();
        END IF;

        -- This operational script deliberately requires superuser privileges.
        -- That avoids partial execution when ownership or default ACL changes
        -- would otherwise require additional role membership or privileges.
        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_roles AS r
                       WHERE r.rolname = CURRENT_USER
                         AND r.rolsuper) THEN
            RAISE EXCEPTION
                'Run move-flyway-history-to-metadata-schema.sql as a PostgreSQL superuser; current role is %.',
                CURRENT_USER;
        END IF;

        -- Validate the expected roles before changing anything.
        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_roles
                       WHERE rolname = 'dovaryn_migrator') THEN
            RAISE EXCEPTION
                'Required role dovaryn_migrator does not exist.';
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_roles
                       WHERE rolname = 'dovaryn_api') THEN
            RAISE EXCEPTION
                'Required role dovaryn_api does not exist.';
        END IF;

        -- Exactly one application schema must exist:
        -- dovaryn_core before V37, or core after V37.
        SELECT pg_catalog.count(*),
               pg_catalog.min(namespace.nspname)
        INTO
            v_application_schema_count,
            v_application_schema
        FROM pg_catalog.pg_namespace AS namespace
        WHERE namespace.nspname IN ('dovaryn_core', 'core');

        IF v_application_schema_count <> 1 THEN
            RAISE EXCEPTION
                'Exactly one application schema (dovaryn_core or core) must exist; found %.',
                v_application_schema_count;
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace AS namespace
                       WHERE namespace.nspname = v_application_schema
                         AND pg_catalog.pg_get_userbyid(namespace.nspowner)
                           = 'dovaryn_migrator') THEN
            RAISE EXCEPTION
                'Application schema % must be owned by dovaryn_migrator.',
                v_application_schema;
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace AS namespace
                       WHERE namespace.nspname = 'flyway'
                         AND pg_catalog.pg_get_userbyid(namespace.nspowner)
                           = 'dovaryn_migrator') THEN
            RAISE EXCEPTION
                'Schema flyway must exist and be owned by dovaryn_migrator. Run bootstrap-roles.sql first.';
        END IF;

        -- Find every non-system relation using the Flyway history table name.
        -- Exactly one relation must exist, and it must be in flyway or, only
        -- before V37, in dovaryn_core. Any other location is rejected.
        SELECT pg_catalog.count(*),
               pg_catalog.min(namespace.nspname)
        INTO
            v_history_count,
            v_history_schema
        FROM pg_catalog.pg_class AS relation
                 JOIN pg_catalog.pg_namespace AS namespace
                      ON namespace.oid = relation.relnamespace
        WHERE relation.relname = 'flyway_schema_history'
          AND relation.relkind IN ('r', 'p', 'v', 'm', 'f')
          AND namespace.nspname <> 'information_schema'
          AND pg_catalog.left(namespace.nspname, 3) <> 'pg_';

        IF v_history_count = 0 THEN
            RAISE EXCEPTION
                'Flyway history table was not found. Application schema: %.',
                v_application_schema;
        END IF;

        IF v_history_count > 1 THEN
            RAISE EXCEPTION
                'Found % relations named flyway_schema_history. Exactly one is required.',
                v_history_count;
        END IF;

        IF v_history_schema <> 'flyway'
            AND NOT (v_application_schema = 'dovaryn_core'
                AND v_history_schema = 'dovaryn_core') THEN
            RAISE EXCEPTION
                'Unsupported Flyway history location: schema % (application schema %). Expected flyway, or dovaryn_core before V37.',
                v_history_schema,
                v_application_schema;
        END IF;

        SELECT relation.relkind::TEXT,
               pg_catalog.pg_get_userbyid(relation.relowner)
        INTO
            v_history_relkind,
            v_history_owner
        FROM pg_catalog.pg_class AS relation
                 JOIN pg_catalog.pg_namespace AS namespace
                      ON namespace.oid = relation.relnamespace
        WHERE namespace.nspname = v_history_schema
          AND relation.relname = 'flyway_schema_history';

        IF v_history_relkind IS DISTINCT FROM 'r' THEN
            RAISE EXCEPTION
                'Expected an ordinary Flyway history table; found relkind %.',
                v_history_relkind;
        END IF;

        IF v_history_owner IS DISTINCT FROM 'dovaryn_migrator' THEN
            RAISE EXCEPTION
                'Flyway history table must be owned by dovaryn_migrator; current owner is %.',
                v_history_owner;
        END IF;

        -- Serialize the relocation with any concurrent access to the metadata.
        -- The caller must still stop the application and migration processes.
        EXECUTE pg_catalog.format(
                'LOCK TABLE %I.flyway_schema_history IN ACCESS EXCLUSIVE MODE',
                v_history_schema
                );

        -- This path is valid only after V35 has been successfully recorded
        -- as a SQL migration.
        EXECUTE pg_catalog.format(
                'SELECT EXISTS (
                    SELECT 1
                    FROM %I.flyway_schema_history
                    WHERE version = $1
                      AND type = ''SQL''
                      AND success
                )',
                v_history_schema
                )
            INTO v_v35_success
            USING '35';

        IF NOT COALESCE(v_v35_success, FALSE) THEN
            RAISE EXCEPTION
                'A successful V35 SQL migration is required before post-V35 history relocation.';
        END IF;

        -- A database using the renamed application schema must have
        -- successfully recorded V37 as a SQL migration. This prevents
        -- accepting a manually renamed or otherwise inconsistent schema.
        IF v_application_schema = 'core' THEN
            EXECUTE pg_catalog.format(
                    'SELECT EXISTS (
                        SELECT 1
                        FROM %I.flyway_schema_history
                        WHERE version = $1
                          AND type = ''SQL''
                          AND success
                    )',
                    v_history_schema
                    )
                INTO v_v37_success
                USING '37';

            IF NOT COALESCE(v_v37_success, FALSE) THEN
                RAISE EXCEPTION
                    'A successful V37 SQL migration is required when the application schema is core.';
            END IF;
        END IF;

        -- Move the original table. Its rows, checksums, indexes, and ownership
        -- remain attached to the existing table; no replacement is created.
        IF v_history_schema <> 'flyway' THEN
            EXECUTE pg_catalog.format(
                    'ALTER TABLE %I.flyway_schema_history SET SCHEMA flyway',
                    v_history_schema
                    );
        END IF;

        -- Reapply the dedicated metadata schema policy.
        REVOKE ALL PRIVILEGES ON SCHEMA flyway
            FROM PUBLIC, dovaryn_api;

        GRANT USAGE, CREATE ON SCHEMA flyway
            TO dovaryn_migrator;

        REVOKE ALL PRIVILEGES ON ALL TABLES IN SCHEMA flyway
            FROM PUBLIC, dovaryn_api;

        REVOKE ALL PRIVILEGES ON ALL SEQUENCES IN SCHEMA flyway
            FROM PUBLIC, dovaryn_api;

        REVOKE EXECUTE ON ALL FUNCTIONS IN SCHEMA flyway
            FROM PUBLIC, dovaryn_api;

        -- PostgreSQL grants EXECUTE on new functions/procedures to PUBLIC by
        -- default. A schema-scoped REVOKE cannot cancel this global default.
        -- Revoke it globally for future routines created by dovaryn_migrator.
        ALTER DEFAULT PRIVILEGES FOR ROLE dovaryn_migrator
            REVOKE EXECUTE ON FUNCTIONS
            FROM PUBLIC, dovaryn_api;

        -- Verify the table is now in exactly the intended location.
        IF pg_catalog.to_regclass('flyway.flyway_schema_history') IS NULL THEN
            RAISE EXCEPTION
                'Flyway history table is missing from flyway after relocation.';
        END IF;

        IF pg_catalog.to_regclass('dovaryn_core.flyway_schema_history') IS NOT NULL
            OR pg_catalog.to_regclass('core.flyway_schema_history') IS NOT NULL
            OR pg_catalog.to_regclass('public.flyway_schema_history') IS NOT NULL THEN
            RAISE EXCEPTION
                'Flyway history must not remain in dovaryn_core, core or public.';
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_class AS relation
                                JOIN pg_catalog.pg_namespace AS namespace
                                     ON namespace.oid = relation.relnamespace
                       WHERE namespace.nspname = 'flyway'
                         AND relation.relname = 'flyway_schema_history'
                         AND relation.relkind = 'r'
                         AND pg_catalog.pg_get_userbyid(relation.relowner)
                           = 'dovaryn_migrator') THEN
            RAISE EXCEPTION
                'flyway.flyway_schema_history must be an ordinary table owned by dovaryn_migrator.';
        END IF;

        -- Verify effective schema privileges, including inherited role grants.
        v_api_has_schema_privileges :=
                pg_catalog.has_schema_privilege(
                        'dovaryn_api',
                        'flyway',
                        'USAGE'
                )
                    OR pg_catalog.has_schema_privilege(
                        'dovaryn_api',
                        'flyway',
                        'CREATE'
                       );

        IF v_api_has_schema_privileges THEN
            RAISE EXCEPTION
                'dovaryn_api must not have USAGE or CREATE on schema flyway.';
        END IF;

        v_public_has_schema_privileges :=
                pg_catalog.has_schema_privilege(
                        'public',
                        'flyway',
                        'USAGE'
                )
                    OR pg_catalog.has_schema_privilege(
                        'public',
                        'flyway',
                        'CREATE'
                       );

        IF v_public_has_schema_privileges THEN
            RAISE EXCEPTION
                'PUBLIC must not have USAGE or CREATE on schema flyway.';
        END IF;

        IF NOT pg_catalog.has_schema_privilege(
                'dovaryn_migrator',
                'flyway',
                'USAGE'
               ) OR NOT pg_catalog.has_schema_privilege(
                'dovaryn_migrator',
                'flyway',
                'CREATE'
                        ) THEN
            RAISE EXCEPTION
                'dovaryn_migrator must retain both USAGE and CREATE on schema flyway.';
        END IF;

        -- PostgreSQL 17+ includes MAINTAIN among table privileges.
        v_api_has_table_privileges := pg_catalog.has_table_privilege(
                'dovaryn_api',
                'flyway.flyway_schema_history',
                'SELECT, INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER, MAINTAIN'
                                      );

        IF v_api_has_table_privileges THEN
            RAISE EXCEPTION
                'dovaryn_api must not have table privileges on flyway.flyway_schema_history.';
        END IF;

        v_public_has_table_privileges := pg_catalog.has_table_privilege(
                'public',
                'flyway.flyway_schema_history',
                'SELECT, INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER, MAINTAIN'
                                         );

        IF v_public_has_table_privileges THEN
            RAISE EXCEPTION
                'PUBLIC must not have table privileges on flyway.flyway_schema_history.';
        END IF;

        RAISE NOTICE
            'Post-V35 Flyway history is ready in flyway.flyway_schema_history; migration history and application objects were preserved.';
    END;
$relocate_post_v35_flyway_history$;

COMMIT;
