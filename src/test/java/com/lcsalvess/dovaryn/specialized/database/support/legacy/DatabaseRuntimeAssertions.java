package com.lcsalvess.dovaryn.specialized.database.support.legacy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;

/**
 * Verifies the database access available to the application runtime role.
 *
 * <p>These checks use fixed, schema-qualified SQL statements so the objects
 * being tested cannot be changed through caller-supplied SQL fragments.
 */
public final class DatabaseRuntimeAssertions {

  private static final String PERMISSION_DENIED = "42501";

  private DatabaseRuntimeAssertions() {
  }

  /**
   * Verifies that the runtime connection can query application data.
   *
   * @param connection connection authenticated as the runtime role
   * @throws SQLException if PostgreSQL rejects the query for a reason other
   *     than an assertion failure
   */
  public static void assertRuntimeRoleCanAccessApplicationData(
      Connection connection
  ) throws SQLException {

    Objects.requireNonNull(connection, "connection must not be null");

    String sql =
        """
        SELECT count(*)
        FROM dovaryn_core.accounts
        """;

    try (Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {

      assertTrue(
          resultSet.next(),
          "The runtime role must be able to query application tables."
      );
    }
  }

  /**
   * Verifies that the runtime connection cannot read Flyway migration
   * metadata and that PostgreSQL rejects the query specifically for lack
   * of privileges.
   *
   * @param connection connection authenticated as the runtime role
   * @throws SQLException if PostgreSQL reports an unexpected database error
   */
  public static void assertRuntimeRoleCannotAccessMigrationMetadata(
      Connection connection
  ) throws SQLException {

    Objects.requireNonNull(connection, "connection must not be null");

    String sql =
        """
        SELECT *
        FROM flyway.flyway_schema_history
        LIMIT 0
        """;

    try (Statement statement = connection.createStatement()) {
      SQLException exception = assertThrows(
          SQLException.class,
          () -> statement.executeQuery(sql),
          "The runtime role must not read Flyway metadata."
      );

      assertEquals(
          PERMISSION_DENIED,
          exception.getSQLState(),
          "Access to Flyway metadata must fail with insufficient privilege."
      );
    }
  }
}
