-- ============================================================
-- Move audit objects from core to the dedicated audit schema
-- ============================================================
--
-- The target schema must be provisioned before this migration:
-- bootstrap-roles.sql in local/production, or the test setup.
--
-- Indexes, constraints, triggers, grants and owned sequences
-- move together with their tables. The trigger function is a
-- separate object and must be moved explicitly.

DO
$$
    BEGIN
        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace
                       WHERE nspname = 'audit') THEN
            RAISE EXCEPTION
                'Schema audit does not exist. Run the database preparation scripts first.';
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace
                       WHERE nspname = 'audit'
                         AND nspowner = (SELECT oid
                                         FROM pg_catalog.pg_roles
                                         WHERE rolname = current_user)) THEN
            RAISE EXCEPTION
                'Schema audit must be owned by the migration user %.',
                current_user;
        END IF;

        IF NOT pg_catalog.has_schema_privilege(current_user, 'audit', 'CREATE') THEN
            RAISE EXCEPTION
                'Flyway user % does not have CREATE privilege on schema audit.',
                current_user;
        END IF;
    END
$$;

ALTER TABLE core.audit_events
    SET SCHEMA audit;

ALTER TABLE core.audit_event_query_snapshots
    SET SCHEMA audit;

ALTER TABLE core.audit_event_query_snapshot_items
    SET SCHEMA audit;

ALTER FUNCTION core.audit_events_reject_change()
    SET SCHEMA audit;
