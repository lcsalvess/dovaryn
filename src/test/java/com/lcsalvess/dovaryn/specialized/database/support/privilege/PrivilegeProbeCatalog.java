package com.lcsalvess.dovaryn.specialized.database.support.privilege;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * Centralizes schema object inventories, SQL probes, and privilege-tampering
 * statements used by the least-privilege smoke tests.
 */
public final class PrivilegeProbeCatalog {

  public static final String PERMISSION_DENIED = "42501";
  public static final String CHECK_VIOLATION = "23514";

  public static final String CORE_SCHEMA = "core";
  public static final String LEGACY_CORE_SCHEMA = "dovaryn_core";
  public static final String FLYWAY_SCHEMA = "flyway";
  public static final String AUDIT_SCHEMA = "audit";
  public static final String OPERATIONS_SCHEMA = "operations";

  public static final String OPERATIONS_CLEANUP_FUNCTION =
      "delete_expired_job_executions(bigint)";
  public static final String OPERATIONS_FINDING_GUARD_FUNCTION =
      "reconciliation_findings_guard_insert()";

  public static final long MINIMUM_RETENTION_SECONDS = 1_209_600L;

  public static final List<String> AUDIT_SCHEMA_RELATIONS = List.of(
      "audit_events",
      "audit_event_query_snapshots",
      "audit_event_query_snapshot_items",
      "audit_events_id_seq"
  );

  public static final List<String> OPERATIONS_SCHEMA_RELATIONS = List.of(
      "job_executions",
      "reconciliation_findings"
  );

  public static final List<String> OPERATIONS_SCHEMA_FUNCTIONS = List.of(
      "job_executions_guard_update()",
      "job_executions_reject_recent_delete()",
      OPERATIONS_FINDING_GUARD_FUNCTION,
      OPERATIONS_CLEANUP_FUNCTION
  );

  public static final List<String> DEDICATED_SCHEMA_RELATIONS = List.of(
      "accounts",
      "addresses",
      "checking_accounts",
      "clients",
      "savings_accounts",
      "transaction_idempotency_requests",
      "transactions",
      "users",
      "account_number_seq",
      "employee_id_seq"
  );

  public static final List<String> DEDICATED_SCHEMA_FUNCTIONS = List.of(
      "trim_java(text)",
      "next_employee_id()",
      "transactions_reject_change()",
      "validate_user_identity_before_insert()",
      "prevent_user_identity_update()",
      "protect_system_migration_identity()"
  );

  public static final List<String> INSERTABLE_TABLES = List.of(
      CORE_SCHEMA + ".accounts",
      CORE_SCHEMA + ".addresses",
      AUDIT_SCHEMA + ".audit_events",
      AUDIT_SCHEMA + ".audit_event_query_snapshots",
      AUDIT_SCHEMA + ".audit_event_query_snapshot_items",
      CORE_SCHEMA + ".checking_accounts",
      CORE_SCHEMA + ".clients",
      CORE_SCHEMA + ".savings_accounts",
      CORE_SCHEMA + ".transactions",
      CORE_SCHEMA + ".transaction_idempotency_requests",
      OPERATIONS_SCHEMA + ".reconciliation_findings"
  );

  public static final List<String> INSERTABLE_JOB_EXECUTION_COLUMNS = List.of(
      "job_name",
      "execution_trigger",
      "reference_date"
  );

  public static final List<String> INSERTABLE_USER_COLUMNS = List.of(
      "employee_id",
      "full_name",
      "username",
      "email",
      "password",
      "role",
      "active",
      "token_version",
      "created_at",
      "updated_at"
  );

  public static final List<String> TRIGGER_FUNCTIONS = List.of(
      AUDIT_SCHEMA + ".audit_events_reject_change()",
      CORE_SCHEMA + ".transactions_reject_change()",
      CORE_SCHEMA + ".validate_user_identity_before_insert()",
      CORE_SCHEMA + ".prevent_user_identity_update()",
      CORE_SCHEMA + ".protect_system_migration_identity()",
      OPERATIONS_SCHEMA + ".job_executions_guard_update()",
      OPERATIONS_SCHEMA + ".job_executions_reject_recent_delete()",
      OPERATIONS_SCHEMA + "." + OPERATIONS_FINDING_GUARD_FUNCTION
  );

  public static final List<String> ALLOWED_RUNTIME_SQL = List.of(
      "SELECT 1 FROM core.accounts LIMIT 1",
      "SELECT 1 FROM core.addresses LIMIT 1",
      "SELECT 1 FROM audit.audit_events LIMIT 1",
      "SELECT 1 FROM audit.audit_event_query_snapshots LIMIT 1",
      "SELECT 1 FROM audit.audit_event_query_snapshot_items LIMIT 1",
      "SELECT 1 FROM core.checking_accounts LIMIT 1",
      "SELECT 1 FROM core.clients LIMIT 1",
      "SELECT 1 FROM core.savings_accounts LIMIT 1",
      "SELECT 1 FROM core.transactions LIMIT 1",
      "SELECT 1 FROM core.users LIMIT 1",
      "SELECT 1 FROM operations.job_executions LIMIT 1",

      "UPDATE core.accounts "
          + "SET balance = balance, status = status WHERE false",
      "UPDATE core.clients "
          + "SET name = name, email = email, phone_number = phone_number "
          + "WHERE false",
      "UPDATE core.addresses SET "
          + "city = city, "
          + "complement = complement, "
          + "neighborhood = neighborhood, "
          + "postal_code = postal_code, "
          + "state = state, "
          + "street_name = street_name, "
          + "street_number = street_number "
          + "WHERE false",
      "UPDATE core.savings_accounts "
          + "SET last_yield_date = last_yield_date, "
          + "last_yield_processed_date = last_yield_processed_date "
          + "WHERE false",
      "UPDATE core.users "
          + "SET password = password, "
          + "active = active, "
          + "token_version = token_version, "
          + "updated_at = updated_at, "
          + "role = role "
          + "WHERE false",
      """
      INSERT INTO operations.job_executions (
          job_name,
          execution_trigger,
          reference_date
      )
      SELECT
          'BALANCE_RECONCILIATION',
          'SCHEDULED',
          NULL
      WHERE FALSE
      """,
      """
      UPDATE operations.job_executions
      SET status = status,
          processed_count = processed_count,
          affected_count = affected_count,
          failed_count = failed_count,
          error_type = error_type
      WHERE FALSE
      """,
      """
      INSERT INTO operations.reconciliation_findings (
          execution_id,
          account_id,
          balance_mismatch
      )
      SELECT 1, 1, TRUE
      WHERE FALSE
      """,
      "SELECT core.next_employee_id()",
      "SELECT core.trim_java('  privilege-probe  ')",
      "DELETE FROM audit.audit_event_query_snapshots WHERE false",
      "DELETE FROM audit.audit_event_query_snapshot_items WHERE false",
      "UPDATE core.transaction_idempotency_requests "
          + "SET created_at = created_at WHERE false",
      "DELETE FROM core.transaction_idempotency_requests WHERE false",
      "SELECT nextval('core.account_number_seq')"
  );

  public static final List<String> DENIED_RUNTIME_SQL = List.of(
      "DELETE FROM core.transactions WHERE false",
      "UPDATE core.transactions SET amount = amount WHERE false",
      "DELETE FROM audit.audit_events WHERE false",
      "UPDATE audit.audit_events SET outcome = outcome WHERE false",
      "UPDATE audit.audit_event_query_snapshots "
          + "SET expires_at = expires_at WHERE false",
      "UPDATE audit.audit_event_query_snapshot_items "
          + "SET position = position WHERE false",
      "TRUNCATE TABLE audit.audit_event_query_snapshots, "
          + "audit.audit_event_query_snapshot_items",
      "DELETE FROM core.accounts WHERE false",
      "DELETE FROM core.users WHERE false",
      "DELETE FROM core.clients WHERE false",
      "DELETE FROM core.checking_accounts WHERE false",
      "TRUNCATE TABLE core.transactions",
      "TRUNCATE TABLE audit.audit_events",
      "TRUNCATE TABLE core.accounts CASCADE",
      "DELETE FROM core.addresses WHERE false",
      "DELETE FROM core.savings_accounts WHERE false",
      "DELETE FROM operations.job_executions WHERE false",
      "TRUNCATE TABLE operations.job_executions",
      "UPDATE operations.job_executions "
          + "SET finished_at = finished_at WHERE false",
      """
      INSERT INTO operations.job_executions (
          job_name,
          execution_trigger,
          finished_at
      )
      VALUES (
          'BALANCE_RECONCILIATION',
          'SCHEDULED',
          CURRENT_TIMESTAMP
      )
      """,
      "UPDATE operations.job_executions SET job_name = job_name WHERE false",
      "UPDATE operations.job_executions "
          + "SET execution_trigger = execution_trigger WHERE false",
      "UPDATE operations.job_executions "
          + "SET reference_date = reference_date WHERE false",
      "UPDATE operations.job_executions SET started_at = started_at WHERE false",
      "SELECT 1 FROM operations.reconciliation_findings",
      "UPDATE operations.reconciliation_findings "
          + "SET balance_mismatch = balance_mismatch WHERE false",
      "DELETE FROM operations.reconciliation_findings WHERE false",
      "TRUNCATE TABLE operations.reconciliation_findings",
      "UPDATE core.accounts SET id = id WHERE false",
      "UPDATE core.accounts SET client_id = client_id WHERE false",
      "UPDATE core.accounts SET account_number = account_number WHERE false",
      "UPDATE core.accounts SET account_digit = account_digit WHERE false",
      "UPDATE core.accounts SET account_type = account_type WHERE false",
      "UPDATE core.clients SET cpf = cpf WHERE false",
      "UPDATE core.clients SET address_id = address_id WHERE false",
      "UPDATE core.addresses SET id = id WHERE false",
      "UPDATE core.savings_accounts SET id = id WHERE false",
      "UPDATE core.users SET username = username WHERE false",
      "UPDATE core.users SET email = email WHERE false",
      "UPDATE core.users SET full_name = full_name WHERE false",
      "UPDATE core.users SET created_at = created_at WHERE false",
      "UPDATE core.users SET employee_id = employee_id WHERE false",
      "UPDATE core.users SET user_type = user_type WHERE false",
      "UPDATE core.checking_accounts SET id = id WHERE false",
      """
      INSERT INTO core.users (
          employee_id,
          full_name,
          username,
          email,
          password,
          user_type,
          role,
          active,
          token_version,
          created_at,
          updated_at
      )
      VALUES (
          'EMP-999999',
          'Joe Doe',
          'privilege-probe',
          'privilege-probe@example.com',
          'encoded-password',
          'HUMAN',
          'EMPLOYEE',
          TRUE,
          0,
          CURRENT_TIMESTAMP,
          CURRENT_TIMESTAMP
      )
      """,
      "SELECT nextval('core.employee_id_seq')",
      "SELECT 1 FROM flyway.flyway_schema_history LIMIT 1",
      "CREATE TABLE core.privilege_smoke_probe (id integer)",
      "CREATE TABLE flyway.privilege_smoke_probe (id integer)",
      "CREATE TABLE audit.privilege_smoke_probe (id integer)",
      "CREATE TABLE operations.privilege_smoke_probe (id integer)",
      "CREATE TABLE public.privilege_smoke_probe (id integer)",
      "SELECT dovaryn_admin.revoke_migrator_create_on_public()",
      "SELECT operations.job_executions_guard_update()",
      "SELECT operations.job_executions_reject_recent_delete()",
      "SELECT operations.reconciliation_findings_guard_insert()"
  );

  private PrivilegeProbeCatalog() {
  }

  /**
   * Executes privilege-tampering statements against the configured runtime role.
   *
   * @param statement   JDBC statement used to execute the GRANT commands
   * @param appUsername runtime role whose privileges are deliberately altered
   * @throws SQLException             if a privilege-tampering statement fails
   * @throws IllegalArgumentException if the runtime role identifier is invalid
   */
  public static void grantTamperedRuntimePrivileges(
      Statement statement,
      String appUsername
  ) throws SQLException {
    String quotedAppUser = quoteIdentifier(appUsername);

    executeGrant(
        statement,
        "GRANT DELETE ON TABLE core.transactions TO ",
        quotedAppUser
    );
    executeGrant(
        statement,
        "GRANT EXECUTE ON FUNCTION audit.audit_events_reject_change() TO ",
        quotedAppUser
    );

    statement.execute(
        "GRANT EXECUTE ON FUNCTION core.trim_java(TEXT) TO PUBLIC"
    );

    executeGrant(
        statement,
        "GRANT DELETE ON TABLE operations.job_executions TO ",
        quotedAppUser
    );
    executeGrant(
        statement,
        "GRANT UPDATE (finished_at) ON TABLE operations.job_executions TO ",
        quotedAppUser
    );
    executeGrant(
        statement,
        "GRANT DELETE ON TABLE operations.reconciliation_findings TO ",
        quotedAppUser
    );
    executeGrant(
        statement,
        "GRANT EXECUTE ON FUNCTION "
            + "operations.job_executions_guard_update() TO ",
        quotedAppUser
    );
    executeGrant(
        statement,
        "GRANT EXECUTE ON FUNCTION "
            + "operations.reconciliation_findings_guard_insert() TO ",
        quotedAppUser
    );

    statement.execute(
        "GRANT EXECUTE ON FUNCTION "
            + "operations.reconciliation_findings_guard_insert() TO PUBLIC"
    );
    statement.execute(
        "GRANT EXECUTE ON FUNCTION "
            + "operations.delete_expired_job_executions(BIGINT) TO PUBLIC"
    );
  }

  /**
   * Executes a GRANT statement using an already quoted SQL identifier.
   *
   * @param statement        JDBC statement used to execute the command
   * @param sql              SQL command prefix
   * @param quotedIdentifier safely quoted SQL identifier
   * @throws SQLException if the command fails
   */
  private static void executeGrant(
      Statement statement,
      String sql,
      String quotedIdentifier
  ) throws SQLException {
    statement.execute(sql + quotedIdentifier);
  }

  /**
   * Quotes a PostgreSQL identifier, escaping embedded double quotes.
   *
   * @param identifier identifier to quote
   * @return safely quoted SQL identifier
   * @throws IllegalArgumentException if the identifier is null or blank
   */
  private static String quoteIdentifier(String identifier) {
    if (identifier == null || identifier.isBlank()) {
      throw new IllegalArgumentException(
          "SQL identifier must not be null or blank"
      );
    }

    return "\"" + identifier.replace("\"", "\"\"") + "\"";
  }
}
