package com.lcsalvess.dovaryn.specialized.database.support.legacy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Creates the temporary legacy roles and configures passwords for the roles
 * used by the legacy database upgrade integration test.
 *
 * <p>Identifiers and password values are quoted by PostgreSQL's
 * {@code format()} function using {@code %I} and {@code %L}. The format
 * templates are fixed by this class; all variable values are supplied as
 * parameters to a prepared statement.
 */
public final class DatabaseRoleProvisioner {

  private static final Pattern SAFE_IDENTIFIER = Pattern.compile(
      "^[a-z_][a-z0-9_]*$"
  );

  private DatabaseRoleProvisioner() {
  }

  /**
   * Creates the historical owner, migrator and application roles, then grants
   * the minimum schema and database permissions needed to reproduce the
   * legacy baseline.
   *
   * @param connection administrative connection used for role provisioning
   * @param databaseName database to which the legacy roles need CONNECT
   * @param legacyOwner historical owner role
   * @param legacyMigrator historical migrator role
   * @param legacyApp historical application role
   * @param ownerPassword password assigned to the historical owner role
   * @throws SQLException if PostgreSQL rejects a role or grant statement
   */
  public static void createLegacyRoles(
      Connection connection,
      String databaseName,
      String legacyOwner,
      String legacyMigrator,
      String legacyApp,
      String ownerPassword
  ) throws SQLException {

    Objects.requireNonNull(connection, "connection must not be null");
    validateIdentifier(databaseName, "databaseName");
    validateIdentifier(legacyOwner, "legacyOwner");
    validateIdentifier(legacyMigrator, "legacyMigrator");
    validateIdentifier(legacyApp, "legacyApp");
    requirePassword(ownerPassword, "ownerPassword");

    requireDistinctIdentifiers(
        legacyOwner,
        legacyMigrator,
        legacyApp
    );

    executeFormatted(
        connection,
        "CREATE ROLE %I LOGIN PASSWORD %L",
        legacyOwner,
        ownerPassword
    );

    executeFormatted(
        connection,
        "CREATE ROLE %I LOGIN",
        legacyMigrator
    );

    executeFormatted(
        connection,
        "CREATE ROLE %I LOGIN",
        legacyApp
    );

    executeFormatted(
        connection,
        "GRANT CONNECT ON DATABASE %I TO %I, %I, %I",
        databaseName,
        legacyOwner,
        legacyMigrator,
        legacyApp
    );

    executeFormatted(
        connection,
        "GRANT USAGE, CREATE ON SCHEMA public TO %I",
        legacyOwner
    );

    executeFormatted(
        connection,
        "GRANT USAGE ON SCHEMA public TO %I",
        legacyApp
    );
  }

  /**
   * Assigns passwords to the Dovaryn migration and runtime roles.
   *
   * @param connection administrative connection used for role alteration
   * @param migratorRole migration role name
   * @param migratorPassword migration role password
   * @param appRole runtime application role name
   * @param appPassword runtime application role password
   * @throws SQLException if PostgreSQL rejects either ALTER ROLE statement
   */
  public static void setRolePasswords(
      Connection connection,
      String migratorRole,
      String migratorPassword,
      String appRole,
      String appPassword
  ) throws SQLException {

    Objects.requireNonNull(connection, "connection must not be null");
    validateIdentifier(migratorRole, "migratorRole");
    validateIdentifier(appRole, "appRole");
    requirePassword(migratorPassword, "migratorPassword");
    requirePassword(appPassword, "appPassword");

    requireDistinctIdentifiers(migratorRole, appRole);

    executeFormatted(
        connection,
        "ALTER ROLE %I PASSWORD %L",
        migratorRole,
        migratorPassword
    );

    executeFormatted(
        connection,
        "ALTER ROLE %I PASSWORD %L",
        appRole,
        appPassword
    );
  }

  /**
   * Executes a fixed SQL template after PostgreSQL safely quotes every
   * variable identifier and literal through {@code format()}.
   *
   * <p>The inspection suppression is limited to this execution boundary:
   * callers can provide only the fixed templates declared in this class,
   * while all external values are bound parameters and formatted with
   * PostgreSQL's {@code %I}/{@code %L} conversions.
   */
  private static void executeFormatted(
      Connection connection,
      String format,
      Object... arguments
  ) throws SQLException {

    String sql = formatSql(connection, format, arguments);

    try (Statement statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }

  private static String formatSql(
      Connection connection,
      String format,
      Object... arguments
  ) throws SQLException {

    Objects.requireNonNull(format, "format must not be null");

    String query = "SELECT pg_catalog.format(?" + ", ?".repeat(arguments.length) +
        ')';

    try (PreparedStatement statement = connection.prepareStatement(
        query
    )) {
      statement.setString(1, format);

      for (int index = 0; index < arguments.length; index++) {
        statement.setObject(index + 2, arguments[index]);
      }

      try (ResultSet resultSet = statement.executeQuery()) {
        if (!resultSet.next()) {
          throw new SQLException(
              "PostgreSQL did not return the formatted SQL statement."
          );
        }

        String sql = resultSet.getString(1);

        if (sql == null || resultSet.next()) {
          throw new SQLException(
              "PostgreSQL returned an invalid formatted SQL result."
          );
        }

        return sql;
      }
    }
  }

  private static void validateIdentifier(
      String identifier,
      String parameterName
  ) {
    if (identifier == null
        || !SAFE_IDENTIFIER.matcher(identifier).matches()) {
      throw new IllegalArgumentException(
          parameterName + " is not a valid PostgreSQL identifier."
      );
    }
  }

  private static void requirePassword(String password, String parameterName) {
    if (password == null || password.isBlank()) {
      throw new IllegalArgumentException(
          parameterName + " must not be null or blank."
      );
    }
  }

  private static void requireDistinctIdentifiers(String... identifiers) {
    Set<String> uniqueIdentifiers = new HashSet<>();

    for (String identifier : identifiers) {
      if (!uniqueIdentifiers.add(identifier)) {
        throw new IllegalArgumentException(
            "Role identifiers must be distinct."
        );
      }
    }
  }
}
