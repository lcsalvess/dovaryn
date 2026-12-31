package com.lcsalvess.dovaryn.specialized.database;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeQueries;
import com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeTestCredentials;
import com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeTestMigrationRunner;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Verifies against a real PostgreSQL instance that the schema migrated as
 * {@code dovaryn_migrator}, including the runtime privilege callback,
 * grants {@code dovaryn_api} exactly what the application needs.
 *
 * <p>Regular tests run as the schema owner, so missing grants (such as UPDATE
 * on checking_accounts) would otherwise go unnoticed.
 *
 * <p>Also verifies that application objects reside in the dedicated
 * {@code core} schema, audit objects reside in {@code audit}, operations
 * objects reside in {@code operations}, and Flyway history resides in the
 * dedicated {@code flyway} schema.
 *
 * <p>The runtime role cannot create objects in these schemas, modify the
 * append-only ledger, bypass job execution retention, or directly delete
 * job execution history.
 *
 * <p>The {@code afterMigrate} callback automatically invokes a restricted
 * administrative helper after migrating to revoke the migration role's temporary
 * CREATE privilege on {@code public}. No post-migration administrator action
 * is required.
 *
 * <p>Does not use the Spring application context. Tests are skipped when the
 * required environment variables are missing. The CI {@code least-privilege}
 * job configures them. Requires an empty database with roles provisioned by
 * {@code scripts/db/bootstrap-roles.sql}.
 *
 * <p>Must run before {@code RuntimePrivilegesEndToEndTests} against the same
 * database. This test verifies migrations from an empty database, including
 * the Flyway session timezone and the transition of application objects from
 * {@code dovaryn_core} to {@code core}, while migration metadata remains in
 * {@code flyway}. The CI job runs both classes in separate steps, in this order.
 */
class LeastPrivilegeSmokeTests {

  private static final String PERMISSION_DENIED = "42501";

  private static final String CHECK_VIOLATION = "23514";

  private static final String CORE_SCHEMA = "core";

  private static final String LEGACY_CORE_SCHEMA = "dovaryn_core";

  private static final String FLYWAY_SCHEMA = "flyway";

  private static final String AUDIT_SCHEMA = "audit";

  private static final String OPERATIONS_SCHEMA = "operations";

  private static final String OPERATIONS_CLEANUP_FUNCTION =
      "delete_expired_job_executions(bigint)";

  private static final String OPERATIONS_FINDING_GUARD_FUNCTION =
      "reconciliation_findings_guard_insert()";

  private static final long MINIMUM_RETENTION_SECONDS = 1_209_600L;

  private static final List<String> AUDIT_SCHEMA_RELATIONS = List.of(
      "audit_events",
      "audit_event_query_snapshots",
      "audit_event_query_snapshot_items",
      "audit_events_id_seq"
  );

  private static final List<String> OPERATIONS_SCHEMA_RELATIONS = List.of(
      "job_executions",
      "reconciliation_findings"
  );

  private static final List<String> OPERATIONS_SCHEMA_FUNCTIONS = List.of(
      "job_executions_guard_update()",
      "job_executions_reject_recent_delete()",
      OPERATIONS_FINDING_GUARD_FUNCTION,
      OPERATIONS_CLEANUP_FUNCTION
  );

  private static final List<String> DEDICATED_SCHEMA_RELATIONS = List.of(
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

  private static final List<String> DEDICATED_SCHEMA_FUNCTIONS = List.of(
      "trim_java(text)",
      "next_employee_id()",
      "transactions_reject_change()",
      "validate_user_identity_before_insert()",
      "prevent_user_identity_update()",
      "protect_system_migration_identity()"
  );

  private static PrivilegeTestCredentials credentials;

  private static PrivilegeQueries privilegeQueries;

  @BeforeAll
  static void migrateAsMigrator() throws SQLException {
    credentials = PrivilegeTestCredentials.fromEnvironment();
    privilegeQueries = new PrivilegeQueries(credentials);

    assertTrue(
        privilegeQueries.migratorCanCreateInPublic(),
        "Bootstrap must grant temporary CREATE on public before V35."
    );

    PrivilegeTestMigrationRunner.migrateWithCallbacks(
        credentials,
        FLYWAY_SCHEMA,
        PrivilegeTestMigrationRunner.timezoneVerificationCallback()
    );

    assertFalse(
        privilegeQueries.migratorCanCreateInPublic(),
        "The afterMigrate callback must revoke temporary CREATE on public."
    );
  }

  @Test
  @DisplayName("Application objects reside only in the dedicated application schema")
  void shouldKeepApplicationObjectsInDedicatedSchema() throws SQLException {
    try (Connection connection = openMigratorConnection()) {
      assertNull(
          PrivilegeQueries.schemaNameOrNull(connection, LEGACY_CORE_SCHEMA),
          "The legacy application schema must no longer exist after V37."
      );

      for (String relation : DEDICATED_SCHEMA_RELATIONS) {
        String target = CORE_SCHEMA + "." + relation;
        String legacy = "public." + relation;

        assertNotNull(
            PrivilegeQueries.relationNameOrNull(connection, target),
            () -> "Expected relation in dedicated schema: " + target
        );

        assertNull(
            PrivilegeQueries.relationNameOrNull(connection, legacy),
            () -> "Relation must not remain in public schema: " + legacy
        );
      }

      for (String function : DEDICATED_SCHEMA_FUNCTIONS) {
        String target = CORE_SCHEMA + "." + function;
        String legacy = "public." + function;

        assertNotNull(
            PrivilegeQueries.functionNameOrNull(connection, target),
            () -> "Expected function in dedicated schema: " + target
        );

        assertNull(
            PrivilegeQueries.functionNameOrNull(connection, legacy),
            () -> "Function must not remain in public schema: " + legacy
        );
      }
    }
  }

  @Test
  @DisplayName("Audit objects reside only in the audit schema")
  void shouldKeepAuditObjectsInAuditSchema() throws SQLException {
    try (Connection connection = openMigratorConnection()) {
      for (String relation : AUDIT_SCHEMA_RELATIONS) {
        assertNotNull(
            PrivilegeQueries.relationNameOrNull(
                connection,
                AUDIT_SCHEMA + "." + relation
            ),
            () -> "Expected relation in audit schema: " + relation
        );

        assertNull(
            PrivilegeQueries.relationNameOrNull(
                connection,
                CORE_SCHEMA + "." + relation
            ),
            () -> "Relation must not remain in core: " + relation
        );
      }

      assertNotNull(
          PrivilegeQueries.functionNameOrNull(
              connection,
              AUDIT_SCHEMA + ".audit_events_reject_change()"
          ),
          "Expected the audit trigger function in the audit schema."
      );

      assertNull(
          PrivilegeQueries.functionNameOrNull(
              connection,
              CORE_SCHEMA + ".audit_events_reject_change()"
          ),
          "The audit trigger function must not remain in core."
      );
    }
  }

  @Test
  @DisplayName("Operations objects reside only in the operations schema")
  void shouldKeepOperationsObjectsInOperationsSchema() throws SQLException {
    try (Connection connection = openMigratorConnection()) {
      for (String relation : OPERATIONS_SCHEMA_RELATIONS) {
        String target = OPERATIONS_SCHEMA + "." + relation;

        assertNotNull(
            PrivilegeQueries.relationNameOrNull(connection, target),
            () -> "Expected relation in operations schema: " + relation
        );

        assertNull(
            PrivilegeQueries.relationNameOrNull(
                connection,
                CORE_SCHEMA + "." + relation
            ),
            () -> "Relation must not remain in core: " + relation
        );

        assertNull(
            PrivilegeQueries.relationNameOrNull(
                connection,
                "public." + relation
            ),
            () -> "Relation must not remain in public: " + relation
        );
      }

      for (String function : OPERATIONS_SCHEMA_FUNCTIONS) {
        String target = OPERATIONS_SCHEMA + "." + function;

        assertNotNull(
            PrivilegeQueries.functionNameOrNull(connection, target),
            () -> "Expected function in operations schema: " + function
        );

        assertNull(
            PrivilegeQueries.functionNameOrNull(
                connection,
                CORE_SCHEMA + "." + function
            ),
            () -> "Function must not remain in core: " + function
        );
      }
    }
  }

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

      assertTrue(
          resultSet.getBoolean(1),
          "Runtime role must have USAGE on audit."
      );

      assertFalse(
          resultSet.getBoolean(2),
          "Runtime role must not have CREATE on audit."
      );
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

      assertTrue(
          resultSet.getBoolean(1),
          "A required operations privilege is missing."
      );

      assertFalse(
          resultSet.getBoolean(2),
          "Runtime role has excessive operations privileges."
      );
    }
  }

  @Test
  @DisplayName("Reconciliation finding guard uses invoker security and a fixed search path")
  void shouldRestrictReconciliationFindingGuardFunction() throws SQLException {
    String qualifiedFunction =
        OPERATIONS_SCHEMA + "." + OPERATIONS_FINDING_GUARD_FUNCTION;

    assertFalse(
        privilegeQueries.appCanExecuteFunction(qualifiedFunction),
        "Runtime role must not directly execute the reconciliation finding trigger function."
    );

    assertFalse(
        privilegeQueries.publicCanExecuteFunction(qualifiedFunction),
        "PUBLIC must not directly execute the reconciliation finding trigger function."
    );

    String sql =
        """
        SELECT
            p.proowner = r.oid,
            p.prosecdef,
            COALESCE(
                p.proconfig @> ARRAY['search_path=pg_catalog, pg_temp']::TEXT[],
                FALSE
            )
        FROM pg_catalog.pg_proc AS p
        CROSS JOIN pg_catalog.pg_roles AS r
        WHERE p.oid = pg_catalog.to_regprocedure(
                'operations.reconciliation_findings_guard_insert()'
              )
          AND r.rolname = ?
        """;

    try (Connection connection = openMigratorConnection();
         PreparedStatement statement = connection.prepareStatement(sql)) {

      statement.setString(1, credentials.migratorUsername());

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(
            resultSet.next(),
            "The reconciliation finding guard must exist and have the expected owner."
        );

        assertTrue(
            resultSet.getBoolean(1),
            "The reconciliation finding guard must be owned by dovaryn_migrator."
        );

        assertFalse(
            resultSet.getBoolean(2),
            "The reconciliation finding guard must use SECURITY INVOKER."
        );

        assertTrue(
            resultSet.getBoolean(3),
            "The reconciliation finding guard search_path must be fixed."
        );

        assertFalse(
            resultSet.next(),
            "Only one reconciliation finding guard function is expected."
        );
      }
    }
  }

  @Test
  @DisplayName("Flyway history resides only in the dedicated metadata schema")
  void shouldKeepFlywayHistoryInDedicatedSchema() throws SQLException {
    try (Connection connection = openMigratorConnection()) {
      String target = FLYWAY_SCHEMA + ".flyway_schema_history";

      assertNotNull(
          PrivilegeQueries.relationNameOrNull(connection, target),
          () -> "Expected Flyway history in dedicated schema: " + target
      );

      for (String schema : List.of(CORE_SCHEMA, LEGACY_CORE_SCHEMA, "public")) {
        String unexpected = schema + ".flyway_schema_history";

        assertNull(
            PrivilegeQueries.relationNameOrNull(connection, unexpected),
            () -> "Flyway history must not remain in: " + unexpected
        );
      }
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

      assertTrue(
          resultSet.getBoolean(1),
          "Runtime role must have USAGE on core."
      );

      assertFalse(
          resultSet.getBoolean(2),
          "Runtime role must not have CREATE on core."
      );

      assertFalse(
          resultSet.getBoolean(3),
          "Runtime role must not have USAGE on flyway."
      );

      assertFalse(
          resultSet.getBoolean(4),
          "Runtime role must not have CREATE on flyway."
      );

      assertFalse(
          resultSet.getBoolean(5),
          "Runtime role must not have CREATE on public."
      );

      assertTrue(
          resultSet.getBoolean(6),
          "Runtime role must have USAGE on audit."
      );

      assertFalse(
          resultSet.getBoolean(7),
          "Runtime role must not have CREATE on audit."
      );

      assertTrue(
          resultSet.getBoolean(8),
          "Runtime role must have USAGE on operations."
      );

      assertFalse(
          resultSet.getBoolean(9),
          "Runtime role must not have CREATE on operations."
      );
    }
  }

  @Test
  @DisplayName("Migration role retains only the required schema privileges after V37")
  void shouldFinalizeMigratorCoreSchemaPrivileges() throws SQLException {
    String sql =
        """
        SELECT
            EXISTS (
                SELECT 1
                FROM %s.flyway_schema_history
                WHERE version = '37'
                  AND success
            ),
            has_schema_privilege(current_user, '%s', 'CREATE'),
            has_schema_privilege(current_user, '%s', 'USAGE'),
            has_schema_privilege(current_user, '%s', 'CREATE'),
            has_schema_privilege(current_user, 'public', 'CREATE')
        """.formatted(
            FLYWAY_SCHEMA,
            CORE_SCHEMA,
            FLYWAY_SCHEMA,
            FLYWAY_SCHEMA
        );

    try (Connection connection = openMigratorConnection();
         Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {

      assertTrue(resultSet.next());

      assertTrue(resultSet.getBoolean(1), "V37 must be successfully applied.");

      assertTrue(
          resultSet.getBoolean(2),
          "Migrator must retain CREATE on core."
      );

      assertTrue(
          resultSet.getBoolean(3),
          "Migrator must retain USAGE on flyway."
      );

      assertTrue(
          resultSet.getBoolean(4),
          "Migrator must retain CREATE on flyway."
      );

      assertFalse(
          resultSet.getBoolean(5),
          "Migrator must not retain CREATE on public after V37."
      );
    }
  }

  @Test
  @DisplayName("Administrative helper has restricted ownership and execution")
  void shouldRestrictAdministrativeHelper() throws SQLException {
    String sql =
        """
        SELECT
            p.proowner = n.nspowner,
            p.prosecdef,
            COALESCE(
                p.proconfig @> ARRAY['search_path=pg_catalog, pg_temp'],
                FALSE
            ),
            has_schema_privilege(
                ?, 'dovaryn_admin', 'USAGE'
            ),
            NOT has_schema_privilege(
                ?, 'dovaryn_admin', 'CREATE'
            ),
            NOT has_schema_privilege(
                ?, 'dovaryn_admin', 'USAGE'
            ),
            has_function_privilege(
                ?, p.oid, 'EXECUTE'
            ),
            NOT has_function_privilege(
                ?, p.oid, 'EXECUTE'
            )
        FROM pg_proc p
        JOIN pg_namespace n ON n.oid = p.pronamespace
        WHERE p.oid =
            to_regprocedure(
                'dovaryn_admin.revoke_migrator_create_on_public()'
            )
        """;

    try (Connection connection = openMigratorConnection();
         PreparedStatement statement = connection.prepareStatement(sql)) {

      statement.setString(1, credentials.migratorUsername());
      statement.setString(2, credentials.migratorUsername());
      statement.setString(3, credentials.appUsername());
      statement.setString(4, credentials.migratorUsername());
      statement.setString(5, credentials.appUsername());

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(resultSet.next(), "Administrative helper must exist.");

        assertTrue(resultSet.getBoolean(1), "Function owner must own its schema.");
        assertTrue(resultSet.getBoolean(2), "Function must use SECURITY DEFINER.");
        assertTrue(resultSet.getBoolean(3), "Function search_path must be fixed.");
        assertTrue(resultSet.getBoolean(4), "Migrator must have schema USAGE.");
        assertTrue(resultSet.getBoolean(5), "Migrator must not have schema CREATE.");
        assertTrue(resultSet.getBoolean(6), "Runtime must not access the admin schema.");
        assertTrue(resultSet.getBoolean(7), "Migrator must execute the helper.");
        assertTrue(resultSet.getBoolean(8), "Runtime must not execute the helper.");

        assertFalse(resultSet.next(), "Only one administrative helper is expected.");
      }
    }
  }

  @Test
  @DisplayName("Operations cleanup function has restricted ownership and execution")
  void shouldRestrictOperationsCleanupFunction() throws SQLException {
    String qualifiedFunction =
        OPERATIONS_SCHEMA + "." + OPERATIONS_CLEANUP_FUNCTION;

    assertTrue(
        privilegeQueries.appCanExecuteFunction(qualifiedFunction),
        "Runtime role must execute the controlled cleanup function."
    );

    assertFalse(
        privilegeQueries.publicCanExecuteFunction(qualifiedFunction),
        "PUBLIC must not execute the controlled cleanup function."
    );

    String sql =
        """
        SELECT
            p.proowner = r.oid,
            p.prosecdef,
            COALESCE(
                p.proconfig @> ARRAY['search_path=pg_catalog, pg_temp']::TEXT[],
                FALSE
            )
        FROM pg_catalog.pg_proc AS p
        CROSS JOIN pg_catalog.pg_roles AS r
        WHERE p.oid = pg_catalog.to_regprocedure(
                'operations.delete_expired_job_executions(bigint)'
              )
          AND r.rolname = ?
        """;

    try (Connection connection = openMigratorConnection();
         PreparedStatement statement = connection.prepareStatement(sql)) {

      statement.setString(1, credentials.migratorUsername());

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(
            resultSet.next(),
            "The operations cleanup function must exist and have the expected owner."
        );

        assertTrue(
            resultSet.getBoolean(1),
            "The cleanup function must be owned by dovaryn_migrator."
        );

        assertTrue(
            resultSet.getBoolean(2),
            "The cleanup function must use SECURITY DEFINER."
        );

        assertTrue(
            resultSet.getBoolean(3),
            "The cleanup function search_path must be fixed."
        );

        assertFalse(
            resultSet.next(),
            "Only one operations cleanup function is expected."
        );
      }
    }

    SQLException exception = assertThrows(
        SQLException.class,
        () -> executeAsApp(
            "SELECT operations.delete_expired_job_executions("
                + (MINIMUM_RETENTION_SECONDS - 1) + ")"
        ),
        "The database function must reject retention below 14 days."
    );

    assertEquals(
        CHECK_VIOLATION,
        exception.getSQLState(),
        "Expected check violation (23514) for retention below 14 days."
    );
  }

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

      int deletedCount = executeCleanupAsApp(MINIMUM_RETENTION_SECONDS);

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
  @DisplayName("Runtime can execute only explicitly granted application functions")
  void shouldRestrictFunctionExecution() throws SQLException {
    assertTrue(
        privilegeQueries.appCanExecuteFunction(CORE_SCHEMA + ".next_employee_id()"),
        "Runtime role must be able to execute next_employee_id()."
    );

    assertTrue(
        privilegeQueries.appCanExecuteFunction(CORE_SCHEMA + ".trim_java(text)"),
        "Runtime role must be able to execute trim_java(TEXT)."
    );

    assertFalse(
        privilegeQueries.publicCanExecuteFunction(CORE_SCHEMA + ".trim_java(text)"),
        "PUBLIC must not have EXECUTE on trim_java(TEXT)."
    );

    List<String> triggerFunctions = List.of(
        AUDIT_SCHEMA + ".audit_events_reject_change()",
        CORE_SCHEMA + ".transactions_reject_change()",
        CORE_SCHEMA + ".validate_user_identity_before_insert()",
        CORE_SCHEMA + ".prevent_user_identity_update()",
        CORE_SCHEMA + ".protect_system_migration_identity()",
        OPERATIONS_SCHEMA + ".job_executions_guard_update()",
        OPERATIONS_SCHEMA + ".job_executions_reject_recent_delete()",
        OPERATIONS_SCHEMA + "." + OPERATIONS_FINDING_GUARD_FUNCTION
    );

    for (String function : triggerFunctions) {
      assertFalse(
          privilegeQueries.appCanExecuteFunction(function),
          () -> "Runtime role must not directly execute trigger function: " + function
      );

      assertFalse(
          privilegeQueries.publicCanExecuteFunction(function),
          () -> "PUBLIC must not directly execute trigger function: " + function
      );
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
  @DisplayName("Migration role can invoke the administrative helper repeatedly")
  void shouldAllowMigratorToInvokeAdministrativeHelper() throws SQLException {
    String sql =
        "SELECT dovaryn_admin.revoke_migrator_create_on_public()";

    assertDoesNotThrow(() -> executeAsMigrator(sql));
    assertDoesNotThrow(() -> executeAsMigrator(sql));

    assertFalse(
        privilegeQueries.migratorCanCreateInPublic(),
        "Repeated helper invocation must not reopen CREATE on public."
    );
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
    List<String> allowed = List.of(
        // SELECT privileges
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

        // Accounts: permitted UPDATE columns
        "UPDATE core.accounts "
            + "SET balance = balance, status = status WHERE false",

        // Clients: permitted UPDATE columns
        "UPDATE core.clients "
            + "SET name = name, email = email, phone_number = phone_number "
            + "WHERE false",

        // Addresses: permitted UPDATE columns
        "UPDATE core.addresses SET "
            + "city = city, "
            + "complement = complement, "
            + "neighborhood = neighborhood, "
            + "postal_code = postal_code, "
            + "state = state, "
            + "street_name = street_name, "
            + "street_number = street_number "
            + "WHERE false",

        // Savings accounts: permitted UPDATE columns
        "UPDATE core.savings_accounts "
            + "SET last_yield_date = last_yield_date, "
            + "last_yield_processed_date = last_yield_processed_date "
            + "WHERE false",

        // Users: permitted UPDATE columns.
        // full_name is intentionally excluded after the legacy backfill.
        "UPDATE core.users "
            + "SET password = password, "
            + "active = active, "
            + "token_version = token_version, "
            + "updated_at = updated_at, "
            + "role = role "
            + "WHERE false",

        // Job history: permitted INSERT columns.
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

        // Job history: permitted UPDATE columns.
        // finished_at is deliberately excluded.
        """
        UPDATE operations.job_executions
        SET status = status,
            processed_count = processed_count,
            affected_count = affected_count,
            failed_count = failed_count,
            error_type = error_type
        WHERE FALSE
        """,

        // Findings: INSERT is permitted, while other modifications are not.
        """
        INSERT INTO operations.reconciliation_findings (
            execution_id,
            account_id,
            balance_mismatch
        )
        SELECT 1, 1, TRUE
        WHERE FALSE
        """,

        // Employee ID generation: function execution is permitted.
        "SELECT core.next_employee_id()",

        // Username normalization helper: function execution is permitted.
        "SELECT core.trim_java('  privilege-probe  ')",

        // Audit query snapshots: permitted DELETE operations
        "DELETE FROM audit.audit_event_query_snapshots WHERE false",
        "DELETE FROM audit.audit_event_query_snapshot_items WHERE false",

        // Idempotency records
        "UPDATE core.transaction_idempotency_requests "
            + "SET created_at = created_at WHERE false",
        "DELETE FROM core.transaction_idempotency_requests WHERE false",

        // Sequence access
        "SELECT nextval('core.account_number_seq')"
    );

    for (String sql : allowed) {
      assertDoesNotThrow(
          () -> executeAsApp(sql),
          () -> "Expected to be allowed: " + sql
      );
    }
  }

  @Test
  @DisplayName("Runtime role has INSERT privileges on required tables and user columns")
  void shouldHaveRequiredInsertPrivileges() throws SQLException {
    List<String> insertableTables = List.of(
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

    for (String table : insertableTables) {
      assertTrue(
          privilegeQueries.appHasTablePrivilege(table, "INSERT"),
          () -> "Expected INSERT privilege on: " + table
      );
    }

    // Job executions: INSERT is granted only at the column level.

    List<String> insertableJobExecutionColumns = List.of(
        "job_name",
        "execution_trigger",
        "reference_date"
    );

    for (String column : insertableJobExecutionColumns) {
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

    // Users: INSERT is granted only at the column level.

    List<String> insertableUserColumns = List.of(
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

    for (String column : insertableUserColumns) {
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

    // full_name is insert-only after the legacy backfill.

    assertFalse(
        privilegeQueries.appHasColumnPrivilege(
            CORE_SCHEMA + ".users",
            "full_name",
            "UPDATE"
        ),
        "The runtime role must not be allowed to update full_name."
    );

    // The employee sequence must not be directly accessible.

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
    List<String> denied = List.of(
        // Financial and audit history are append-only.
        "DELETE FROM core.transactions WHERE false",
        "UPDATE core.transactions SET amount = amount WHERE false",
        "DELETE FROM audit.audit_events WHERE false",
        "UPDATE audit.audit_events SET outcome = outcome WHERE false",

        // Audit query snapshots: UPDATE and TRUNCATE are not permitted.
        "UPDATE audit.audit_event_query_snapshots "
            + "SET expires_at = expires_at WHERE false",
        "UPDATE audit.audit_event_query_snapshot_items "
            + "SET position = position WHERE false",
        "TRUNCATE TABLE audit.audit_event_query_snapshots, "
            + "audit.audit_event_query_snapshot_items",

        // Physical deletion is forbidden.
        "DELETE FROM core.accounts WHERE false",
        "DELETE FROM core.users WHERE false",
        "DELETE FROM core.clients WHERE false",
        "DELETE FROM core.checking_accounts WHERE false",

        // TRUNCATE is a separate privilege from DELETE.
        "TRUNCATE TABLE core.transactions",
        "TRUNCATE TABLE audit.audit_events",
        "TRUNCATE TABLE core.accounts CASCADE",

        // Physical deletion of the remaining business tables.
        "DELETE FROM core.addresses WHERE false",
        "DELETE FROM core.savings_accounts WHERE false",

        // Job history: direct DELETE and TRUNCATE are forbidden.
        "DELETE FROM operations.job_executions WHERE false",
        "TRUNCATE TABLE operations.job_executions",

        // Job history: finished_at is controlled by the database.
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

        // Job history: other non-permitted UPDATE columns.
        "UPDATE operations.job_executions SET job_name = job_name WHERE false",
        "UPDATE operations.job_executions "
            + "SET execution_trigger = execution_trigger WHERE false",
        "UPDATE operations.job_executions "
            + "SET reference_date = reference_date WHERE false",
        "UPDATE operations.job_executions SET started_at = started_at WHERE false",

        // Findings are insert-only for the runtime role.
        "SELECT 1 FROM operations.reconciliation_findings",
        "UPDATE operations.reconciliation_findings "
            + "SET balance_mismatch = balance_mismatch WHERE false",
        "DELETE FROM operations.reconciliation_findings WHERE false",
        "TRUNCATE TABLE operations.reconciliation_findings",

        // Forbidden UPDATE columns.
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

        // Explicit user_type insertion is forbidden.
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

        // Direct employee sequence access is forbidden.
        "SELECT nextval('core.employee_id_seq')",

        // Flyway metadata is reserved for the migration role.
        "SELECT 1 FROM flyway.flyway_schema_history LIMIT 1",

        // Runtime cannot create objects in application, metadata, or public schemas.
        "CREATE TABLE core.privilege_smoke_probe (id integer)",
        "CREATE TABLE flyway.privilege_smoke_probe (id integer)",
        "CREATE TABLE audit.privilege_smoke_probe (id integer)",
        "CREATE TABLE operations.privilege_smoke_probe (id integer)",
        "CREATE TABLE public.privilege_smoke_probe (id integer)",

        // Runtime role cannot invoke administrative functions.
        "SELECT dovaryn_admin.revoke_migrator_create_on_public()",

        // Runtime role cannot directly invoke trigger functions.
        "SELECT operations.job_executions_guard_update()",
        "SELECT operations.job_executions_reject_recent_delete()",
        "SELECT operations.reconciliation_findings_guard_insert()"
    );

    for (String sql : denied) {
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

  @Test
  @DisplayName("Privileges are reapplied after being tampered with")
  void shouldReapplyPrivilegesOnNextMigrate() throws SQLException {
    try (Connection connection = openMigratorConnection();
         Statement statement = connection.createStatement()) {
      grantTamperedRuntimePrivileges(statement, credentials.appUsername());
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

      statement.execute(
          "DROP TABLE IF EXISTS " + CORE_SCHEMA + ".privilege_default_probe"
      );
      statement.execute(
          "DROP SEQUENCE IF EXISTS " + CORE_SCHEMA + ".privilege_default_probe_seq"
      );
      statement.execute(
          "DROP FUNCTION IF EXISTS " + CORE_SCHEMA + ".privilege_default_probe()"
      );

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

      try {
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
    }
  }

  @Test
  @DisplayName("Reconciliation findings insert guard trigger exists and is enabled")
  void shouldKeepReconciliationFindingsGuardTriggerEnabled() throws SQLException {
    String sql =
        """
        SELECT tgname
        FROM pg_catalog.pg_trigger
        WHERE tgrelid = 'operations.reconciliation_findings'::regclass
          AND NOT tgisinternal
          AND tgenabled IN ('O', 'A')
        """;

    List<String> enabled = new ArrayList<>();

    try (Connection connection = openMigratorConnection();
         Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {

      while (resultSet.next()) {
        enabled.add(resultSet.getString(1));
      }
    }

    assertTrue(
        enabled.contains("trg_reconciliation_findings_guard_insert"),
        () -> "The reconciliation findings guard trigger is missing or disabled. Enabled: "
            + enabled
    );
  }

  @Test
  @DisplayName("Ledger append-only triggers exist and are enabled")
  void shouldKeepLedgerTriggersEnabled() throws SQLException {
    String sql =
        """
        SELECT tgname
        FROM pg_trigger
        WHERE tgrelid = '%s.transactions'::regclass
          AND NOT tgisinternal
          AND tgenabled IN ('O', 'A')
        """.formatted(CORE_SCHEMA);

    List<String> enabled = new ArrayList<>();

    try (Connection connection = openMigratorConnection();
         Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {

      while (resultSet.next()) {
        enabled.add(resultSet.getString(1));
      }
    }

    assertTrue(
        enabled.containsAll(List.of(
            "trg_transactions_no_update_delete",
            "trg_transactions_no_truncate"
        )),
        () -> "Missing or disabled ledger triggers. Enabled: " + enabled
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

  private static int executeCleanupAsApp(long retentionSeconds) throws SQLException {
    String sql = "SELECT operations.delete_expired_job_executions(?)";

    try (Connection connection = openAppConnection();
         PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setLong(1, retentionSeconds);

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
        return resultSet.next() ? resultSet.getString(1) : null;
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

  private static Connection openMigratorConnection() throws SQLException {
    return credentials.openMigratorConnection();
  }

  private static Connection openAppConnection() throws SQLException {
    return credentials.openAppConnection();
  }

  /**
   * Executes the privilege-tampering statements against the configured role.
   *
   * <p>The role name is treated as a PostgreSQL identifier and escaped by
   * {@link #quoteIdentifier(String)} before it is interpolated into the SQL.
   */
  private static void grantTamperedRuntimePrivileges(
      Statement statement,
      String appUsername
  ) throws SQLException {

    String quotedAppUser = quoteIdentifier(appUsername);

    statement.execute(
        "GRANT DELETE ON TABLE " + CORE_SCHEMA + ".transactions TO "
            + quotedAppUser
    );

    statement.execute(
        "GRANT EXECUTE ON FUNCTION " + AUDIT_SCHEMA
            + ".audit_events_reject_change() TO " + quotedAppUser
    );

    statement.execute(
        "GRANT EXECUTE ON FUNCTION " + CORE_SCHEMA
            + ".trim_java(TEXT) TO PUBLIC"
    );

    // Deliberately grant excessive operations privileges.
    // The next callback execution must revoke them.

    statement.execute(
        "GRANT DELETE ON TABLE operations.job_executions TO "
            + quotedAppUser
    );

    statement.execute(
        "GRANT UPDATE (finished_at) ON TABLE operations.job_executions TO "
            + quotedAppUser
    );

    statement.execute(
        "GRANT DELETE ON TABLE operations.reconciliation_findings TO "
            + quotedAppUser
    );

    statement.execute(
        "GRANT EXECUTE ON FUNCTION "
            + "operations.job_executions_guard_update() TO "
            + quotedAppUser
    );

    statement.execute(
        "GRANT EXECUTE ON FUNCTION "
            + "operations.reconciliation_findings_guard_insert() TO "
            + quotedAppUser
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

  private static String quoteIdentifier(String identifier) {
    return "\"" + identifier.replace("\"", "\"\"") + "\"";
  }

  /**
   * Executes SQL probes declared as constants inside this test class.
   * No SQL is accepted from environment variables or external requests.
   */
  private static void executeAsMigrator(String sql) throws SQLException {
    try (Connection connection = openMigratorConnection();
         Statement statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }

  /**
   * Executes SQL probes declared as constants inside this test class.
   * No SQL is accepted from environment variables or external requests.
   */
  private static void executeAsApp(String sql) throws SQLException {
    try (Connection connection = openAppConnection();
         Statement statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }
}
