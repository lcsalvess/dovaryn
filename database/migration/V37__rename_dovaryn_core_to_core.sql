-- ============================================================
-- Rename the application schema from dovaryn_core to core
-- ============================================================
--
-- V35 and V36 are intentionally left unchanged. This migration
-- preserves the existing schema and its objects by renaming it.
--
-- Local/production and least-privilege CI:
--   dovaryn_migrator invokes the restricted SECURITY DEFINER helper
--   provisioned by scripts/db/bootstrap-roles.sql.
--
-- Regular integration tests:
--   dovaryn_tester owns the disposable test database and schema,
--   so it performs the rename directly after the same precondition
--   checks. The test profile does not provision dovaryn_admin.
--
-- Flyway history remains in the separate flyway schema.

DO
$$
    DECLARE
        current_role_oid      OID;
        application_owner_oid OID;
        flyway_owner_oid      OID;
        history_owner_oid     OID;
        history_relkind       TEXT;
    BEGIN
        -- Only the dedicated migration and integration-test identities
        -- are supported by this schema transition.
        IF current_user NOT IN ('dovaryn_migrator', 'dovaryn_tester') THEN
            RAISE EXCEPTION
                'V37 must run as dovaryn_migrator or dovaryn_tester; current_user is %.',
                current_user;
        END IF;

        SELECT oid
        INTO current_role_oid
        FROM pg_catalog.pg_roles
        WHERE rolname = current_user;

        IF current_role_oid IS NULL THEN
            RAISE EXCEPTION
                'The current migration role % does not exist.',
                current_user;
        END IF;

        -- The legacy application schema must exist and be owned by
        -- the identity executing Flyway.
        SELECT nspowner
        INTO application_owner_oid
        FROM pg_catalog.pg_namespace
        WHERE nspname = 'dovaryn_core';

        IF application_owner_oid IS DISTINCT FROM current_role_oid THEN
            RAISE EXCEPTION
                'Schema dovaryn_core must exist and be owned by %.',
                current_user;
        END IF;

        -- Never merge with or overwrite a pre-existing destination.
        IF EXISTS (SELECT 1
                   FROM pg_catalog.pg_namespace
                   WHERE nspname = 'core') THEN
            RAISE EXCEPTION
                'Target schema core already exists. Manual reconciliation is required.';
        END IF;

        -- Flyway metadata must remain independent and owned by the same
        -- migration identity. Validate the history relation before reading it.
        SELECT nspowner
        INTO flyway_owner_oid
        FROM pg_catalog.pg_namespace
        WHERE nspname = 'flyway';

        IF flyway_owner_oid IS DISTINCT FROM current_role_oid THEN
            RAISE EXCEPTION
                'Flyway schema must exist and be owned by %.',
                current_user;
        END IF;

        SELECT c.relowner, c.relkind::TEXT
        INTO history_owner_oid, history_relkind
        FROM pg_catalog.pg_class AS c
                 JOIN pg_catalog.pg_namespace AS n
                      ON n.oid = c.relnamespace
        WHERE n.nspname = 'flyway'
          AND c.relname = 'flyway_schema_history';

        IF history_relkind IS DISTINCT FROM 'r'
            OR history_owner_oid IS DISTINCT FROM current_role_oid THEN
            RAISE EXCEPTION
                'Flyway history must be an ordinary table owned by % in schema flyway.',
                current_user;
        END IF;

        LOCK TABLE flyway.flyway_schema_history
            IN ACCESS SHARE MODE;

        -- Refuse to rename a schema unless the two preceding migrations
        -- completed successfully in the authoritative Flyway history.
        IF NOT EXISTS (SELECT 1
                       FROM flyway.flyway_schema_history
                       WHERE version = '35'
                         AND type = 'SQL'
                         AND success) THEN
            RAISE EXCEPTION
                'V35 must be successful before the application schema can be renamed.';
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM flyway.flyway_schema_history
                       WHERE version = '36'
                         AND type = 'SQL'
                         AND success) THEN
            RAISE EXCEPTION
                'V36 must be successful before the application schema can be renamed.';
        END IF;

        -- Do not rename a schema containing objects that were not transferred
        -- to the migration identity. This matches the ownership invariant
        -- enforced by the afterMigrate privilege callback.
        IF EXISTS (SELECT 1
                   FROM pg_catalog.pg_class AS c
                            JOIN pg_catalog.pg_namespace AS n
                                 ON n.oid = c.relnamespace
                   WHERE n.nspname = 'dovaryn_core'
                     AND c.relkind IN ('r', 'p', 'v', 'm', 'f', 'S')
                     AND c.relowner <> current_role_oid) OR EXISTS (SELECT 1
                                                                    FROM pg_catalog.pg_proc AS p
                                                                             JOIN pg_catalog.pg_namespace AS n
                                                                                  ON n.oid = p.pronamespace
                                                                    WHERE n.nspname = 'dovaryn_core'
                                                                      AND p.proowner <> current_role_oid) THEN
            RAISE EXCEPTION
                'All application relations and routines in dovaryn_core must be owned by %.',
                current_user;
        END IF;

        IF current_user = 'dovaryn_migrator' THEN
            -- The production/least-privilege path must use the restricted
            -- administrative helper. The migrator is deliberately not granted
            -- CREATE on the database, so direct ALTER SCHEMA is not permitted.
            IF to_regprocedure(
                    'dovaryn_admin.rename_core_schema()'
               ) IS NULL THEN
                RAISE EXCEPTION
                    'Administrative helper dovaryn_admin.rename_core_schema() is missing. Run scripts/db/bootstrap-roles.sql as a PostgreSQL administrator.';
            END IF;

            IF NOT EXISTS (SELECT 1
                           FROM pg_catalog.pg_proc AS p
                                    JOIN pg_catalog.pg_namespace AS n
                                         ON n.oid = p.pronamespace
                           WHERE p.oid = to_regprocedure(
                                   'dovaryn_admin.rename_core_schema()'
                                         )
                             AND p.proowner = n.nspowner
                             AND p.proowner <> current_role_oid
                             AND p.prosecdef
                             AND COALESCE(
                                   p.proconfig @> ARRAY [
                                       'search_path=pg_catalog, pg_temp'
                                       ]::TEXT[],
                                   FALSE
                                 )
                             AND pg_catalog.has_function_privilege(
                                           current_user,
                                           p.oid,
                                           'EXECUTE'
                                 )
                             AND NOT EXISTS (SELECT 1
                                             FROM pg_catalog.aclexplode(
                                                          COALESCE(
                                                                  p.proacl,
                                                                  pg_catalog.acldefault('f', p.proowner)
                                                          )
                                                  ) AS acl
                                             WHERE acl.grantee = 0
                                               AND acl.privilege_type = 'EXECUTE')) THEN
                RAISE EXCEPTION
                    'Administrative rename helper has an invalid owner, SECURITY DEFINER configuration, search_path, or EXECUTE policy.';
            END IF;

            IF NOT pg_catalog.has_schema_privilege(
                            current_user,
                            'dovaryn_admin',
                            'USAGE'
                   ) THEN
                RAISE EXCEPTION
                    'Migration role must have USAGE on dovaryn_admin to invoke the controlled rename.';
            END IF;

            EXECUTE 'SELECT dovaryn_admin.rename_core_schema()';

        ELSIF current_user = 'dovaryn_tester' THEN
            -- The regular test profile has no dovaryn_admin helper. Its
            -- disposable database is owned by dovaryn_tester, which must
            -- therefore have CREATE on the database for ALTER SCHEMA RENAME.
            IF NOT pg_catalog.has_database_privilege(
                            current_user,
                            current_database(),
                            'CREATE'
                   ) THEN
                RAISE EXCEPTION
                    'dovaryn_tester must have CREATE on the disposable test database to rename the application schema.';
            END IF;

            EXECUTE 'ALTER SCHEMA dovaryn_core RENAME TO core';
        END IF;

        -- Confirm the schema was renamed in place and retained its owner.
        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace
                       WHERE nspname = 'core'
                         AND nspowner = current_role_oid) OR EXISTS (SELECT 1
                                                                     FROM pg_catalog.pg_namespace
                                                                     WHERE nspname = 'dovaryn_core') THEN
            RAISE EXCEPTION
                'Application schema rename verification failed.';
        END IF;
    END;
$$;

-- ============================================================
-- Refresh function bodies containing schema names as text
-- ============================================================

-- PostgreSQL tracks object dependencies by OID, but the regclass
-- literal below is text inside the PL/pgSQL source. Recreate the
-- function so it resolves the renamed sequence in core.
-- CREATE OR REPLACE preserves its owner, ACLs and dependent objects.

CREATE OR REPLACE FUNCTION core.next_employee_id()
    RETURNS VARCHAR(30)
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
AS
$$
DECLARE
    next_number BIGINT;
BEGIN
    next_number := nextval(
            'core.employee_id_seq'::regclass
                   );

    RETURN 'EMP-' ||
           LPAD(
                   next_number::TEXT,
                   GREATEST(6, LENGTH(next_number::TEXT)),
                   '0'
           );
END;
$$;

-- The trigger already references this function by object identity.
-- Replace only the function body so diagnostic fields report the
-- new schema name; do not drop/recreate the trigger.
-- CREATE OR REPLACE preserves the function owner, ACLs and trigger binding.

CREATE OR REPLACE FUNCTION core.protect_system_migration_identity()
    RETURNS TRIGGER
    LANGUAGE plpgsql
    SET search_path = pg_catalog, pg_temp
AS
$$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION
            'The system_migration user cannot be deleted (ck_users_system_migration_identity).'
            USING ERRCODE = 'check_violation',
                CONSTRAINT = 'ck_users_system_migration_identity',
                SCHEMA = 'core',
                TABLE = 'users';
    END IF;

    IF NEW.id IS DISTINCT FROM OLD.id
        OR NEW.username IS DISTINCT FROM OLD.username
        OR NEW.email IS DISTINCT FROM OLD.email
        OR NEW.user_type IS DISTINCT FROM OLD.user_type
        OR NEW.employee_id IS DISTINCT FROM OLD.employee_id
        OR NEW.full_name IS DISTINCT FROM OLD.full_name
        OR NEW.role IS DISTINCT FROM OLD.role THEN
        RAISE EXCEPTION
            'The system_migration identity fields are immutable (ck_users_system_migration_identity).'
            USING ERRCODE = 'check_violation',
                CONSTRAINT = 'ck_users_system_migration_identity',
                SCHEMA = 'core',
                TABLE = 'users';
    END IF;

    IF NEW.active IS DISTINCT FROM OLD.active THEN
        RAISE EXCEPTION
            'The system_migration user must remain inactive (ck_users_system_migration_inactive).'
            USING ERRCODE = 'check_violation',
                CONSTRAINT = 'ck_users_system_migration_inactive',
                SCHEMA = 'core',
                TABLE = 'users';
    END IF;

    RETURN NEW;
END;
$$;

-- Verify that CREATE OR REPLACE retained the security properties
-- and that the existing trigger remains attached and enabled.
DO
$$
    DECLARE
        current_role_oid OID;
    BEGIN
        SELECT oid
        INTO current_role_oid
        FROM pg_catalog.pg_roles
        WHERE rolname = current_user;

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_proc AS p
                       WHERE p.oid = to_regprocedure('core.next_employee_id()')
                         AND p.proowner = current_role_oid
                         AND p.prosecdef
                         AND COALESCE(
                               p.proconfig @> ARRAY [
                                   'search_path=pg_catalog, pg_temp'
                                   ]::TEXT[],
                               FALSE
                             )) THEN
            RAISE EXCEPTION
                'core.next_employee_id() did not retain its required SECURITY DEFINER configuration.';
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_proc AS p
                       WHERE p.oid = to_regprocedure(
                               'core.protect_system_migration_identity()'
                                     )
                         AND p.proowner = current_role_oid
                         AND NOT p.prosecdef
                         AND COALESCE(
                               p.proconfig @> ARRAY [
                                   'search_path=pg_catalog, pg_temp'
                                   ]::TEXT[],
                               FALSE
                             )) THEN
            RAISE EXCEPTION
                'core.protect_system_migration_identity() did not retain its required owner and invoker security configuration.';
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_trigger AS t
                       WHERE t.tgname = 'trg_users_guard_system_migration_identity'
                         AND t.tgrelid = 'core.users'::regclass
                         AND t.tgfoid = to_regprocedure(
                               'core.protect_system_migration_identity()'
                                        )
                         AND t.tgenabled IN ('O', 'A')
                         AND NOT t.tgisinternal) THEN
            RAISE EXCEPTION
                'Trigger trg_users_guard_system_migration_identity must remain attached and enabled after the schema rename.';
        END IF;
    END;
$$;
