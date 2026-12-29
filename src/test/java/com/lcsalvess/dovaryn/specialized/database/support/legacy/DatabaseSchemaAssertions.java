package com.lcsalvess.dovaryn.specialized.database.support.legacy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

/**
 * PostgreSQL schema, object ownership, and privilege assertions shared by
 * legacy database integration tests.
 */
public final class DatabaseSchemaAssertions {

  private DatabaseSchemaAssertions() {
  }

  /**
   * Verifies that the dedicated upgrade database contains none of the
   * application, Flyway, or administrative objects expected by the test.
   */
  public static void assertDatabaseIsEmpty(
      Connection connection,
      String coreSchema,
      String flywaySchema,
      String adminSchema,
      List<String> tables,
      List<String> sequences,
      List<String> functions
  ) throws SQLException {

    assertNull(
        relationOwnerOrNull(connection, "public.flyway_schema_history"),
        "The test database must not already contain legacy Flyway history."
    );

    assertNull(
        relationOwnerOrNull(
            connection,
            coreSchema + ".flyway_schema_history"
        ),
        "The test database must not already contain application-schema history."
    );

    assertNull(
        relationOwnerOrNull(
            connection,
            flywaySchema + ".flyway_schema_history"
        ),
        "The test database must not already contain Flyway-schema history."
    );

    assertFalse(
        schemaExists(connection, coreSchema),
        "The target application schema must not already exist."
    );

    assertFalse(
        schemaExists(connection, flywaySchema),
        "The target Flyway schema must not already exist."
    );

    assertFalse(
        schemaExists(connection, adminSchema),
        "The administrative schema must not already exist."
    );

    for (String table : tables) {
      assertNull(
          relationOwnerOrNull(connection, "public." + table),
          () -> "Legacy table already exists: public." + table
      );

      assertNull(
          relationOwnerOrNull(connection, coreSchema + "." + table),
          () -> "Target table already exists: " + coreSchema + "." + table
      );
    }

    for (String sequence : sequences) {
      assertNull(
          relationOwnerOrNull(connection, "public." + sequence),
          () -> "Legacy sequence already exists: public." + sequence
      );

      assertNull(
          relationOwnerOrNull(connection, coreSchema + "." + sequence),
          () -> "Target sequence already exists: "
              + coreSchema + "." + sequence
      );
    }

    for (String function : functions) {
      assertNull(
          functionOwnerOrNull(connection, "public." + function),
          () -> "Legacy function already exists: public." + function
      );

      assertNull(
          functionOwnerOrNull(connection, coreSchema + "." + function),
          () -> "Target function already exists: "
              + coreSchema + "." + function
      );
    }
  }

  /** Verifies that all expected legacy and current roles are absent. */
  public static void assertRolesAreAvailable(
      Connection connection,
      List<String> roles
  ) throws SQLException {

    for (String role : roles) {
      assertFalse(
          roleExists(connection, role),
          () -> "Role already exists in the PostgreSQL cluster: " + role
      );
    }
  }

  /**
   * Verifies that V35 moved all application tables, sequences, and functions
   * from {@code public} into the target schema and that their owner is correct.
   */
  public static void assertApplicationObjectsWereMoved(
      Connection connection,
      String coreSchema,
      String expectedOwner,
      List<String> tables,
      List<String> sequences,
      List<String> functions
  ) throws SQLException {

    for (String table : tables) {
      String target = coreSchema + "." + table;

      assertNotNull(
          relationOwnerOrNull(connection, target),
          () -> "Missing table in target schema: " + target
      );

      assertNull(
          relationOwnerOrNull(connection, "public." + table),
          () -> "Legacy table still exists in public: " + table
      );

      assertEquals(
          expectedOwner,
          relationOwner(connection, target),
          () -> "Unexpected owner for table: " + target
      );
    }

    for (String sequence : sequences) {
      String target = coreSchema + "." + sequence;

      assertNotNull(
          relationOwnerOrNull(connection, target),
          () -> "Missing sequence in target schema: " + target
      );

      assertNull(
          relationOwnerOrNull(connection, "public." + sequence),
          () -> "Legacy sequence still exists in public: " + sequence
      );

      assertEquals(
          expectedOwner,
          relationOwner(connection, target),
          () -> "Unexpected owner for sequence: " + target
      );
    }

    for (String function : functions) {
      String target = coreSchema + "." + function;

      assertEquals(
          expectedOwner,
          functionOwner(connection, target),
          () -> "Unexpected owner for function: " + target
      );

      assertNull(
          functionOwnerOrNull(connection, "public." + function),
          () -> "Function must not exist in public: " + function
      );
    }
  }

  /** Verifies SECURITY DEFINER and the pinned search_path of next_employee_id. */
  public static void assertNextEmployeeIdFunctionIsSecured(
      Connection connection,
      String coreSchema
  ) throws SQLException {

    String sql =
        """
        SELECT
            p.prosecdef,
            EXISTS (
                SELECT 1
                FROM unnest(p.proconfig) AS setting
                WHERE setting = 'search_path=pg_catalog, pg_temp'
            )
        FROM pg_proc p
        WHERE p.oid = to_regprocedure(?)
        """;

    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setString(1, coreSchema + ".next_employee_id()");

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(
            resultSet.next(),
            "next_employee_id() must exist in " + coreSchema + "."
        );

        assertTrue(
            resultSet.getBoolean(1),
            "next_employee_id() must remain SECURITY DEFINER."
        );

        assertTrue(
            resultSet.getBoolean(2),
            "next_employee_id() must keep its pinned search_path."
        );

        assertFalse(
            resultSet.next(),
            "Only one next_employee_id() function must match."
        );
      }
    }
  }

  public static String relationOwner(
      Connection connection,
      String qualifiedName
  ) throws SQLException {

    String owner = relationOwnerOrNull(connection, qualifiedName);

    assertNotNull(
        owner,
        () -> "Relation does not exist: " + qualifiedName
    );

    return owner;
  }

  public static String relationOwnerOrNull(
      Connection connection,
      String qualifiedName
  ) throws SQLException {

    String sql =
        """
        SELECT pg_get_userbyid(c.relowner)
        FROM pg_class c
        WHERE c.oid = to_regclass(?)
        """;

    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setString(1, qualifiedName);

      try (ResultSet resultSet = statement.executeQuery()) {
        return resultSet.next() ? resultSet.getString(1) : null;
      }
    }
  }

  public static String functionOwner(
      Connection connection,
      String qualifiedName
  ) throws SQLException {

    String owner = functionOwnerOrNull(connection, qualifiedName);

    assertNotNull(
        owner,
        () -> "Function does not exist: " + qualifiedName
    );

    return owner;
  }

  public static String functionOwnerOrNull(
      Connection connection,
      String qualifiedName
  ) throws SQLException {

    String sql =
        """
        SELECT pg_get_userbyid(p.proowner)
        FROM pg_proc p
        WHERE p.oid = to_regprocedure(?)
        """;

    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setString(1, qualifiedName);

      try (ResultSet resultSet = statement.executeQuery()) {
        return resultSet.next() ? resultSet.getString(1) : null;
      }
    }
  }

  public static String schemaOwner(
      Connection connection,
      String schema
  ) throws SQLException {

    String sql =
        """
        SELECT pg_get_userbyid(nspowner)
        FROM pg_namespace
        WHERE nspname = ?
        """;

    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setString(1, schema);

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(
            resultSet.next(),
            "Schema does not exist: " + schema
        );

        return resultSet.getString(1);
      }
    }
  }

  public static boolean schemaExists(
      Connection connection,
      String schema
  ) throws SQLException {

    String sql =
        """
        SELECT EXISTS (
            SELECT 1
            FROM pg_namespace
            WHERE nspname = ?
        )
        """;

    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setString(1, schema);

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(resultSet.next());
        return resultSet.getBoolean(1);
      }
    }
  }

  public static boolean roleExists(
      Connection connection,
      String role
  ) throws SQLException {

    String sql =
        """
        SELECT EXISTS (
            SELECT 1
            FROM pg_roles
            WHERE rolname = ?
        )
        """;

    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setString(1, role);

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(resultSet.next());
        return resultSet.getBoolean(1);
      }
    }
  }

  public static boolean hasSchemaPrivilege(
      Connection connection,
      String role,
      String schema,
      String privilege
  ) throws SQLException {

    String sql =
        """
        SELECT has_schema_privilege(
            CAST(? AS name),
            CAST(? AS name),
            CAST(? AS text)
        )
        """;

    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setString(1, role);
      statement.setString(2, schema);
      statement.setString(3, privilege);

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(resultSet.next());
        return resultSet.getBoolean(1);
      }
    }
  }
}
