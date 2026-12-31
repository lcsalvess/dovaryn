-- ============================================================
-- Durable history of internal job executions
-- ============================================================
--
-- The operations schema must be provisioned before this migration:
-- bootstrap-roles.sql in local/production, or the test setup.

DO
$$
    BEGIN
        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace
                       WHERE nspname = 'operations') THEN
            RAISE EXCEPTION
                'Schema operations does not exist. Run the database preparation scripts first.';
        END IF;

        IF NOT EXISTS (SELECT 1
                       FROM pg_catalog.pg_namespace
                       WHERE nspname = 'operations'
                         AND nspowner = (SELECT oid
                                         FROM pg_catalog.pg_roles
                                         WHERE rolname = current_user)) THEN
            RAISE EXCEPTION
                'Schema operations must be owned by the migration user %.',
                current_user;
        END IF;

        IF NOT pg_catalog.has_schema_privilege(current_user, 'operations', 'CREATE') THEN
            RAISE EXCEPTION
                'Flyway user % does not have CREATE privilege on schema operations.',
                current_user;
        END IF;
    END
$$;

CREATE TABLE operations.job_executions
(
    id                BIGINT GENERATED ALWAYS AS IDENTITY,
    job_name          VARCHAR(60)    NOT NULL,
    execution_trigger VARCHAR(20)    NOT NULL DEFAULT 'SCHEDULED',
    status            VARCHAR(30)    NOT NULL DEFAULT 'RUNNING',
    -- Target date of a daily yield run; null for every other job.
    reference_date    DATE,
    started_at        TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at       TIMESTAMPTZ(6),
    processed_count   INTEGER        NOT NULL DEFAULT 0,
    affected_count    INTEGER        NOT NULL DEFAULT 0,
    failed_count      INTEGER        NOT NULL DEFAULT 0,
    -- Exception simple name only, never the message.
    error_type        VARCHAR(120),

    CONSTRAINT pk_job_executions PRIMARY KEY (id),
    CONSTRAINT ck_job_executions_job_name CHECK (job_name IN
                                                 ('BALANCE_RECONCILIATION', 'DAILY_YIELD', 'IDEMPOTENCY_CLEANUP',
                                                  'SNAPSHOT_CLEANUP')),
    CONSTRAINT ck_job_executions_trigger
        CHECK (execution_trigger IN ('SCHEDULED', 'STARTUP')),
    CONSTRAINT ck_job_executions_status CHECK (status IN
                                               ('RUNNING', 'SUCCEEDED', 'COMPLETED_WITH_FAILURES', 'FAILED', 'ABORTED',
                                                'ABANDONED')),
    CONSTRAINT ck_job_executions_reference_date
        CHECK ((job_name = 'DAILY_YIELD') = (reference_date IS NOT NULL)),
    CONSTRAINT ck_job_executions_finished_at
        CHECK ((status = 'RUNNING') = (finished_at IS NULL)),
    CONSTRAINT ck_job_executions_counts
        CHECK (processed_count >= 0 AND affected_count >= 0 AND failed_count >= 0),
    CONSTRAINT ck_job_executions_error_type CHECK (
        (error_type IS NULL OR (status IN ('FAILED', 'ABORTED')
            AND error_type ~ '^[A-Za-z_$][A-Za-z0-9_$]*$'))
            AND (status <> 'FAILED' OR error_type IS NOT NULL))
);

CREATE INDEX idx_job_executions_job_started_at
    ON operations.job_executions (job_name, started_at DESC);

CREATE TABLE operations.reconciliation_findings
(
    execution_id                     BIGINT  NOT NULL,
    account_id                       BIGINT  NOT NULL,
    balance_mismatch                 BOOLEAN NOT NULL,
    first_chain_break_transaction_id BIGINT,

    CONSTRAINT pk_reconciliation_findings PRIMARY KEY (execution_id, account_id),
    CONSTRAINT fk_reconciliation_findings_execution
        FOREIGN KEY (execution_id) REFERENCES operations.job_executions (id)
            ON DELETE CASCADE,
    CONSTRAINT fk_reconciliation_findings_account
        FOREIGN KEY (account_id) REFERENCES core.accounts (id),
    CONSTRAINT fk_reconciliation_findings_transaction
        FOREIGN KEY (first_chain_break_transaction_id) REFERENCES core.transactions (id),
    CONSTRAINT ck_reconciliation_findings_has_finding
        CHECK (balance_mismatch OR first_chain_break_transaction_id IS NOT NULL)
);

-- ============================================================
-- Reconciliation finding insert protection
-- ============================================================
--
-- Findings can only be associated with a running balance reconciliation.
-- A chain-break transaction must belong to the affected account.
--
-- FOR SHARE prevents a concurrent transition of the execution out of
-- RUNNING until the finding transaction completes. The runtime role
-- already has the SELECT and column-level UPDATE privileges required
-- to perform this validation; no SECURITY DEFINER is necessary.

CREATE FUNCTION operations.reconciliation_findings_guard_insert()
    RETURNS TRIGGER
    LANGUAGE plpgsql
    SECURITY INVOKER
    SET search_path = pg_catalog, pg_temp
AS
$$
DECLARE
    v_job_name               VARCHAR(60);
    v_status                 VARCHAR(30);
    v_transaction_account_id BIGINT;
BEGIN
    SELECT je.job_name, je.status
    INTO v_job_name, v_status
    FROM operations.job_executions AS je
    WHERE je.id = NEW.execution_id
        FOR SHARE;

    IF NOT FOUND THEN
        RAISE EXCEPTION
            'The referenced job execution does not exist.'
            USING ERRCODE = 'foreign_key_violation';
    END IF;

    IF v_job_name IS DISTINCT FROM 'BALANCE_RECONCILIATION' THEN
        RAISE EXCEPTION
            'Reconciliation findings require a balance reconciliation execution.'
            USING ERRCODE = 'check_violation';
    END IF;

    IF v_status IS DISTINCT FROM 'RUNNING' THEN
        RAISE EXCEPTION
            'Reconciliation findings cannot be added to a finished execution.'
            USING ERRCODE = 'check_violation';
    END IF;

    IF NEW.first_chain_break_transaction_id IS NOT NULL THEN
        SELECT t.account_id
        INTO v_transaction_account_id
        FROM core.transactions AS t
        WHERE t.id = NEW.first_chain_break_transaction_id;

        IF NOT FOUND THEN
            RAISE EXCEPTION
                'The referenced transaction does not exist.'
                USING ERRCODE = 'foreign_key_violation';
        END IF;

        IF v_transaction_account_id IS DISTINCT FROM NEW.account_id THEN
            RAISE EXCEPTION
                'The chain-break transaction must belong to the affected account.'
                USING ERRCODE = 'check_violation';
        END IF;
    END IF;

    RETURN NEW;
END
$$;

CREATE TRIGGER trg_reconciliation_findings_guard_insert
    BEFORE INSERT
    ON operations.reconciliation_findings
    FOR EACH ROW
EXECUTE FUNCTION operations.reconciliation_findings_guard_insert();

-- ============================================================
-- Job execution update protection
-- ============================================================
--
-- The database owns finished_at.
--
-- Executions can only be updated while RUNNING.
-- When an execution leaves RUNNING, finished_at is assigned
-- using the database clock.
--
-- Subsequent updates are rejected, regardless of the role
-- performing the operation.

CREATE FUNCTION operations.job_executions_guard_update()
    RETURNS TRIGGER
    LANGUAGE plpgsql
AS
$$
BEGIN
    IF OLD.status <> 'RUNNING' THEN
        RAISE EXCEPTION 'finished job executions cannot be updated'
            USING ERRCODE = 'restrict_violation';
    END IF;

    IF NEW.status = 'RUNNING' THEN
        NEW.finished_at := NULL;
    ELSE
        NEW.finished_at := clock_timestamp();
    END IF;

    RETURN NEW;
END
$$;

CREATE TRIGGER trg_job_executions_guard_update
    BEFORE UPDATE
    ON operations.job_executions
    FOR EACH ROW
EXECUTE FUNCTION operations.job_executions_guard_update();

-- ============================================================
-- Job execution retention floor
-- ============================================================
--
-- Retention floor: only executions finished more than 14 days
-- (336 hours) ago can be deleted.
--
-- Their findings are removed through ON DELETE CASCADE.
-- TRUNCATE is not covered; the runtime role does not hold it.

CREATE FUNCTION operations.job_executions_reject_recent_delete()
    RETURNS TRIGGER
    LANGUAGE plpgsql
AS
$$
BEGIN
    IF OLD.finished_at IS NULL
        OR OLD.finished_at > clock_timestamp() - INTERVAL '336 hours' THEN
        RAISE EXCEPTION 'recent job executions cannot be deleted'
            USING ERRCODE = 'restrict_violation';
    END IF;

    RETURN OLD;
END
$$;

CREATE TRIGGER trg_job_executions_retention_floor
    BEFORE DELETE
    ON operations.job_executions
    FOR EACH ROW
EXECUTE FUNCTION operations.job_executions_reject_recent_delete();

-- ============================================================
-- Controlled job execution history cleanup
-- ============================================================
--
-- The runtime role cannot DELETE directly from job_executions.
-- It must use this SECURITY DEFINER function.
--
-- The function enforces the 14-day minimum retention period
-- and preserves the most recent successful execution of each job.
--
-- Ownership must remain with dovaryn_migrator in production.

CREATE FUNCTION operations.delete_expired_job_executions(
    p_retention_seconds BIGINT
)
    RETURNS INTEGER
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
AS
$$
DECLARE
    deleted_count INTEGER;
BEGIN
    IF p_retention_seconds IS NULL
        OR p_retention_seconds < 1209600 THEN
        RAISE EXCEPTION
            'job history retention must be at least 14 days'
            USING ERRCODE = 'check_violation';
    END IF;

    DELETE
    FROM operations.job_executions AS execution
    WHERE execution.finished_at <
          pg_catalog.clock_timestamp() - pg_catalog.make_interval(
                  secs => p_retention_seconds::DOUBLE PRECISION
                                         )
      AND NOT EXISTS (SELECT 1
                      FROM (SELECT DISTINCT ON (history.job_name) history.id
                            FROM operations.job_executions AS history
                            WHERE history.status = 'SUCCEEDED'
                            ORDER BY history.job_name, history.finished_at DESC, history.id DESC) AS latest_successful
                      WHERE latest_successful.id = execution.id);

    GET DIAGNOSTICS deleted_count = ROW_COUNT;

    RETURN deleted_count;
END
$$;

-- Revoke the default PUBLIC execution privilege.
-- Environment-specific runtime privileges are applied by the
-- afterMigrate__apply_runtime_privileges.sql callback.

REVOKE ALL
    ON FUNCTION operations.delete_expired_job_executions(BIGINT)
    FROM PUBLIC;
