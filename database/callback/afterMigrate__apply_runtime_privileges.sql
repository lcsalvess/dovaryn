-- Source of truth for the runtime role (dovaryn_api) privileges.
--
-- Flyway runs this callback after every successful migrate, so the policy is
-- re-applied on each startup and does not depend on the one-shot, conditional
-- V20/V21 migrations (which Flyway never retries once recorded as applied).
--
-- It is registered through spring.flyway.locations in the local and prod
-- profiles only.
--
-- The regular Spring test profile does not register this callback. The
-- dedicated least-privilege integration tests explicitly load it while
-- connecting as dovaryn_migrator, exercising the same policy against
-- a real PostgreSQL instance.
--
-- If Flyway runs as any other user, startup fails instead of silently
-- leaving the runtime role without (or with excess) privileges.
--
-- The Flyway metadata schema is independent from the application schema.
-- Its history table must be owned by dovaryn_migrator and inaccessible
-- to dovaryn_api and PUBLIC.
--
-- The whole policy is one DO block, so there is no window in which
-- dovaryn_api has lost its grants but not yet received them.

DO
$$
    DECLARE
        migrator_oid OID;
    BEGIN
        -- ============================================================
        -- Execution identity
        -- ============================================================

        IF current_user <> 'dovaryn_migrator' THEN
            RAISE EXCEPTION
                'Runtime privileges must be applied by dovaryn_migrator, but Flyway is running as %. Check spring.flyway.user and the corresponding DB_*_MIGRATOR_USERNAME setting.',
                current_user;
        END IF;

        SELECT oid
        INTO migrator_oid
        FROM pg_catalog.pg_roles
        WHERE rolname = 'dovaryn_migrator';

        IF migrator_oid IS NULL THEN
            RAISE EXCEPTION
                'Required database role dovaryn_migrator does not exist.';
        END IF;

        -- ============================================================
        -- Flyway metadata schema invariant
        -- ============================================================

        -- The dedicated metadata schema must:
        --   1. exist and belong to dovaryn_migrator;
        --   2. contain Flyway's history table;
        --   3. have the history table owned by dovaryn_migrator;
        --   4. remain inaccessible to dovaryn_api and PUBLIC.
        --
        -- The runtime role must never access migration metadata.

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace AS n
                       WHERE n.nspname = 'flyway'
                         AND n.nspowner = migrator_oid) THEN
            RAISE EXCEPTION
                'Flyway schema must exist and be owned by dovaryn_migrator.';
        END IF;

        IF pg_catalog.to_regclass(
                'flyway.flyway_schema_history'
           ) IS NULL THEN
            RAISE EXCEPTION
                'Flyway history table is missing from the dedicated flyway schema.';
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_class AS c
                                JOIN pg_catalog.pg_namespace AS n
                                     ON n.oid = c.relnamespace
                       WHERE n.nspname = 'flyway'
                         AND c.relname = 'flyway_schema_history'
                         AND c.relkind = 'r'
                         AND c.relowner = migrator_oid) THEN
            RAISE EXCEPTION
                'Flyway history table must be owned by dovaryn_migrator.';
        END IF;

        -- Reapply the metadata schema access policy.
        -- The ownership invariant above guarantees that these REVOKEs
        -- can be applied by dovaryn_migrator.

        REVOKE ALL PRIVILEGES
            ON SCHEMA flyway
            FROM PUBLIC, dovaryn_api;

        GRANT USAGE, CREATE
            ON SCHEMA flyway
            TO dovaryn_migrator;

        REVOKE ALL PRIVILEGES
            ON ALL TABLES IN SCHEMA flyway
            FROM PUBLIC, dovaryn_api;

        REVOKE ALL PRIVILEGES
            ON ALL SEQUENCES IN SCHEMA flyway
            FROM PUBLIC, dovaryn_api;

        REVOKE EXECUTE
            ON ALL FUNCTIONS IN SCHEMA flyway
            FROM PUBLIC, dovaryn_api;

        -- Fail if access remains through role membership or another
        -- effective privilege path.

        IF pg_catalog.has_schema_privilege(
                'dovaryn_api',
                'flyway',
                'USAGE, CREATE'
           ) THEN
            RAISE EXCEPTION
                'dovaryn_api must not have USAGE or CREATE on the flyway schema.';
        END IF;

        IF EXISTS (SELECT 1
                   FROM pg_catalog.pg_namespace AS n
                            CROSS JOIN LATERAL pg_catalog.aclexplode(
                           COALESCE(
                                   n.nspacl,
                                   pg_catalog.acldefault('n', n.nspowner)
                           )
                                               ) AS acl
                   WHERE n.nspname = 'flyway'
                     AND acl.grantee = 0
                     AND acl.privilege_type IN ('USAGE', 'CREATE')) THEN
            RAISE EXCEPTION
                'PUBLIC must not have USAGE or CREATE on the flyway schema.';
        END IF;

        -- ============================================================
        -- Migration prerequisites
        -- ============================================================

        -- The migration history is maintained exclusively in flyway.

        IF NOT EXISTS (SELECT 1
                       FROM flyway.flyway_schema_history
                       WHERE version = '35'
                         AND success) THEN
            RAISE EXCEPTION
                'Cannot apply runtime privileges before V35 has completed successfully.';
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM flyway.flyway_schema_history
                       WHERE version = '37'
                         AND type = 'SQL'
                         AND success) THEN
            RAISE EXCEPTION
                'Cannot apply the core runtime privilege policy before V37 has completed successfully.';
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM flyway.flyway_schema_history
                       WHERE version = '38'
                         AND type = 'SQL'
                         AND success) THEN
            RAISE EXCEPTION
                'Cannot apply the audit runtime privilege policy before V38 has completed successfully.';
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM flyway.flyway_schema_history
                       WHERE version = '39'
                         AND type = 'SQL'
                         AND success) THEN
            RAISE EXCEPTION
                'Cannot apply the operations runtime privilege policy before V39 has completed successfully.';
        END IF;

        -- ============================================================
        -- SECURITY DEFINER function invariant
        -- ============================================================

        -- next_employee_id() must retain:
        --   1. dovaryn_migrator as its owner;
        --   2. SECURITY DEFINER;
        --   3. a pinned search_path with pg_temp last.
        --
        -- Its sequence reference is schema-qualified:
        -- core.employee_id_seq.
        --
        -- Fail startup if a future migration changes these properties.

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_proc AS p
                       WHERE p.oid = pg_catalog.to_regprocedure(
                               'core.next_employee_id()'
                                     )
                         AND p.proowner = migrator_oid
                         AND p.prosecdef
                         AND COALESCE(
                               p.proconfig @> ARRAY [
                                   'search_path=pg_catalog, pg_temp'
                                   ]::TEXT[],
                               FALSE
                             )) THEN
            RAISE EXCEPTION
                'next_employee_id() must be owned by dovaryn_migrator, use SECURITY DEFINER and have search_path = pg_catalog, pg_temp.';
        END IF;

        -- delete_expired_job_executions() must retain:
        --   1. dovaryn_migrator as its owner;
        --   2. SECURITY DEFINER;
        --   3. a pinned search_path with pg_temp last.
        --
        -- The function is the only permitted runtime path for deleting
        -- expired job execution history.
        --
        -- Fail startup if a future migration changes these properties.

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_proc AS p
                       WHERE p.oid = pg_catalog.to_regprocedure(
                               'operations.delete_expired_job_executions(bigint)'
                                     )
                         AND p.proowner = migrator_oid
                         AND p.prosecdef
                         AND COALESCE(
                               p.proconfig @> ARRAY [
                                   'search_path=pg_catalog, pg_temp'
                                   ]::TEXT[],
                               FALSE
                             )) THEN
            RAISE EXCEPTION
                'operations.delete_expired_job_executions(BIGINT) must be owned by dovaryn_migrator, use SECURITY DEFINER and have search_path = pg_catalog, pg_temp.';
        END IF;

        -- ============================================================
        -- Ownership invariant
        -- ============================================================

        -- REVOKE and ALTER DEFAULT PRIVILEGES only affect objects owned
        -- by dovaryn_migrator (or objects for which it holds the required
        -- grant options). A non-owner REVOKE can produce a WARNING instead
        -- of removing the old privileges.
        --
        -- The dedicated schema and all its managed relations and routines
        -- must therefore belong to dovaryn_migrator.
        --
        -- This also catches legacy objects that were not transferred by
        -- scripts/db/transfer-existing-ownership.sql.
        --
        -- Extension objects installed in core will also be detected.
        -- They must not be silently included in this application privilege
        -- reset under a different owner.

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace AS n
                       WHERE n.nspname = 'core'
                         AND n.nspowner = migrator_oid) THEN
            RAISE EXCEPTION
                'Schema core must be owned by dovaryn_migrator.';
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace AS n
                       WHERE n.nspname = 'audit'
                         AND n.nspowner = migrator_oid) THEN
            RAISE EXCEPTION
                'Schema audit must be owned by dovaryn_migrator.';
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace AS n
                       WHERE n.nspname = 'operations'
                         AND n.nspowner = migrator_oid) THEN
            RAISE EXCEPTION
                'Schema operations must be owned by dovaryn_migrator.';
        END IF;

        IF EXISTS (SELECT 1
                   FROM pg_catalog.pg_class AS c
                            JOIN pg_catalog.pg_namespace AS n
                                 ON n.oid = c.relnamespace
                   WHERE n.nspname IN ('core', 'audit', 'operations')
                     AND c.relkind IN ('r', 'p', 'v', 'm', 'f', 'S')
                     AND c.relowner <> migrator_oid)
            OR EXISTS (SELECT 1
                       FROM pg_catalog.pg_proc AS p
                                JOIN pg_catalog.pg_namespace AS n
                                     ON n.oid = p.pronamespace
                       WHERE n.nspname IN ('core', 'audit', 'operations')
                         AND p.proowner <> migrator_oid) THEN
            RAISE EXCEPTION
                'All core, audit and operations tables, sequences and functions must be owned by dovaryn_migrator.';
        END IF;

        -- ============================================================
        -- Administrative helper invariant
        -- ============================================================

        -- The administrative helper deliberately belongs to the owner
        -- of dovaryn_admin, not dovaryn_migrator.
        --
        -- It must retain:
        --   1. ownership by the administrative schema owner;
        --   2. SECURITY DEFINER;
        --   3. a pinned search_path;
        --   4. EXECUTE for dovaryn_migrator;
        --   5. no effective EXECUTE for dovaryn_api;
        --   6. no EXECUTE grant to PUBLIC;
        --   7. USAGE on dovaryn_admin for dovaryn_migrator;
        --   8. no USAGE or CREATE on dovaryn_admin for dovaryn_api;
        --   9. no USAGE or CREATE on dovaryn_admin for PUBLIC.
        --
        -- This function is required to close the migrator's temporary
        -- CREATE privilege on public after V35.

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_proc AS p
                                JOIN pg_catalog.pg_namespace AS n
                                     ON n.oid = p.pronamespace
                       WHERE p.oid = pg_catalog.to_regprocedure(
                               'dovaryn_admin.revoke_migrator_create_on_public()'
                                     )
                         AND p.proowner = n.nspowner
                         AND p.proowner <> migrator_oid
                         AND p.prosecdef
                         AND COALESCE(
                               p.proconfig @> ARRAY [
                                   'search_path=pg_catalog, pg_temp'
                                   ]::TEXT[],
                               FALSE
                             )
                         AND pg_catalog.has_function_privilege(
                               'dovaryn_migrator',
                               p.oid,
                               'EXECUTE'
                             )
                         AND NOT pg_catalog.has_function_privilege(
                               'dovaryn_api',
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
                                           AND acl.privilege_type = 'EXECUTE'))
            OR NOT pg_catalog.has_schema_privilege(
                    'dovaryn_migrator',
                    'dovaryn_admin',
                    'USAGE'
                   )
            OR pg_catalog.has_schema_privilege(
                   'dovaryn_api',
                   'dovaryn_admin',
                   'USAGE, CREATE'
               )
            OR EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace AS n
                                CROSS JOIN LATERAL pg_catalog.aclexplode(
                               COALESCE(
                                       n.nspacl,
                                       pg_catalog.acldefault('n', n.nspowner)
                               )
                                                   ) AS acl
                       WHERE n.nspname = 'dovaryn_admin'
                         AND acl.grantee = 0
                         AND acl.privilege_type IN ('USAGE', 'CREATE')) THEN
            RAISE EXCEPTION
                'Administrative helper security configuration is invalid. Check dovaryn_admin ownership, SECURITY DEFINER, search_path, EXECUTE privileges, and USAGE/CREATE on the schema for dovaryn_api and PUBLIC.';
        END IF;

        -- The one-time schema rename helper is only needed until V37 runs.
        -- bootstrap-roles.sql drops it once the core schema exists, so its
        -- absence is valid. While it is still installed, it must remain an
        -- administrator-owned, SECURITY DEFINER function with a pinned
        -- search_path and restricted EXECUTE grants.

        IF pg_catalog.to_regprocedure(
                'dovaryn_admin.rename_core_schema()'
           ) IS NOT NULL THEN
            IF NOT EXISTS (SELECT 1
                           FROM pg_catalog.pg_proc AS p
                                    JOIN pg_catalog.pg_namespace AS n
                                         ON n.oid = p.pronamespace
                           WHERE p.oid = pg_catalog.to_regprocedure(
                                   'dovaryn_admin.rename_core_schema()'
                                         )
                             AND p.proowner = n.nspowner
                             AND p.proowner <> migrator_oid
                             AND p.prosecdef
                             AND COALESCE(
                                   p.proconfig @> ARRAY [
                                       'search_path=pg_catalog, pg_temp'
                                       ]::TEXT[],
                                   FALSE
                                 )
                             AND pg_catalog.has_function_privilege(
                                   'dovaryn_migrator',
                                   p.oid,
                                   'EXECUTE'
                                 )
                             AND NOT pg_catalog.has_function_privilege(
                                   'dovaryn_api',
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
                    'Administrative schema rename helper security configuration is invalid.';
            END IF;
        END IF;

        -- ============================================================
        -- Schema privileges
        -- ============================================================

        -- No application role should rely on PUBLIC for schema access.
        -- Any reporting, BI or backup role must receive explicit grants.
        --
        -- The ownership invariant above guarantees that these REVOKEs
        -- can be applied by dovaryn_migrator.

        REVOKE ALL PRIVILEGES
            ON SCHEMA core, audit, operations
            FROM PUBLIC, dovaryn_api;

        GRANT USAGE
            ON SCHEMA core, audit, operations
            TO dovaryn_api;

        -- ============================================================
        -- Existing object privileges
        -- ============================================================

        -- Start from a clean state for all existing application objects.
        --
        -- This also removes previous column-level INSERT and UPDATE
        -- privileges corresponding to table-level REVOKEs.
        --
        -- PUBLIC is deliberately included. Access for additional
        -- application, reporting or backup roles must be granted
        -- explicitly, not through PUBLIC.

        REVOKE ALL PRIVILEGES
            ON ALL TABLES IN SCHEMA core, audit, operations
            FROM PUBLIC, dovaryn_api;

        REVOKE ALL PRIVILEGES
            ON ALL SEQUENCES IN SCHEMA core, audit, operations
            FROM PUBLIC, dovaryn_api;

        REVOKE ALL PRIVILEGES
            ON ALL FUNCTIONS IN SCHEMA core, audit, operations
            FROM PUBLIC, dovaryn_api;

        -- ============================================================
        -- Core business tables
        -- ============================================================

        GRANT SELECT, INSERT
            ON TABLE
            core.accounts,
            core.addresses,
            core.clients,
            core.savings_accounts
            TO dovaryn_api;

        -- ============================================================
        -- Users
        -- ============================================================

        GRANT SELECT
            ON TABLE core.users
            TO dovaryn_api;

        -- user_type is deliberately excluded because PostgreSQL supplies
        -- its HUMAN default and the application must not override it.
        -- id is generated by the identity sequence.

        GRANT INSERT (
                      employee_id,
                      full_name,
                      username,
                      email,
                      password,
                      role,
                      active,
                      token_version,
                      created_at,
                      updated_at
            )
            ON TABLE core.users
            TO dovaryn_api;

        -- Only authentication status, password-related fields and role
        -- can be updated by the runtime role.
        --
        -- full_name is insert-only after the legacy backfill.
        -- employee_id and user_type remain immutable.

        GRANT UPDATE (
                      password,
                      active,
                      token_version,
                      updated_at,
                      role
            )
            ON TABLE core.users
            TO dovaryn_api;

        -- ============================================================
        -- Accounts
        -- ============================================================

        GRANT UPDATE (balance, status)
            ON TABLE core.accounts
            TO dovaryn_api;

        -- ============================================================
        -- Clients
        -- ============================================================

        GRANT UPDATE (name, email, phone_number)
            ON TABLE core.clients
            TO dovaryn_api;

        -- ============================================================
        -- Addresses
        -- ============================================================

        GRANT UPDATE (
                      city,
                      complement,
                      neighborhood,
                      postal_code,
                      state,
                      street_name,
                      street_number
            )
            ON TABLE core.addresses
            TO dovaryn_api;

        -- ============================================================
        -- Savings accounts
        -- ============================================================

        GRANT UPDATE (
                      last_yield_date,
                      last_yield_processed_date
            )
            ON TABLE core.savings_accounts
            TO dovaryn_api;

        -- ============================================================
        -- Joined-inheritance child table
        -- ============================================================

        -- Pessimistic locking is performed exclusively on accounts.
        GRANT SELECT, INSERT
            ON TABLE core.checking_accounts
            TO dovaryn_api;

        -- ============================================================
        -- Financial history
        -- ============================================================

        -- The transaction ledger is append-only for the runtime role.
        GRANT SELECT, INSERT
            ON TABLE core.transactions
            TO dovaryn_api;

        -- ============================================================
        -- Job execution history
        -- ============================================================

        -- Runtime can:
        --   1. read execution history;
        --   2. insert new RUNNING executions;
        --   3. update the permitted completion columns.
        --
        -- finished_at is exclusively controlled by the database trigger.
        -- DELETE is intentionally excluded: retention is performed
        -- through the controlled SECURITY DEFINER function.

        GRANT SELECT,
            INSERT (job_name, execution_trigger, reference_date),
            UPDATE (status, processed_count, affected_count,
                    failed_count, error_type)
            ON TABLE operations.job_executions
            TO dovaryn_api;

        -- Findings are append-only for the runtime role.

        GRANT INSERT
            ON TABLE operations.reconciliation_findings
            TO dovaryn_api;

        -- ============================================================
        -- Audit history
        -- ============================================================

        GRANT SELECT, INSERT
            ON TABLE audit.audit_events
            TO dovaryn_api;

        -- Auxiliary data for paginated audit queries.
        -- The original audit_events table remains append-only.

        GRANT SELECT, INSERT, DELETE
            ON TABLE
            audit.audit_event_query_snapshots,
            audit.audit_event_query_snapshot_items
            TO dovaryn_api;

        -- ============================================================
        -- Idempotency records
        -- ============================================================

        GRANT SELECT, INSERT, UPDATE, DELETE
            ON TABLE core.transaction_idempotency_requests
            TO dovaryn_api;

        -- ============================================================
        -- Sequence privileges
        -- ============================================================

        -- employee_id_seq is deliberately excluded from direct runtime
        -- access. next_employee_id() accesses it through SECURITY DEFINER.

        GRANT USAGE, SELECT
            ON SEQUENCE
            core.account_number_seq,
            core.accounts_id_seq,
            core.addresses_id_seq,
            audit.audit_events_id_seq,
            core.clients_id_seq,
            core.transaction_idempotency_requests_id_seq,
            core.transactions_id_seq,
            core.users_id_seq
            TO dovaryn_api;

        -- ============================================================
        -- Function privileges
        -- ============================================================

        -- Trigger functions are invoked by their associated triggers.
        -- The runtime role does not need direct EXECUTE privileges on them.
        --
        -- All functions were revoked from PUBLIC and dovaryn_api above.

        -- Required for employee ID generation.

        GRANT EXECUTE
            ON FUNCTION core.next_employee_id()
            TO dovaryn_api;

        -- Used by CHECK constraints and trigger WHEN expressions
        -- that enforce canonical usernames and reserved identities.

        GRANT EXECUTE
            ON FUNCTION core.trim_java(TEXT)
            TO dovaryn_api;

        -- Required for controlled job execution history retention.
        --
        -- The runtime role cannot DELETE directly from
        -- operations.job_executions. It can only invoke this function,
        -- which enforces the retention policy and preserves the latest
        -- successful execution of each job.

        GRANT EXECUTE
            ON FUNCTION operations.delete_expired_job_executions(BIGINT)
            TO dovaryn_api;

        -- ============================================================
        -- Operations privilege invariants
        -- ============================================================

        -- The runtime role must never bypass the controlled retention
        -- function through direct table privileges.

        IF pg_catalog.has_table_privilege(
                'dovaryn_api',
                'operations.job_executions',
                'DELETE'
           ) THEN
            RAISE EXCEPTION
                'dovaryn_api must not have DELETE privilege on operations.job_executions.';
        END IF;

        IF pg_catalog.has_table_privilege(
                'dovaryn_api',
                'operations.job_executions',
                'TRUNCATE'
           ) THEN
            RAISE EXCEPTION
                'dovaryn_api must not have TRUNCATE privilege on operations.job_executions.';
        END IF;

        IF pg_catalog.has_column_privilege(
                'dovaryn_api',
                'operations.job_executions',
                'finished_at',
                'UPDATE'
           ) THEN
            RAISE EXCEPTION
                'dovaryn_api must not have UPDATE privilege on operations.job_executions.finished_at.';
        END IF;

        -- The runtime role must have effective EXECUTE on the controlled
        -- cleanup function.

        IF NOT pg_catalog.has_function_privilege(
                'dovaryn_api',
                'operations.delete_expired_job_executions(BIGINT)',
                'EXECUTE'
               ) THEN
            RAISE EXCEPTION
                'dovaryn_api must have EXECUTE on operations.delete_expired_job_executions(BIGINT).';
        END IF;

        -- PUBLIC must never receive EXECUTE on the cleanup function.

        IF EXISTS (SELECT 1
                   FROM pg_catalog.pg_proc AS p
                            CROSS JOIN LATERAL pg_catalog.aclexplode(
                           COALESCE(
                                   p.proacl,
                                   pg_catalog.acldefault('f', p.proowner)
                           )
                                               ) AS acl
                   WHERE p.oid = pg_catalog.to_regprocedure(
                           'operations.delete_expired_job_executions(bigint)'
                                 )
                     AND acl.grantee = 0
                     AND acl.privilege_type = 'EXECUTE') THEN
            RAISE EXCEPTION
                'PUBLIC must not have EXECUTE on operations.delete_expired_job_executions(BIGINT).';
        END IF;

        -- ============================================================
        -- Default privileges: global
        -- ============================================================

        -- Future objects created by dovaryn_migrator must not receive
        -- privileges that expose them to PUBLIC or the runtime role.

        ALTER DEFAULT PRIVILEGES FOR ROLE dovaryn_migrator
            REVOKE ALL PRIVILEGES ON TABLES
            FROM PUBLIC, dovaryn_api;

        ALTER DEFAULT PRIVILEGES FOR ROLE dovaryn_migrator
            REVOKE ALL PRIVILEGES ON SEQUENCES
            FROM PUBLIC, dovaryn_api;

        ALTER DEFAULT PRIVILEGES FOR ROLE dovaryn_migrator
            REVOKE EXECUTE ON FUNCTIONS
            FROM PUBLIC, dovaryn_api;

        -- ============================================================
        -- Default privileges: legacy schema
        -- ============================================================

        ALTER DEFAULT PRIVILEGES FOR ROLE dovaryn_migrator
            IN SCHEMA public
            REVOKE ALL PRIVILEGES ON TABLES
            FROM PUBLIC, dovaryn_api;

        ALTER DEFAULT PRIVILEGES FOR ROLE dovaryn_migrator
            IN SCHEMA public
            REVOKE ALL PRIVILEGES ON SEQUENCES
            FROM PUBLIC, dovaryn_api;

        ALTER DEFAULT PRIVILEGES FOR ROLE dovaryn_migrator
            IN SCHEMA public
            REVOKE EXECUTE ON FUNCTIONS
            FROM PUBLIC, dovaryn_api;

        -- ============================================================
        -- Default privileges: dedicated application schema
        -- ============================================================

        ALTER DEFAULT PRIVILEGES FOR ROLE dovaryn_migrator
            IN SCHEMA core, audit, operations
            REVOKE ALL PRIVILEGES ON TABLES
            FROM PUBLIC, dovaryn_api;

        ALTER DEFAULT PRIVILEGES FOR ROLE dovaryn_migrator
            IN SCHEMA core, audit, operations
            REVOKE ALL PRIVILEGES ON SEQUENCES
            FROM PUBLIC, dovaryn_api;

        ALTER DEFAULT PRIVILEGES FOR ROLE dovaryn_migrator
            IN SCHEMA core, audit, operations
            REVOKE EXECUTE ON FUNCTIONS
            FROM PUBLIC, dovaryn_api;

        -- ============================================================
        -- Default privileges: Flyway metadata schema
        -- ============================================================

        -- Future migration metadata objects must remain private.

        ALTER DEFAULT PRIVILEGES FOR ROLE dovaryn_migrator
            IN SCHEMA flyway
            REVOKE ALL PRIVILEGES ON TABLES
            FROM PUBLIC, dovaryn_api;

        ALTER DEFAULT PRIVILEGES FOR ROLE dovaryn_migrator
            IN SCHEMA flyway
            REVOKE ALL PRIVILEGES ON SEQUENCES
            FROM PUBLIC, dovaryn_api;

        ALTER DEFAULT PRIVILEGES FOR ROLE dovaryn_migrator
            IN SCHEMA flyway
            REVOKE EXECUTE ON FUNCTIONS
            FROM PUBLIC, dovaryn_api;

        -- ============================================================
        -- Finalize legacy schema access after V35
        -- ============================================================

        -- The administrative helper is separately validated above.
        -- It executes with its administrative owner's privileges and
        -- removes the migrator's temporary CREATE privilege on public.

        PERFORM dovaryn_admin.revoke_migrator_create_on_public();

    END
$$;
