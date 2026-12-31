package com.lcsalvess.dovaryn.specialized.database;

import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.ALLOWED_RUNTIME_SQL;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.AUDIT_SCHEMA;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.CORE_SCHEMA;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.DENIED_RUNTIME_SQL;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.INSERTABLE_JOB_EXECUTION_COLUMNS;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.INSERTABLE_TABLES;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.INSERTABLE_USER_COLUMNS;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.OPERATIONS_SCHEMA;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.PERMISSION_DENIED;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.specialized.database.support.privilege.AbstractLeastPrivilegeSmokeTest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Verifies the least-privilege GRANT/REVOKE policy for the runtime database role.
 */
class RuntimePrivilegePolicySmokeTests extends AbstractLeastPrivilegeSmokeTest {

  @Test
  @DisplayName("Runtime role can use but not create in the audit schema")
  void shouldRestrictRuntimeAuditSchemaPrivileges() throws SQLException {
    String sql =
        """
        SELECT
            has_schema_privilege(current_user, '%s', 'USAGE'),
            has_schema_privilege(current_user, '%s', 'CREATE')
        """.formatted(AUDIT_SCHEMA, AUDIT_SCHEMA);

    try (Connection connection = openAppConnection();
         Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {

      assertTrue(resultSet.next());

      assertTrue(resultSet.getBoolean(1), "Runtime role must have USAGE on audit.");
      assertFalse(resultSet.getBoolean(2), "Runtime role must not have CREATE on audit.");
    }
  }

  @Test
  @DisplayName("Runtime role has only the permitted operations privileges")
  void shouldRestrictRuntimeOperationsPrivileges() throws SQLException {
    String sql =
        """
        SELECT
            has_schema_privilege(current_user, 'operations', 'USAGE')
                AND has_table_privilege(
                    current_user, 'operations.job_executions', 'SELECT')
                AND has_column_privilege(
                    current_user, 'operations.job_executions', 'job_name', 'INSERT')
                AND has_column_privilege(
                    current_user, 'operations.job_executions', 'execution_trigger', 'INSERT')
                AND has_column_privilege(
                    current_user, 'operations.job_executions', 'reference_date', 'INSERT')
                AND has_column_privilege(
                    current_user, 'operations.job_executions', 'status', 'UPDATE')
                AND has_column_privilege(
                    current_user, 'operations.job_executions', 'processed_count', 'UPDATE')
                AND has_column_privilege(
                    current_user, 'operations.job_executions', 'affected_count', 'UPDATE')
                AND has_column_privilege(
                    current_user, 'operations.job_executions', 'failed_count', 'UPDATE')
                AND has_column_privilege(
                    current_user, 'operations.job_executions', 'error_type', 'UPDATE')
                AND has_table_privilege(
                    current_user, 'operations.reconciliation_findings', 'INSERT')
                AND has_function_privilege(
                    current_user,
                    'operations.delete_expired_job_executions(bigint)',
                    'EXECUTE'),

            has_schema_privilege(current_user, 'operations', 'CREATE')
                OR has_table_privilege(
                    current_user, 'operations.job_executions', 'DELETE')
                OR has_table_privilege(
                    current_user, 'operations.job_executions', 'TRUNCATE')
                OR has_column_privilege(
                    current_user, 'operations.job_executions', 'status', 'INSERT')
                OR has_column_privilege(
                    current_user, 'operations.job_executions', 'id', 'INSERT, UPDATE')
                OR has_column_privilege(
                    current_user, 'operations.job_executions', 'started_at', 'INSERT, UPDATE')
                OR has_column_privilege(
                    current_user, 'operations.job_executions', 'finished_at', 'INSERT, UPDATE')
                OR has_column_privilege(
                    current_user, 'operations.job_executions', 'job_name', 'UPDATE')
                OR has_column_privilege(
                    current_user, 'operations.job_executions', 'execution_trigger', 'UPDATE')
                OR has_column_privilege(
                    current_user, 'operations.job_executions', 'reference_date', 'UPDATE')
                OR has_table_privilege(
                    current_user, 'operations.reconciliation_findings',
                    'SELECT, UPDATE, DELETE, TRUNCATE')
        """;

    try (Connection connection = openAppConnection();
         Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {

      assertTrue(resultSet.next());

      assertTrue(resultSet.getBoolean(1), "A required operations privilege is missing.");
      assertFalse(resultSet.getBoolean(2), "Runtime role has excessive operations privileges.");
    }
  }

  @Test
  @DisplayName("Runtime role has only the required schema privileges")
  void shouldRestrictRuntimeSchemaPrivileges() throws SQLException {
    String sql =
        """
        SELECT
            has_schema_privilege(current_user, 'core', 'USAGE'),
            has_schema_privilege(current_user, 'core', 'CREATE'),
            has_schema_privilege(current_user, 'flyway', 'USAGE'),
            has_schema_privilege(current_user, 'flyway', 'CREATE'),
            has_schema_privilege(current_user, 'public', 'CREATE'),
            has_schema_privilege(current_user, 'audit', 'USAGE'),
            has_schema_privilege(current_user, 'audit', 'CREATE'),
            has_schema_privilege(current_user, 'operations', 'USAGE'),
            has_schema_privilege(current_user, 'operations', 'CREATE')
        """;

    try (Connection connection = openAppConnection();
         Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {

      assertTrue(resultSet.next());

      assertTrue(resultSet.getBoolean(1), "Runtime role must have USAGE on core.");
      assertFalse(resultSet.getBoolean(2), "Runtime role must not have CREATE on core.");
      assertFalse(resultSet.getBoolean(3), "Runtime role must not have USAGE on flyway.");
      assertFalse(resultSet.getBoolean(4), "Runtime role must not have CREATE on flyway.");
      assertFalse(resultSet.getBoolean(5), "Runtime role must not have CREATE on public.");
      assertTrue(resultSet.getBoolean(6), "Runtime role must have USAGE on audit.");
      assertFalse(resultSet.getBoolean(7), "Runtime role must not have CREATE on audit.");
      assertTrue(resultSet.getBoolean(8), "Runtime role must have USAGE on operations.");
      assertFalse(resultSet.getBoolean(9), "Runtime role must not have CREATE on operations.");
    }
  }

  @Test
  @DisplayName("Runtime role can lock the base account table with FOR UPDATE")
  void shouldLockAccountBaseTable() {
    assertDoesNotThrow(() -> executeAsApp(
        "SELECT id FROM " + CORE_SCHEMA + ".accounts FOR UPDATE"
    ));
  }

  @Test
  @DisplayName("Runtime role can lock job executions with FOR SHARE")
  void shouldLockJobExecutionForShare() {
    assertDoesNotThrow(() -> executeAsApp(
        "SELECT id FROM " + OPERATIONS_SCHEMA + ".job_executions FOR SHARE"
    ));
  }

  @Test
  @DisplayName("Runtime role can do the work it needs")
  void shouldAllowRuntimeOperations() {
    for (String sql : ALLOWED_RUNTIME_SQL) {
      assertDoesNotThrow(
          () -> executeAsApp(sql),
          () -> "Expected to be allowed: " + sql
      );
    }
  }

  @Test
  @DisplayName("Runtime role has INSERT privileges on required tables and user columns")
  void shouldHaveRequiredInsertPrivileges() throws SQLException {
    for (String table : INSERTABLE_TABLES) {
      assertTrue(
          privilegeQueries.appHasTablePrivilege(table, "INSERT"),
          () -> "Expected INSERT privilege on: " + table
      );
    }

    for (String column : INSERTABLE_JOB_EXECUTION_COLUMNS) {
      assertTrue(
          privilegeQueries.appHasColumnPrivilege(
              OPERATIONS_SCHEMA + ".job_executions",
              column,
              "INSERT"
          ),
          () -> "Expected INSERT privilege on operations.job_executions." + column
      );
    }

    assertFalse(
        privilegeQueries.appHasTablePrivilege(
            OPERATIONS_SCHEMA + ".job_executions",
            "INSERT"
        ),
        "Runtime role must not have table-level INSERT on job_executions."
    );

    assertFalse(
        privilegeQueries.appHasColumnPrivilege(
            OPERATIONS_SCHEMA + ".job_executions",
            "finished_at",
            "INSERT"
        ),
        "Runtime role must not insert finished_at."
    );

    assertFalse(
        privilegeQueries.appHasColumnPrivilege(
            OPERATIONS_SCHEMA + ".job_executions",
            "status",
            "INSERT"
        ),
        "Runtime role must not explicitly insert status."
    );

    for (String column : INSERTABLE_USER_COLUMNS) {
      assertTrue(
          privilegeQueries.appHasColumnPrivilege(
              CORE_SCHEMA + ".users",
              column,
              "INSERT"
          ),
          () -> "Expected INSERT privilege on " + CORE_SCHEMA + ".users." + column
      );
    }

    assertFalse(
        privilegeQueries.appHasTablePrivilege(CORE_SCHEMA + ".users", "INSERT"),
        "The runtime role must not have table-level INSERT on users."
    );

    assertFalse(
        privilegeQueries.appHasColumnPrivilege(
            CORE_SCHEMA + ".users",
            "user_type",
            "INSERT"
        ),
        "The runtime role must not be allowed to insert user_type."
    );

    assertFalse(
        privilegeQueries.appHasColumnPrivilege(
            CORE_SCHEMA + ".users",
            "full_name",
            "UPDATE"
        ),
        "The runtime role must not be allowed to update full_name."
    );

    for (String privilege : List.of("USAGE", "SELECT", "UPDATE")) {
      assertFalse(
          privilegeQueries.appHasSequencePrivilege(
              CORE_SCHEMA + ".employee_id_seq",
              privilege
          ),
          () -> "The runtime role must not have "
              + privilege + " on employee_id_seq."
      );
    }
  }

  @Test
  @DisplayName("Runtime role is denied everything beyond its policy")
  void shouldDenyOperationsOutsidePolicy() {
    for (String sql : DENIED_RUNTIME_SQL) {
      SQLException exception = assertThrows(
          SQLException.class,
          () -> executeAsApp(sql),
          "Expected to be denied: " + sql
      );

      assertEquals(
          PERMISSION_DENIED,
          exception.getSQLState(),
          "Expected permission denied (42501) for: " + sql
      );
    }
  }
}
