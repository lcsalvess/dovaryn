-- Transfer existing application database objects to the Flyway migration role.
--
-- Run as a PostgreSQL administrator against an existing application database.
--
-- Preconditions:
-- - V19 is successfully applied.
-- - V35 has not been successfully applied.
-- - The dovaryn_migrator role exists.
-- - The dovaryn_core and flyway schemas have been provisioned.
-- - dovaryn_migrator has CREATE on public and dovaryn_core.
--
-- The Flyway history table may currently reside in:
-- - public
-- - dovaryn_core (legacy preparation procedure)
-- - flyway
--
-- Its ownership is transferred without changing its current schema.
-- scripts/db/prepare-existing-schema.sql is responsible for moving it
-- into flyway before V35 is applied.
--
-- This script supports databases from V19 through V34.
-- Objects introduced by later migrations are transferred only when present.
--
-- It is idempotent: objects already owned by dovaryn_migrator remain owned
-- by that role.
--
-- Do not run this script against databases that have successfully applied V35,
-- dovaryn_test, dovaryn_privilege_test, or a new, empty database.
--
-- It changes ownership only; it does not modify application data or migrations.

BEGIN;

DO
$$
    DECLARE
        v_history_count  INTEGER;
        v_history_schema TEXT;
        v_v19_success    BOOLEAN;
        v_v35_success    BOOLEAN;
    BEGIN
        IF current_database() IN (
                                  'dovaryn_test',
                                  'dovaryn_privilege_test'
            ) THEN
            RAISE EXCEPTION
                'Refusing to transfer application ownership in test database %',
                current_database();
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_roles
                       WHERE rolname = 'dovaryn_migrator') THEN
            RAISE EXCEPTION
                'Role dovaryn_migrator does not exist; run scripts/db/bootstrap-roles.sql first';
        END IF;

        IF EXISTS (SELECT 1
                   FROM pg_catalog.pg_namespace
                   WHERE nspname = 'core') THEN
            RAISE EXCEPTION
                'Schema core exists; this script only supports databases from V19 through V34';
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace
                       WHERE nspname = 'dovaryn_core') THEN
            RAISE EXCEPTION
                'Schema dovaryn_core does not exist; run scripts/db/bootstrap-roles.sql first';
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace
                       WHERE nspname = 'flyway') THEN
            RAISE EXCEPTION
                'Schema flyway does not exist; run scripts/db/bootstrap-roles.sql first';
        END IF;

        IF NOT has_schema_privilege(
                'dovaryn_migrator',
                'public',
                'CREATE'
               ) THEN
            RAISE EXCEPTION
                'dovaryn_migrator lacks CREATE on schema public; run scripts/db/bootstrap-roles.sql first';
        END IF;

        IF NOT has_schema_privilege(
                'dovaryn_migrator',
                'dovaryn_core',
                'CREATE'
               ) THEN
            RAISE EXCEPTION
                'dovaryn_migrator lacks CREATE on schema dovaryn_core; run scripts/db/bootstrap-roles.sql first';
        END IF;

        -- Identify exactly one existing Flyway history table.
        SELECT count(*),
               min(candidate.schema_name)
        INTO
            v_history_count,
            v_history_schema
        FROM (VALUES ('public'),
                     ('dovaryn_core'),
                     ('flyway')) AS candidate(schema_name)
        WHERE pg_catalog.to_regclass(
                      pg_catalog.format(
                              '%I.flyway_schema_history',
                              candidate.schema_name
                      )
              ) IS NOT NULL;

        IF v_history_count = 0 THEN
            RAISE EXCEPTION
                'Flyway history was not found in public, dovaryn_core, or flyway; this script requires an existing database migrated through at least V19';
        END IF;

        IF v_history_count > 1 THEN
            RAISE EXCEPTION
                'Conflicting Flyway history tables were found in % schemas; exactly one history table is required',
                v_history_count;
        END IF;

        -- The new owner must have CREATE in the schema containing the history.
        -- PostgreSQL requires this privilege when changing a relation owner.
        IF NOT has_schema_privilege(
                'dovaryn_migrator',
                v_history_schema,
                'CREATE'
               ) THEN
            RAISE EXCEPTION
                'dovaryn_migrator lacks CREATE on schema % required to transfer Flyway history ownership; run scripts/db/bootstrap-roles.sql first',
                v_history_schema;
        END IF;

        -- V19 is the minimum supported baseline.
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

        IF NOT v_v19_success THEN
            RAISE EXCEPTION
                'Flyway migration V19 is not recorded as successful; this script requires an existing schema at V19 or later';
        END IF;

        -- V35 moves application objects out of public.
        -- This ownership-transfer procedure is only for pre-V35 databases.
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

        IF v_v35_success THEN
            RAISE EXCEPTION
                'V35 is already successfully applied; this script only supports databases from V19 through V34. Use the dedicated post-V35 history relocation procedure instead';
        END IF;

        -- Change ownership without relocating the history table.
        EXECUTE pg_catalog.format(
                'ALTER TABLE %I.flyway_schema_history OWNER TO %I',
                v_history_schema,
                'dovaryn_migrator'
                );

        RAISE NOTICE
            'Transferred Flyway history ownership in schema % to dovaryn_migrator',
            v_history_schema;
    END
$$;

-- ============================================================
-- Existing tables (V19 and earlier)
-- ============================================================

ALTER TABLE public.accounts
    OWNER TO dovaryn_migrator;

ALTER TABLE public.addresses
    OWNER TO dovaryn_migrator;

ALTER TABLE public.audit_events
    OWNER TO dovaryn_migrator;

ALTER TABLE public.checking_accounts
    OWNER TO dovaryn_migrator;

ALTER TABLE public.clients
    OWNER TO dovaryn_migrator;

ALTER TABLE public.savings_accounts
    OWNER TO dovaryn_migrator;

ALTER TABLE public.transaction_idempotency_requests
    OWNER TO dovaryn_migrator;

ALTER TABLE public.transactions
    OWNER TO dovaryn_migrator;

ALTER TABLE public.users
    OWNER TO dovaryn_migrator;


-- ============================================================
-- Existing sequences (V19 and earlier)
-- ============================================================

ALTER SEQUENCE public.account_number_seq
    OWNER TO dovaryn_migrator;

ALTER SEQUENCE public.accounts_id_seq
    OWNER TO dovaryn_migrator;

ALTER SEQUENCE public.addresses_id_seq
    OWNER TO dovaryn_migrator;

ALTER SEQUENCE public.audit_events_id_seq
    OWNER TO dovaryn_migrator;

ALTER SEQUENCE public.clients_id_seq
    OWNER TO dovaryn_migrator;

ALTER SEQUENCE public.transaction_idempotency_requests_id_seq
    OWNER TO dovaryn_migrator;

ALTER SEQUENCE public.transactions_id_seq
    OWNER TO dovaryn_migrator;

ALTER SEQUENCE public.users_id_seq
    OWNER TO dovaryn_migrator;


-- ============================================================
-- Existing audit trigger function (V19)
-- ============================================================

ALTER FUNCTION public.audit_events_reject_change()
    OWNER TO dovaryn_migrator;


-- ============================================================
-- Objects introduced by later migrations
-- ============================================================

DO
$$
    BEGIN
        -- --------------------------------------------------------
        -- V27: append-only transaction ledger
        -- --------------------------------------------------------

        IF pg_catalog.to_regprocedure(
                'public.transactions_reject_change()'
           ) IS NOT NULL THEN
            EXECUTE
                'ALTER FUNCTION public.transactions_reject_change() OWNER TO dovaryn_migrator';
        END IF;


        -- --------------------------------------------------------
        -- V29: audit query snapshot tables
        -- --------------------------------------------------------

        IF pg_catalog.to_regclass(
                'public.audit_event_query_snapshots'
           ) IS NOT NULL THEN
            EXECUTE
                'ALTER TABLE public.audit_event_query_snapshots OWNER TO dovaryn_migrator';
        END IF;

        IF pg_catalog.to_regclass(
                'public.audit_event_query_snapshot_items'
           ) IS NOT NULL THEN
            EXECUTE
                'ALTER TABLE public.audit_event_query_snapshot_items OWNER TO dovaryn_migrator';
        END IF;


        -- --------------------------------------------------------
        -- V33: employee identity sequence
        -- --------------------------------------------------------

        IF pg_catalog.to_regclass(
                'public.employee_id_seq'
           ) IS NOT NULL THEN
            EXECUTE
                'ALTER SEQUENCE public.employee_id_seq OWNER TO dovaryn_migrator';
        END IF;


        -- --------------------------------------------------------
        -- V33: employee ID generator
        -- --------------------------------------------------------

        IF pg_catalog.to_regprocedure(
                'public.next_employee_id()'
           ) IS NOT NULL THEN
            EXECUTE
                'ALTER FUNCTION public.next_employee_id() OWNER TO dovaryn_migrator';
        END IF;


        -- --------------------------------------------------------
        -- V33: user identity validation trigger
        -- --------------------------------------------------------

        IF pg_catalog.to_regprocedure(
                'public.validate_user_identity_before_insert()'
           ) IS NOT NULL THEN
            EXECUTE
                'ALTER FUNCTION public.validate_user_identity_before_insert() OWNER TO dovaryn_migrator';
        END IF;


        -- --------------------------------------------------------
        -- V33: user identity immutability trigger
        -- --------------------------------------------------------

        IF pg_catalog.to_regprocedure(
                'public.prevent_user_identity_update()'
           ) IS NOT NULL THEN
            EXECUTE
                'ALTER FUNCTION public.prevent_user_identity_update() OWNER TO dovaryn_migrator';
        END IF;
    END
$$;

COMMIT;
