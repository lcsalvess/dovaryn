package com.lcsalvess.dovaryn.specialized.database;

import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.CHECK_VIOLATION;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.CORE_SCHEMA;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.MINIMUM_RETENTION_SECONDS;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.OPERATIONS_CLEANUP_FUNCTION;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.OPERATIONS_FINDING_GUARD_FUNCTION;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.OPERATIONS_SCHEMA;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.TRIGGER_FUNCTIONS;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.specialized.database.support.privilege.AbstractLeastPrivilegeSmokeTest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Verifies ownership, security mode, search_path, execution grants, and trigger state.
 */
class DatabaseSecurityObjectsSmokeTests extends AbstractLeastPrivilegeSmokeTest {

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

    assertFunctionSecurityMetadata(
        qualifiedFunction,
        false,
        "reconciliation finding guard"
    );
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
            has_schema_privilege(?, 'dovaryn_admin', 'USAGE'),
            NOT has_schema_privilege(?, 'dovaryn_admin', 'CREATE'),
            NOT has_schema_privilege(?, 'dovaryn_admin', 'USAGE'),
            has_function_privilege(?, p.oid, 'EXECUTE'),
            NOT has_function_privilege(?, p.oid, 'EXECUTE')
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

    assertFunctionSecurityMetadata(
        qualifiedFunction,
        true,
        "operations cleanup function"
    );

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

    for (String function : TRIGGER_FUNCTIONS) {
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
  @DisplayName("Migration role can invoke the administrative helper repeatedly")
  void shouldAllowMigratorToInvokeAdministrativeHelper() throws SQLException {
    String sql = "SELECT dovaryn_admin.revoke_migrator_create_on_public()";

    assertDoesNotThrow(() -> executeAsMigrator(sql));
    assertDoesNotThrow(() -> executeAsMigrator(sql));

    assertFalse(
        privilegeQueries.migratorCanCreateInPublic(),
        "Repeated helper invocation must not reopen CREATE on public."
    );
  }

  @Test
  @DisplayName("Reconciliation findings insert guard trigger exists and is enabled")
  void shouldKeepReconciliationFindingsGuardTriggerEnabled() throws SQLException {
    List<String> enabled = listEnabledTriggers("operations.reconciliation_findings");

    assertTrue(
        enabled.contains("trg_reconciliation_findings_guard_insert"),
        () -> "The reconciliation findings guard trigger is missing or disabled. Enabled: "
            + enabled
    );
  }

  @Test
  @DisplayName("Ledger append-only triggers exist and are enabled")
  void shouldKeepLedgerTriggersEnabled() throws SQLException {
    List<String> enabled = listEnabledTriggers(CORE_SCHEMA + ".transactions");

    assertTrue(
        enabled.containsAll(List.of(
            "trg_transactions_no_update_delete",
            "trg_transactions_no_truncate"
        )),
        () -> "Missing or disabled ledger triggers. Enabled: " + enabled
    );
  }

  private void assertFunctionSecurityMetadata(
      String functionSignature,
      boolean expectSecurityDefiner,
      String functionLabel
  ) throws SQLException {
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
        WHERE p.oid = pg_catalog.to_regprocedure(?)
          AND r.rolname = ?
        """;

    try (Connection connection = openMigratorConnection();
         PreparedStatement statement = connection.prepareStatement(sql)) {

      statement.setString(1, functionSignature);
      statement.setString(2, credentials.migratorUsername());

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(
            resultSet.next(),
            () -> "The " + functionLabel + " must exist and have the expected owner."
        );

        assertTrue(
            resultSet.getBoolean(1),
            () -> "The " + functionLabel + " must be owned by dovaryn_migrator."
        );

        assertEquals(
            expectSecurityDefiner,
            resultSet.getBoolean(2),
            () -> "The " + functionLabel + " must use "
                + (expectSecurityDefiner ? "SECURITY DEFINER." : "SECURITY INVOKER.")
        );

        assertTrue(
            resultSet.getBoolean(3),
            () -> "The " + functionLabel + " search_path must be fixed."
        );

        assertFalse(
            resultSet.next(),
            () -> "Only one " + functionLabel + " is expected."
        );
      }
    }
  }

  private List<String> listEnabledTriggers(String qualifiedTable) throws SQLException {
    String sql =
        """
        SELECT tgname
        FROM pg_catalog.pg_trigger
        WHERE tgrelid = pg_catalog.to_regclass(?)
          AND NOT tgisinternal
          AND tgenabled IN ('O', 'A')
        """;

    List<String> enabled = new ArrayList<>();

    try (Connection connection = openMigratorConnection();
         PreparedStatement statement = connection.prepareStatement(sql)) {

      statement.setString(1, qualifiedTable);

      try (ResultSet resultSet = statement.executeQuery()) {
        while (resultSet.next()) {
          enabled.add(resultSet.getString(1));
        }
      }
    }

    return enabled;
  }
}
