package com.lcsalvess.dovaryn.specialized.database.support.legacy;

import java.util.Arrays;
import org.jspecify.annotations.NonNull;

/**
 * Loads and validates the environment configuration for legacy database
 * upgrade integration tests. Target validation is deliberately separated
 * from credential loading so credentials are not read before the database
 * host and database name have been checked by the test.
 */
public final class DatabaseTestEnvironment {

  private DatabaseTestEnvironment() {
  }

  /**
   * Loads the target JDBC URL, parses its connection details, and verifies
   * that its host is explicitly allowlisted.
   *
   * @return validated target database information
   */
  public static TargetDatabase loadTargetDatabase() {
    String databaseUrl = requiredEnvironmentVariable(
        "LEGACY_UPGRADE_DB_URL"
    );

    DatabaseScriptExecutor.DatabaseConnectionInfo connectionInfo =
        DatabaseScriptExecutor.databaseConnectionInfo(databaseUrl);

    assertAllowedHost(connectionInfo.host());

    return new TargetDatabase(databaseUrl, connectionInfo);
  }

  /**
   * Loads test credentials after the caller has validated the target database.
   *
   * @return credentials required by the legacy upgrade scenario
   */
  public static Credentials loadCredentials() {
    return new Credentials(
        requiredEnvironmentVariable("LEGACY_UPGRADE_ADMIN_USER"),
        requiredEnvironmentVariable("LEGACY_UPGRADE_ADMIN_PASSWORD"),
        requiredEnvironmentVariable("LEGACY_UPGRADE_OWNER_PASSWORD"),
        requiredEnvironmentVariable("LEGACY_UPGRADE_MIGRATOR_PASSWORD"),
        requiredEnvironmentVariable("LEGACY_UPGRADE_APP_PASSWORD")
    );
  }

  private static void assertAllowedHost(String host) {
    String allowedHosts = requiredEnvironmentVariable(
        "LEGACY_UPGRADE_ALLOWED_HOSTS"
    );

    boolean allowed = Arrays.stream(allowedHosts.split(","))
        .map(String::trim)
        .filter(value -> !value.isEmpty())
        .anyMatch(value -> value.equalsIgnoreCase(host));

    if (!allowed) {
      throw new IllegalStateException(
          "Database host is not explicitly allowed: " + host
      );
    }
  }

  private static String requiredEnvironmentVariable(String name) {
    String value = System.getenv(name);

    if (value == null || value.isBlank()) {
      throw new IllegalStateException(
          "Required environment variable is missing: " + name
      );
    }

    return value;
  }

  public record TargetDatabase(
      String databaseUrl,
      DatabaseScriptExecutor.DatabaseConnectionInfo connectionInfo
  ) {

    @Override
    public @NonNull String toString() {
      return "TargetDatabase[databaseUrl=REDACTED, connectionInfo="
          + connectionInfo + "]";
    }
  }

  public record Credentials(
      String adminUsername,
      String adminPassword,
      String ownerPassword,
      String migratorPassword,
      String appPassword
  ) {

    @Override
    public @NonNull String toString() {
      return "Credentials[credentials=REDACTED]";
    }
  }
}
