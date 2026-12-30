package com.lcsalvess.dovaryn.specialized.database.support.legacy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assertions;

/**
 * Assertions for Flyway migration history during legacy database upgrades.
 *
 * <p>Verifies migration checksums, complete history preservation,
 * metadata table placement, and relocation between legacy and dedicated
 * metadata schemas.
 */
public final class FlywayHistoryAssertions {

  private static final String HISTORY_TABLE =
      "flyway_schema_history";

  private static final String FLYWAY_SCHEMA =
      "flyway";

  private static final int LEGACY_BASELINE =
      19;

  private static final List<String> TRACKED_SCHEMAS = List.of(
      "public",
      "dovaryn_core",
      "core",
      FLYWAY_SCHEMA
  );

  private FlywayHistoryAssertions() {
    throw new UnsupportedOperationException(
        "Utility class must not be instantiated."
    );
  }

  // ---------------------------------------------------------------------
  // Baseline checksums
  // ---------------------------------------------------------------------

  /**
   * Captures the successful SQL migration checksums from V1 through V19.
   *
   * @param connection database connection
   * @param schema     schema containing Flyway history
   * @return migration versions and their checksums
   * @throws SQLException if the history cannot be read
   */
  public static Map<String, Integer> captureBaseline(
      Connection connection,
      String schema
  ) throws SQLException {

    return readBaselineChecksums(connection, schema);
  }

  /**
   * Reads successful SQL migration checksums from V1 through V19.
   *
   * <p>The schema is validated before being included in the SQL statement.
   *
   * @param connection database connection
   * @param schema     schema containing Flyway history
   * @return migration versions and their checksums
   * @throws SQLException if the history cannot be read
   */
  public static Map<String, Integer> readBaselineChecksums(
      Connection connection,
      String schema
  ) throws SQLException {

    Map<String, Integer> checksums = new LinkedHashMap<>();

    String sql =
        """
        SELECT version, checksum
        FROM %s
        WHERE success
          AND type = 'SQL'
          AND version IS NOT NULL
          AND CASE
              WHEN version ~ '^[0-9]+([.][0-9]+)*$'
              THEN split_part(version, '.', 1)::integer BETWEEN 1 AND %d
              ELSE FALSE
          END
        ORDER BY version
        """.formatted(
            qualifiedHistoryTable(schema),
            LEGACY_BASELINE
        );

    try (Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {

      while (resultSet.next()) {
        checksums.put(
            resultSet.getString("version"),
            resultSet.getObject("checksum", Integer.class)
        );
      }
    }

    return Map.copyOf(checksums);
  }

  /**
   * Asserts that the original baseline checksums remain unchanged.
   *
   * @param connection        database connection
   * @param expectedChecksums original baseline checksums
   * @param schema            schema containing Flyway history
   * @throws SQLException if the history cannot be read
   */
  public static void assertBaselinePreserved(
      Connection connection,
      Map<String, Integer> expectedChecksums,
      String schema
  ) throws SQLException {

    assertEquals(
        expectedChecksums,
        readBaselineChecksums(connection, schema),
        "V1-V19 migration checksums must remain unchanged."
    );
  }

  // ---------------------------------------------------------------------
  // Complete migration history snapshots
  // ---------------------------------------------------------------------

  /**
   * Captures every row and relevant column in Flyway's history table.
   *
   * <p>All successful and unsuccessful migration records are included.
   * This allows relocation tests to verify that no history entry was
   * removed, recreated, or modified.
   *
   * @param connection database connection
   * @param schema     schema containing Flyway history
   * @return immutable snapshot ordered by installed rank
   * @throws SQLException if the history cannot be read
   */
  public static List<MigrationHistorySnapshot> capture(
      Connection connection,
      String schema
  ) throws SQLException {

    List<MigrationHistorySnapshot> history = new ArrayList<>();

    String sql =
        """
        SELECT
            installed_rank,
            version,
            description,
            type,
            script,
            checksum,
            installed_by,
            installed_on,
            execution_time,
            success
        FROM %s
        ORDER BY installed_rank
        """.formatted(qualifiedHistoryTable(schema));

    try (Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {

      while (resultSet.next()) {
        OffsetDateTime installedOn = resultSet.getObject(
            "installed_on",
            OffsetDateTime.class
        );

        history.add(
            new MigrationHistorySnapshot(
                resultSet.getInt("installed_rank"),
                resultSet.getString("version"),
                resultSet.getString("description"),
                resultSet.getString("type"),
                resultSet.getString("script"),
                resultSet.getObject("checksum", Integer.class),
                resultSet.getString("installed_by"),
                installedOn.toInstant(),
                resultSet.getInt("execution_time"),
                resultSet.getBoolean("success")
            )
        );
      }
    }

    return List.copyOf(history);
  }

  /**
   * Asserts that every Flyway history record remains unchanged.
   *
   * @param connection      database connection
   * @param expectedHistory original history snapshot
   * @param schema          schema containing Flyway history
   * @throws SQLException if the history cannot be read
   */
  public static void assertUnchanged(
      Connection connection,
      List<MigrationHistorySnapshot> expectedHistory,
      String schema
  ) throws SQLException {

    assertEquals(
        expectedHistory,
        capture(connection, schema),
        "Flyway migration history must remain unchanged in schema "
            + schema + "."
    );
  }

  /**
   * Immutable representation of a Flyway history row.
   *
   * <p>The installation timestamp is normalized to an Instant so that
   * comparisons are independent of the JDBC offset representation.
   */
  public record MigrationHistorySnapshot(
      int installedRank,
      String version,
      String description,
      String type,
      String script,
      Integer checksum,
      String installedBy,
      Instant installedOn,
      int executionTime,
      boolean success
  ) {
  }

  // ---------------------------------------------------------------------
  // Migration status
  // ---------------------------------------------------------------------

  /**
   * Checks whether a SQL migration was successfully applied.
   *
   * <p>Uses the dedicated Flyway metadata schema.
   *
   * @param connection database connection
   * @param version    migration version
   * @return whether the migration was successfully applied
   * @throws SQLException if the history cannot be queried
   */
  public static boolean migrationSucceeded(
      Connection connection,
      int version
  ) throws SQLException {

    return migrationSucceeded(
        connection,
        FLYWAY_SCHEMA,
        version
    );
  }

  /**
   * Checks whether a SQL migration was successfully applied.
   *
   * @param connection database connection
   * @param schema     schema containing Flyway history
   * @param version    migration version
   * @return whether the migration was successfully applied
   * @throws SQLException if the history cannot be queried
   */
  public static boolean migrationSucceeded(
      Connection connection,
      String schema,
      int version
  ) throws SQLException {

    String sql =
        """
        SELECT EXISTS (
            SELECT 1
            FROM %s
            WHERE version = ?
              AND type = 'SQL'
              AND success
        )
        """.formatted(qualifiedHistoryTable(schema));

    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setString(1, Integer.toString(version));

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(resultSet.next());

        return resultSet.getBoolean(1);
      }
    }
  }

  /**
   * Counts successful versioned SQL migrations.
   *
   * <p>Uses the dedicated Flyway metadata schema.
   *
   * @param connection database connection
   * @return number of successful versioned SQL migrations
   * @throws SQLException if the history cannot be queried
   */
  public static int countSuccessfulMigrations(
      Connection connection
  ) throws SQLException {

    return countSuccessfulMigrations(
        connection,
        FLYWAY_SCHEMA
    );
  }

  /**
   * Counts successful versioned SQL migrations.
   *
   * @param connection database connection
   * @param schema     schema containing Flyway history
   * @return number of successful versioned SQL migrations
   * @throws SQLException if the history cannot be queried
   */
  public static int countSuccessfulMigrations(
      Connection connection,
      String schema
  ) throws SQLException {

    String sql =
        """
        SELECT count(*)
        FROM %s
        WHERE success
          AND type = 'SQL'
          AND version IS NOT NULL
        """.formatted(qualifiedHistoryTable(schema));

    try (Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {

      assertTrue(resultSet.next());

      return resultSet.getInt(1);
    }
  }

  /**
   * Asserts the expected number of successful SQL migrations.
   *
   * @param connection    database connection
   * @param expectedCount expected migration count
   * @throws SQLException if the history cannot be queried
   */
  public static void assertAllMigrationsSuccessful(
      Connection connection,
      int expectedCount
  ) throws SQLException {

    assertEquals(
        expectedCount,
        countSuccessfulMigrations(connection),
        "Unexpected number of successful Flyway migrations."
    );
  }

  // ---------------------------------------------------------------------
  // History table placement
  // ---------------------------------------------------------------------

  /**
   * Asserts that exactly one Flyway history table exists in the expected
   * schema among the supported legacy and metadata schemas.
   *
   * @param connection     database connection
   * @param expectedSchema expected schema
   * @throws SQLException if the catalog cannot be queried
   */
  public static void assertHistoryLocation(
      Connection connection,
      String expectedSchema
  ) throws SQLException {

    validateSchema(expectedSchema);

    for (String schema : TRACKED_SCHEMAS) {
      boolean exists = historyTableExists(connection, schema);

      if (schema.equals(expectedSchema)) {
        assertTrue(
            exists,
            "Flyway history must exist in " + expectedSchema + "."
        );
      } else {
        assertFalse(
            exists,
            "Flyway history must not remain in " + schema + "."
        );
      }
    }
  }

  /**
   * Checks whether the history table exists in a schema.
   *
   * @param connection database connection
   * @param schema     schema to inspect
   * @return whether the table exists
   * @throws SQLException if the catalog cannot be queried
   */
  public static boolean historyTableExists(
      Connection connection,
      String schema
  ) throws SQLException {

    String sql =
        """
        SELECT pg_catalog.to_regclass(?) IS NOT NULL
        """;

    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setString(
          1,
          schema + "." + HISTORY_TABLE
      );

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(resultSet.next());

        return resultSet.getBoolean(1);
      }
    }
  }

  // ---------------------------------------------------------------------
  // Legacy metadata location simulation
  // ---------------------------------------------------------------------

  /**
   * Moves Flyway history between supported schemas to simulate a legacy
   * database state.
   *
   * <p>This method is intended exclusively for disposable integration-test
   * databases. The source and destination must be different supported
   * schemas, the source table must exist, and the destination table must
   * not already exist.
   *
   * <p>The existing table is moved; it is not recreated.
   *
   * @param connection        administrative database connection
   * @param sourceSchema      current history schema
   * @param destinationSchema simulated legacy history schema
   * @throws SQLException if the relocation cannot be performed
   */
  public static void simulateLegacyMetadataLocation(
      Connection connection,
      String sourceSchema,
      String destinationSchema
  ) throws SQLException {

    validateSchema(sourceSchema);
    validateSchema(destinationSchema);

    Assertions.assertNotEquals(
        sourceSchema,
        destinationSchema,
        "Source and destination schemas must be different."
    );

    assertTrue(
        historyTableExists(connection, sourceSchema),
        "Flyway history must exist in source schema " + sourceSchema + "."
    );

    assertFalse(
        historyTableExists(connection, destinationSchema),
        "Flyway history already exists in destination schema "
            + destinationSchema + "."
    );

    String sql =
        "ALTER TABLE "
            + qualifiedHistoryTable(sourceSchema)
            + " SET SCHEMA "
            + quoteIdentifier(destinationSchema);

    try (Statement statement = connection.createStatement()) {
      statement.execute(sql);
    }

    assertTrue(
        historyTableExists(connection, destinationSchema),
        "Flyway history must exist in destination schema after relocation."
    );

    assertFalse(
        historyTableExists(connection, sourceSchema),
        "Flyway history must no longer exist in source schema."
    );
  }

  // ---------------------------------------------------------------------
  // SQL identifier validation
  // ---------------------------------------------------------------------

  private static String qualifiedHistoryTable(String schema) {
    // The table name is a trusted constant; only the schema needs validation.
    return quoteIdentifier(schema) + ".\"" + HISTORY_TABLE + "\"";
  }

  private static String quoteIdentifier(String schema) {
    validateSchema(schema);

    return "\"" + schema + "\"";
  }

  private static void validateSchema(String schema) {
    if (!TRACKED_SCHEMAS.contains(schema)) {
      throw new IllegalArgumentException(
          "Unsupported Flyway history schema: " + schema
      );
    }
  }
}
