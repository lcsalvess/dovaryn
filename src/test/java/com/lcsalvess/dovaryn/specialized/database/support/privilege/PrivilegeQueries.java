package com.lcsalvess.dovaryn.specialized.database.support.privilege;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Read-only PostgreSQL catalog and privilege queries used by the
 * least-privilege integration tests.
 */
public final class PrivilegeQueries {

  private final PrivilegeTestCredentials credentials;

  public PrivilegeQueries(PrivilegeTestCredentials credentials) {
    this.credentials = credentials;
  }

  /** Returns the schema name, or {@code null} when it does not exist. */
  public static String schemaNameOrNull(
      Connection connection,
      String schemaName
  ) throws SQLException {
    return queryString(
        connection,
        "SELECT to_regnamespace(?)::text",
        schemaName
    );
  }

  /** Returns the relation name, or {@code null} when it does not exist. */
  public static String relationNameOrNull(
      Connection connection,
      String qualifiedName
  ) throws SQLException {
    return queryString(connection, "SELECT to_regclass(?)::text", qualifiedName);
  }

  /** Returns the function signature, or {@code null} when it does not exist. */
  public static String functionNameOrNull(
      Connection connection,
      String qualifiedName
  ) throws SQLException {
    return queryString(connection, "SELECT to_regprocedure(?)::text", qualifiedName);
  }

  public boolean migratorCanCreateInPublic() throws SQLException {
    try (Connection connection = credentials.openMigratorConnection()) {
      return queryBoolean(
          connection,
          "SELECT has_schema_privilege(current_user, 'public', 'CREATE')"
      );
    }
  }

  public boolean appHasSequencePrivilege(String sequence, String privilege)
      throws SQLException {
    try (Connection connection = credentials.openAppConnection()) {
      return queryBoolean(
          connection,
          "SELECT has_sequence_privilege(current_user, ?, ?)",
          sequence,
          privilege
      );
    }
  }

  public boolean appHasTablePrivilege(String table, String privilege) throws SQLException {
    try (Connection connection = credentials.openAppConnection()) {
      return queryBoolean(
          connection,
          "SELECT has_table_privilege(current_user, ?, ?)",
          table,
          privilege
      );
    }
  }

  public boolean appHasColumnPrivilege(
      String table,
      String column,
      String privilege
  ) throws SQLException {
    try (Connection connection = credentials.openAppConnection()) {
      return queryBoolean(
          connection,
          "SELECT has_column_privilege(current_user, ?, ?, ?)",
          table,
          column,
          privilege
      );
    }
  }

  public boolean appCanExecuteFunction(String function) throws SQLException {
    try (Connection connection = credentials.openAppConnection()) {
      return queryBoolean(
          connection,
          "SELECT has_function_privilege(current_user, ?, 'EXECUTE')",
          function
      );
    }
  }

  /**
   * Checks whether PostgreSQL PUBLIC has EXECUTE on the given function.
   *
   * <p>PUBLIC is represented by grantee OID zero in the function ACL.
   * When {@code proacl} is null, PostgreSQL's default function ACL is used.
   */
  public boolean publicCanExecuteFunction(String function) throws SQLException {
    String sql =
        """
        SELECT EXISTS (
            SELECT 1
            FROM pg_catalog.pg_proc AS p
            CROSS JOIN LATERAL pg_catalog.aclexplode(
                COALESCE(
                    p.proacl,
                    pg_catalog.acldefault('f', p.proowner)
                )
            ) AS acl
            WHERE p.oid = pg_catalog.to_regprocedure(?)
              AND acl.grantee = 0
              AND acl.privilege_type = 'EXECUTE'
        )
        """;

    try (Connection connection = credentials.openMigratorConnection()) {
      return queryBoolean(connection, sql, function);
    }
  }

  private static String queryString(
      Connection connection,
      String sql,
      String parameter
  ) throws SQLException {
    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setString(1, parameter);

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(resultSet.next());
        return resultSet.getString(1);
      }
    }
  }

  private static boolean queryBoolean(
      Connection connection,
      String sql,
      String... parameters
  ) throws SQLException {
    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      for (int index = 0; index < parameters.length; index++) {
        statement.setString(index + 1, parameters[index]);
      }

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(resultSet.next());
        return resultSet.getBoolean(1);
      }
    }
  }
}
