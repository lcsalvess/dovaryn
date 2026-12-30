package com.lcsalvess.dovaryn.specialized.database.support.privilege;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import org.jspecify.annotations.NonNull;

/**
 * Connection settings for the least-privilege integration tests, read from the
 * {@code PRIVILEGE_TEST_*} environment variables.
 */
public record PrivilegeTestCredentials(
    String databaseUrl,
    String migratorUsername,
    String migratorPassword,
    String appUsername,
    String appPassword
) {

  /**
   * Loads the credentials, skipping the calling test when any variable is missing.
   */
  public static PrivilegeTestCredentials fromEnvironment() {
    String url = System.getenv("PRIVILEGE_TEST_DB_URL");
    String migratorUsername = System.getenv("PRIVILEGE_TEST_MIGRATOR_USER");
    String migratorPassword = System.getenv("PRIVILEGE_TEST_MIGRATOR_PASSWORD");
    String appUsername = System.getenv("PRIVILEGE_TEST_APP_USER");
    String appPassword = System.getenv("PRIVILEGE_TEST_APP_PASSWORD");

    assumeTrue(
        isPresent(url)
            && isPresent(migratorUsername)
            && isPresent(migratorPassword)
            && isPresent(appUsername)
            && isPresent(appPassword),
        "PRIVILEGE_TEST_* environment variables are not set"
    );

    return new PrivilegeTestCredentials(
        url,
        migratorUsername,
        migratorPassword,
        appUsername,
        appPassword
    );
  }

  /**
   * Opens a connection authenticated as the migration role.
   */
  public Connection openMigratorConnection() throws SQLException {
    return DriverManager.getConnection(databaseUrl, migratorUsername, migratorPassword);
  }

  /**
   * Opens a connection authenticated as the runtime role.
   */
  public Connection openAppConnection() throws SQLException {
    return DriverManager.getConnection(databaseUrl, appUsername, appPassword);
  }

  private static boolean isPresent(String value) {
    return value != null && !value.isBlank();
  }

  @Override
  public @NonNull String toString() {
    return "PrivilegeTestCredentials[credentials=REDACTED]";
  }
}
