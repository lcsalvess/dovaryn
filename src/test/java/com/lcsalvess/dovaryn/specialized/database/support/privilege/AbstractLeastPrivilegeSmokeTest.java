package com.lcsalvess.dovaryn.specialized.database.support.privilege;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.parallel.ResourceLock;

/**
 * Shared base class for least-privilege smoke tests.
 *
 * <p>Ensures migrations and callbacks execute exactly once per JVM against an
 * empty database before any subclass test methods run, and serializes test
 * execution against the shared privilege-test database.
 */
@ResourceLock("privilege-test-db")
public abstract class AbstractLeastPrivilegeSmokeTest {

  private static final Object MIGRATION_LOCK = new Object();

  private static boolean migrated;

  protected static PrivilegeTestCredentials credentials;

  protected static PrivilegeQueries privilegeQueries;

  @BeforeAll
  static void ensureMigratedAsMigrator() throws SQLException {
    synchronized (MIGRATION_LOCK) {
      if (migrated) {
        return;
      }

      credentials = PrivilegeTestCredentials.fromEnvironment();
      privilegeQueries = new PrivilegeQueries(credentials);

      assertTrue(
          privilegeQueries.migratorCanCreateInPublic(),
          "Bootstrap must grant temporary CREATE on public before V35."
      );

      PrivilegeTestMigrationRunner.migrateWithCallbacks(
          credentials,
          PrivilegeProbeCatalog.FLYWAY_SCHEMA,
          PrivilegeTestMigrationRunner.timezoneVerificationCallback()
      );

      assertFalse(
          privilegeQueries.migratorCanCreateInPublic(),
          "The afterMigrate callback must revoke temporary CREATE on public."
      );

      migrated = true;
    }
  }

  /**
   * Opens a connection authenticated as the migration role.
   *
   * @return an authenticated migration-role connection
   * @throws SQLException if the connection cannot be established
   */
  protected static Connection openMigratorConnection() throws SQLException {
    return credentials.openMigratorConnection();
  }

  /**
   * Opens a connection authenticated as the application runtime role.
   *
   * @return an authenticated application-role connection
   * @throws SQLException if the connection cannot be established
   */
  protected static Connection openAppConnection() throws SQLException {
    return credentials.openAppConnection();
  }

  /**
   * Executes trusted test SQL using the migration-role connection.
   *
   * @param sql predefined SQL statement controlled by the test code
   * @throws SQLException if the statement cannot be executed
   */
  protected static void executeAsMigrator(String sql) throws SQLException {
    executeTrustedSql(openMigratorConnection(), sql);
  }

  /**
   * Executes trusted test SQL using the application runtime connection.
   *
   * @param sql predefined SQL statement controlled by the test code
   * @throws SQLException if the statement cannot be executed
   */
  protected static void executeAsApp(String sql) throws SQLException {
    executeTrustedSql(openAppConnection(), sql);
  }

  /**
   * Executes a predefined SQL statement using an authenticated connection.
   *
   * <p>Only SQL statements defined and controlled by the test code are
   * accepted. External or untrusted input must never be passed here.
   *
   * @param connection authenticated database connection
   * @param sql        predefined SQL statement controlled by the test code
   * @throws SQLException if the statement cannot be executed
   */
  private static void executeTrustedSql(
      Connection connection,
      String sql
  ) throws SQLException {
    try (connection;
         Statement statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }
}
