package com.lcsalvess.dovaryn.specialized.database;

import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.AUDIT_SCHEMA;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.CORE_SCHEMA;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.FLYWAY_SCHEMA;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.OPERATIONS_CLEANUP_FUNCTION;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.OPERATIONS_FINDING_GUARD_FUNCTION;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.OPERATIONS_SCHEMA;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.PERMISSION_DENIED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.specialized.database.support.privilege.AbstractLeastPrivilegeSmokeTest;
import com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog;
import com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeTestMigrationRunner;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Verifies runtime privilege behavior, controlled cleanup, tampering recovery, and defaults.
 */
class PrivilegeLifecycleAndBehaviorSmokeTests extends AbstractLeastPrivilegeSmokeTest {

  @Test
  @DisplayName("Runtime can execute controlled cleanup and preserve latest successful execution")
  void shouldAllowRuntimeRoleToExecuteControlledCleanup() throws SQLException {
    List<Long> executionIds = insertExpiredSuccessfulExecutions();

    try {
      assertEquals(
          2,
          executionIds.size(),
          "Two historical successful executions must be inserted."
      );

      long oldestExecutionId = executionIds.get(0);
      long latestSuccessfulExecutionId = executionIds.get(1);

      int deletedCount = executeCleanupAsApp();

      assertTrue(
          deletedCount >= 1,
          "The runtime role must delete expired job history through the controlled function."
      );

      assertNull(
          findJobExecutionStatusAsMigrator(oldestExecutionId),
          "The older successful execution must be deleted."
      );

      assertEquals(
          "SUCCEEDED",
          findJobExecutionStatusAsMigrator(latestSuccessfulExecutionId),
          "The latest successful execution must be preserved."
      );
    } finally {
      deleteJobExecutionsAsMigrator(executionIds);
    }
  }

  @Test
  @DisplayName("Java-compatible trim removes boundary characters U+0001 through U+0020")
  void shouldMatchJavaTrimBehavior() throws SQLException {
    String sql =
        """
        WITH boundary_chars AS (
            SELECT
                string_agg(
                    chr(code_point),
                    '' ORDER BY code_point
                ) AS leading_chars,
                string_agg(
                    chr(code_point),
                    '' ORDER BY code_point DESC
                ) AS trailing_chars
            FROM generate_series(1, 32) AS code_points(code_point)
        )
        SELECT
            core.trim_java(
                leading_chars || 'value' || trailing_chars
            ),
            core.trim_java(
                'left' || chr(9) || 'right'
            ),
            core.trim_java(
                chr(33) || 'value' || chr(33)
            )
        FROM boundary_chars
        """;

    try (Connection connection = openAppConnection();
         Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {

      assertTrue(resultSet.next());

      assertEquals(
          "value",
          resultSet.getString(1),
          "All boundary characters U+0001 through U+0020 must be removed."
      );

      assertEquals(
          "left\tright",
          resultSet.getString(2),
          "Whitespace inside the string must be preserved."
      );

      assertEquals(
          "!value!",
          resultSet.getString(3),
          "Characters above U+0020 must not be removed."
      );

      assertFalse(resultSet.next());
    }
  }

  @Test
  @DisplayName("Privileges are reapplied after being tampered with")
  void shouldReapplyPrivilegesOnNextMigrate() throws SQLException {
    try (Connection connection = openMigratorConnection();
         Statement statement = connection.createStatement()) {
      PrivilegeProbeCatalog.grantTamperedRuntimePrivileges(
          statement,
          credentials.appUsername()
      );
    }

    PrivilegeTestMigrationRunner.migrateWithCallbacks(
        credentials,
        FLYWAY_SCHEMA
    );

    SQLException exception = assertThrows(
        SQLException.class,
        () -> executeAsApp(
            "DELETE FROM " + CORE_SCHEMA + ".transactions WHERE false"
        )
    );

    assertEquals(PERMISSION_DENIED, exception.getSQLState());

    assertFalse(
        privilegeQueries.appCanExecuteFunction(
            AUDIT_SCHEMA + ".audit_events_reject_change()"
        ),
        "The callback must revoke unexpected EXECUTE privileges on trigger functions."
    );

    assertTrue(
        privilegeQueries.appCanExecuteFunction(CORE_SCHEMA + ".trim_java(text)"),
        "The callback must preserve the required runtime EXECUTE grant on trim_java(TEXT)."
    );

    assertFalse(
        privilegeQueries.publicCanExecuteFunction(CORE_SCHEMA + ".trim_java(text)"),
        "The callback must revoke unexpected EXECUTE privileges granted to PUBLIC."
    );

    assertFalse(
        privilegeQueries.appHasTablePrivilege(
            OPERATIONS_SCHEMA + ".job_executions",
            "DELETE"
        ),
        "The callback must revoke unexpected DELETE privileges on job_executions."
    );

    assertFalse(
        privilegeQueries.appHasColumnPrivilege(
            OPERATIONS_SCHEMA + ".job_executions",
            "finished_at",
            "UPDATE"
        ),
        "The callback must revoke unexpected UPDATE privileges on finished_at."
    );

    assertFalse(
        privilegeQueries.appHasTablePrivilege(
            OPERATIONS_SCHEMA + ".reconciliation_findings",
            "DELETE"
        ),
        "The callback must revoke unexpected DELETE privileges on reconciliation_findings."
    );

    assertFalse(
        privilegeQueries.appCanExecuteFunction(
            OPERATIONS_SCHEMA + ".job_executions_guard_update()"
        ),
        "The callback must revoke direct execution of operations trigger functions."
    );

    assertFalse(
        privilegeQueries.appCanExecuteFunction(
            OPERATIONS_SCHEMA + "." + OPERATIONS_FINDING_GUARD_FUNCTION
        ),
        "The callback must revoke direct execution of the reconciliation finding trigger function."
    );

    assertFalse(
        privilegeQueries.publicCanExecuteFunction(
            OPERATIONS_SCHEMA + "." + OPERATIONS_FINDING_GUARD_FUNCTION
        ),
        "The callback must revoke PUBLIC execution of the reconciliation finding trigger function."
    );

    assertTrue(
        privilegeQueries.appCanExecuteFunction(
            OPERATIONS_SCHEMA + "." + OPERATIONS_CLEANUP_FUNCTION
        ),
        "The callback must restore the required cleanup function grant."
    );

    assertFalse(
        privilegeQueries.publicCanExecuteFunction(
            OPERATIONS_SCHEMA + "." + OPERATIONS_CLEANUP_FUNCTION
        ),
        "The callback must revoke PUBLIC execution of the cleanup function."
    );

    assertFalse(
        privilegeQueries.migratorCanCreateInPublic(),
        "The callback must keep public closed after subsequent migrations."
    );
  }

  @Test
  @DisplayName("Objects created later are closed to the runtime role until granted")
  void shouldNotGrantPrivilegesOnObjectsCreatedLater() throws SQLException {
    try (Connection connection = openMigratorConnection();
         Statement statement = connection.createStatement()) {

      dropDefaultProbeObjects(statement);

      try {
        statement.execute(
            "CREATE TABLE " + CORE_SCHEMA + ".privilege_default_probe (id integer)"
        );
        statement.execute(
            "CREATE SEQUENCE " + CORE_SCHEMA + ".privilege_default_probe_seq"
        );
        statement.execute(
            """
            CREATE FUNCTION %s.privilege_default_probe()
            RETURNS integer
            LANGUAGE sql
            AS 'SELECT 1'
            """.formatted(CORE_SCHEMA)
        );

        for (String privilege : List.of("SELECT", "INSERT", "UPDATE", "DELETE")) {
          assertFalse(
              privilegeQueries.appHasTablePrivilege(
                  CORE_SCHEMA + ".privilege_default_probe",
                  privilege
              ),
              () -> "A new table must not default to " + privilege
          );
        }

        for (String privilege : List.of("USAGE", "SELECT", "UPDATE")) {
          assertFalse(
              privilegeQueries.appHasSequencePrivilege(
                  CORE_SCHEMA + ".privilege_default_probe_seq",
                  privilege
              ),
              () -> "A new sequence must not default to " + privilege
          );
        }

        assertFalse(
            privilegeQueries.appCanExecuteFunction(
                CORE_SCHEMA + ".privilege_default_probe()"
            ),
            "A new function must not grant EXECUTE to the runtime role."
        );

        SQLException exception = assertThrows(
            SQLException.class,
            () -> executeAsApp(
                "SELECT " + CORE_SCHEMA + ".privilege_default_probe()"
            ),
            "Runtime role must not execute a newly created function."
        );

        assertEquals(
            PERMISSION_DENIED,
            exception.getSQLState(),
            "Expected permission denied (42501) for the new function."
        );
      } finally {
        dropDefaultProbeObjects(statement);
      }
    }
  }

  private static void dropDefaultProbeObjects(Statement statement) throws SQLException {
    statement.execute(
        "DROP TABLE IF EXISTS " + CORE_SCHEMA + ".privilege_default_probe"
    );
    statement.execute(
        "DROP SEQUENCE IF EXISTS " + CORE_SCHEMA + ".privilege_default_probe_seq"
    );
    statement.execute(
        "DROP FUNCTION IF EXISTS " + CORE_SCHEMA + ".privilege_default_probe()"
    );
  }

  private static List<Long> insertExpiredSuccessfulExecutions() throws SQLException {
    String sql =
        """
        WITH inserted AS (
            INSERT INTO operations.job_executions (
                job_name,
                execution_trigger,
                status,
                started_at,
                finished_at
            )
            VALUES
                (
                    'SNAPSHOT_CLEANUP',
                    'SCHEDULED',
                    'SUCCEEDED',
                    CURRENT_TIMESTAMP - INTERVAL '16 days',
                    CURRENT_TIMESTAMP - INTERVAL '15 days'
                ),
                (
                    'SNAPSHOT_CLEANUP',
                    'SCHEDULED',
                    'SUCCEEDED',
                    CURRENT_TIMESTAMP - INTERVAL '15 days',
                    CURRENT_TIMESTAMP - INTERVAL '14 days 12 hours'
                )
            RETURNING id, finished_at
        )
        SELECT id
        FROM inserted
        ORDER BY finished_at
        """;

    List<Long> executionIds = new ArrayList<>();

    try (Connection connection = openMigratorConnection();
         Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {

      while (resultSet.next()) {
        executionIds.add(resultSet.getLong(1));
      }
    }

    return executionIds;
  }

  private static int executeCleanupAsApp() throws SQLException {
    String sql = "SELECT operations.delete_expired_job_executions(?)";

    try (Connection connection = openAppConnection();
         PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setLong(1, PrivilegeProbeCatalog.MINIMUM_RETENTION_SECONDS);

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(resultSet.next(), "The cleanup function must return a deleted-row count.");
        int deletedCount = resultSet.getInt(1);
        assertFalse(resultSet.next(), "The cleanup function must return exactly one row.");
        return deletedCount;
      }
    }
  }

  private static String findJobExecutionStatusAsMigrator(long executionId) throws SQLException {
    String sql = "SELECT status FROM operations.job_executions WHERE id = ?";

    try (Connection connection = openMigratorConnection();
         PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setLong(1, executionId);

      try (ResultSet resultSet = statement.executeQuery()) {
        if (resultSet.next()) {
          return resultSet.getString(1);
        }
        return null;
      }
    }
  }

  private static void deleteJobExecutionsAsMigrator(List<Long> executionIds)
      throws SQLException {

    if (executionIds.isEmpty()) {
      return;
    }

    String sql = "DELETE FROM operations.job_executions WHERE id = ?";

    try (Connection connection = openMigratorConnection();
         PreparedStatement statement = connection.prepareStatement(sql)) {
      for (Long executionId : executionIds) {
        statement.setLong(1, executionId);
        statement.addBatch();
      }

      statement.executeBatch();
    }
  }
}
