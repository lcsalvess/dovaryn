-- ============================================================================
-- Prepare an existing Dovaryn database for the V35 schema migration.
--
-- Preconditions:
--   1. Run as a PostgreSQL superuser (or an administrator with equivalent
--      privileges) after bootstrap-roles.sql.
--   2. Run transfer-existing-ownership.sql first.
--   3. The database must be at V19 or a later migration through V34.
--   4. The roles dovaryn_migrator and dovaryn_api must exist.
--   5. The application schema dovaryn_core must already exist.
--
-- This script moves only Flyway's metadata table to the dedicated flyway
-- schema. It does not move application objects; V35 does that. The migration
-- history can initially be in public, dovaryn_core, or flyway.
--
-- The script preserves the existing Flyway history table and its rows. It
-- does not recreate the table or modify migration versions/checksums.
--
-- Do not run this script against test databases or databases where V35 has
-- already been successfully applied. Databases at V35 or later require the
-- separate post-V35 procedure.
-- ============================================================================

BEGIN;

DO
$prepare_existing_schema$
    DECLARE
        v_history_count                BIGINT;
        v_history_schema               TEXT;
        v_history_table_oid            OID;
        v_history_owner                TEXT;
        v_history_relkind              TEXT;
        v_v19_success                  BOOLEAN;
        v_v35_success                  BOOLEAN;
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
                'prepare-existing-schema.sql must not be run against test database %.',
                pg_catalog.current_database();
        END IF;

        -- Validate the expected roles and application schema.
        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_roles
                       WHERE rolname = 'dovaryn_migrator') THEN
            RAISE EXCEPTION 'Required role dovaryn_migrator does not exist.';
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_roles
                       WHERE rolname = 'dovaryn_api') THEN
            RAISE EXCEPTION 'Required role dovaryn_api does not exist.';
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace
                       WHERE nspname = 'dovaryn_core') THEN
            RAISE EXCEPTION 'Required schema dovaryn_core does not exist.';
        END IF;

        -- Create the dedicated Flyway schema when necessary and normalize its
        -- ownership and privileges. The API and PUBLIC must not access it.
        CREATE SCHEMA IF NOT EXISTS flyway AUTHORIZATION dovaryn_migrator;

        ALTER SCHEMA flyway OWNER TO dovaryn_migrator;

        REVOKE ALL PRIVILEGES ON SCHEMA flyway
            FROM PUBLIC, dovaryn_api;

        GRANT USAGE, CREATE ON SCHEMA flyway
            TO dovaryn_migrator;

        -- Locate exactly one Flyway history table. Supporting all three locations
        -- makes the script usable for databases at different pre-V35 states.
        SELECT pg_catalog.count(*),
               pg_catalog.min(candidate.schema_name)
        INTO
            v_history_count,
            v_history_schema
        FROM (VALUES ('public'::TEXT),
                     ('dovaryn_core'::TEXT),
                     ('flyway'::TEXT)) AS candidate(schema_name)
        WHERE pg_catalog.to_regclass(
                      pg_catalog.format('%I.flyway_schema_history', candidate.schema_name)
              ) IS NOT NULL;

        IF v_history_count = 0 THEN
            RAISE EXCEPTION
                'Flyway history table was not found in public, dovaryn_core, or flyway.';
        END IF;

        IF v_history_count > 1 THEN
            RAISE EXCEPTION
                'Found % Flyway history tables. Exactly one is required.',
                v_history_count;
        END IF;

        v_history_table_oid := pg_catalog.to_regclass(
                pg_catalog.format('%I.flyway_schema_history', v_history_schema)
                               );

        -- The history table must be an ordinary table and must already be owned by
        -- the migrator. Ownership is transferred by transfer-existing-ownership.sql.
        SELECT relation.relkind::TEXT,
               pg_catalog.pg_get_userbyid(relation.relowner)
        INTO
            v_history_relkind,
            v_history_owner
        FROM pg_catalog.pg_class AS relation
        WHERE relation.oid = v_history_table_oid;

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

        -- This preparation path is intended for databases that have completed V19
        -- but have not yet successfully applied V35.
        EXECUTE pg_catalog.format(
                'SELECT EXISTS (
                     SELECT 1
                     FROM %I.flyway_schema_history
                     WHERE version = $1
                       AND success
                 )',
                v_history_schema
                )
            INTO v_v19_success
            USING '19';

        IF NOT COALESCE(v_v19_success, FALSE) THEN
            RAISE EXCEPTION
                'Flyway history must contain a successful V19 migration before preparation.';
        END IF;

        EXECUTE pg_catalog.format(
                'SELECT EXISTS (
                     SELECT 1
                     FROM %I.flyway_schema_history
                     WHERE version = $1
                       AND success
                 )',
                v_history_schema
                )
            INTO v_v35_success
            USING '35';

        IF COALESCE(v_v35_success, FALSE) THEN
            RAISE EXCEPTION
                'V35 has already been successfully applied. Use the post-V35 procedure instead.';
        END IF;

        -- Move the existing table instead of recreating it. ALTER TABLE SET SCHEMA
        -- preserves its data, migration versions, checksums, and execution history.
        IF v_history_schema <> 'flyway' THEN
            EXECUTE pg_catalog.format(
                    'ALTER TABLE %I.flyway_schema_history SET SCHEMA flyway',
                    v_history_schema
                    );
        END IF;

        ALTER TABLE flyway.flyway_schema_history
            OWNER TO dovaryn_migrator;

        REVOKE ALL PRIVILEGES ON TABLE flyway.flyway_schema_history
            FROM PUBLIC, dovaryn_api;

        -- Confirm that the history table now exists only in the dedicated schema.
        IF pg_catalog.to_regclass('flyway.flyway_schema_history') IS NULL THEN
            RAISE EXCEPTION
                'Flyway history table was not found in the flyway schema after the move.';
        END IF;

        IF pg_catalog.to_regclass('public.flyway_schema_history') IS NOT NULL
            OR pg_catalog.to_regclass('dovaryn_core.flyway_schema_history') IS NOT NULL THEN
            RAISE EXCEPTION
                'A duplicate Flyway history table remains outside the flyway schema.';
        END IF;

        -- Confirm schema ownership and the migrator's required privileges.
        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace AS namespace
                       WHERE namespace.nspname = 'flyway'
                         AND pg_catalog.pg_get_userbyid(namespace.nspowner) = 'dovaryn_migrator') THEN
            RAISE EXCEPTION 'Schema flyway must be owned by dovaryn_migrator.';
        END IF;

        IF NOT pg_catalog.has_schema_privilege(
                'dovaryn_migrator', 'flyway', 'USAGE'
               ) OR NOT pg_catalog.has_schema_privilege(
                'dovaryn_migrator', 'flyway', 'CREATE'
                        ) THEN
            RAISE EXCEPTION
                'dovaryn_migrator must have both USAGE and CREATE on schema flyway.';
        END IF;

        -- The runtime role must have neither USAGE nor CREATE on the Flyway schema.
        v_api_has_schema_privileges :=
                pg_catalog.has_schema_privilege('dovaryn_api', 'flyway', 'USAGE')
                    OR pg_catalog.has_schema_privilege('dovaryn_api', 'flyway', 'CREATE');

        IF v_api_has_schema_privileges THEN
            RAISE EXCEPTION
                'dovaryn_api must not have USAGE or CREATE on schema flyway.';
        END IF;

        -- Check PUBLIC's schema ACL directly. PUBLIC is represented by grantee OID
        -- 0 in PostgreSQL ACL entries.
        SELECT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace AS namespace
                                CROSS JOIN LATERAL pg_catalog.aclexplode(
                               COALESCE(
                                       namespace.nspacl,
                                       pg_catalog.acldefault('n', namespace.nspowner)
                               )
                                                   ) AS privilege
                       WHERE namespace.nspname = 'flyway'
                         AND privilege.grantee = 0
                         AND privilege.privilege_type IN ('USAGE', 'CREATE'))
        INTO v_public_has_schema_privileges;

        IF v_public_has_schema_privileges THEN
            RAISE EXCEPTION
                'PUBLIC must not have USAGE or CREATE on schema flyway.';
        END IF;

        -- The runtime role must not hold any table-level privilege on Flyway's
        -- metadata table. PostgreSQL 17+ also includes the MAINTAIN privilege.
        v_api_has_table_privileges := pg_catalog.has_table_privilege(
                'dovaryn_api',
                'flyway.flyway_schema_history',
                'SELECT, INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER, MAINTAIN'
                                      );

        IF v_api_has_table_privileges THEN
            RAISE EXCEPTION
                'dovaryn_api must not have privileges on flyway.flyway_schema_history.';
        END IF;

        -- Check PUBLIC's table ACL directly, including MAINTAIN (PostgreSQL 17+).
        SELECT EXISTS (SELECT 1
                       FROM pg_catalog.pg_class AS relation
                                JOIN pg_catalog.pg_namespace AS namespace
                                     ON namespace.oid = relation.relnamespace
                                CROSS JOIN LATERAL pg_catalog.aclexplode(
                               COALESCE(
                                       relation.relacl,
                                       pg_catalog.acldefault('r', relation.relowner)
                               )
                                                   ) AS privilege
                       WHERE namespace.nspname = 'flyway'
                         AND relation.relname = 'flyway_schema_history'
                         AND privilege.grantee = 0
                         AND privilege.privilege_type IN (
                                                          'SELECT',
                                                          'INSERT',
                                                          'UPDATE',
                                                          'DELETE',
                                                          'TRUNCATE',
                                                          'REFERENCES',
                                                          'TRIGGER',
                                                          'MAINTAIN'
                           ))
        INTO v_public_has_table_privileges;

        IF v_public_has_table_privileges THEN
            RAISE EXCEPTION
                'PUBLIC must not have privileges on flyway.flyway_schema_history.';
        END IF;

        -- Verify the final history table owner.
        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_class AS relation
                                JOIN pg_catalog.pg_namespace AS namespace
                                     ON namespace.oid = relation.relnamespace
                       WHERE namespace.nspname = 'flyway'
                         AND relation.relname = 'flyway_schema_history'
                         AND pg_catalog.pg_get_userbyid(relation.relowner) = 'dovaryn_migrator') THEN
            RAISE EXCEPTION
                'flyway.flyway_schema_history must be owned by dovaryn_migrator.';
        END IF;

        RAISE NOTICE
            'Flyway history is ready in flyway.flyway_schema_history; application objects remain unchanged.';
    END;
$prepare_existing_schema$;

COMMIT;
