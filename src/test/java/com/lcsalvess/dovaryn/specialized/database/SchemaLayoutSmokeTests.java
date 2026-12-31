package com.lcsalvess.dovaryn.specialized.database;

import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.AUDIT_SCHEMA;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.AUDIT_SCHEMA_RELATIONS;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.CORE_SCHEMA;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.DEDICATED_SCHEMA_FUNCTIONS;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.DEDICATED_SCHEMA_RELATIONS;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.FLYWAY_SCHEMA;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.LEGACY_CORE_SCHEMA;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.OPERATIONS_SCHEMA;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.OPERATIONS_SCHEMA_FUNCTIONS;
import static com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeProbeCatalog.OPERATIONS_SCHEMA_RELATIONS;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.specialized.database.support.privilege.AbstractLeastPrivilegeSmokeTest;
import com.lcsalvess.dovaryn.specialized.database.support.privilege.PrivilegeQueries;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Verifies schema placement of application, audit, operations, and Flyway objects.
 */
class SchemaLayoutSmokeTests extends AbstractLeastPrivilegeSmokeTest {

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
      assertTrue(resultSet.getBoolean(2), "Migrator must retain CREATE on core.");
      assertTrue(resultSet.getBoolean(3), "Migrator must retain USAGE on flyway.");
      assertTrue(resultSet.getBoolean(4), "Migrator must retain CREATE on flyway.");
      assertFalse(
          resultSet.getBoolean(5),
          "Migrator must not retain CREATE on public after V37."
      );
    }
  }
}
