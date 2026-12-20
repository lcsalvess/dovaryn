package com.lcsalvess.dovaryn.integration.infrastructure.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(
    named = "LEGACY_UPGRADE_DB_URL",
    matches = ".+"
)
@DisplayName("Upgrade from the legacy PostgreSQL schema")
class LegacyDatabaseUpgradeTests {

  private static final String DATABASE_NAME =
      "dovaryn_legacy_upgrade_ci";

  private static final String CORE_SCHEMA = "dovaryn_core";

  private static final String ADMIN_SCHEMA = "dovaryn_admin";

  private static final ZoneId LEGACY_TIMESTAMP_ZONE =
      ZoneId.of("America/Sao_Paulo");

  private static final String LEGACY_OWNER = "banking_legacy_owner";

  private static final String LEGACY_MIGRATOR = "banking_migrator";

  private static final String LEGACY_APP = "banking_app";

  private static final String MIGRATOR = "dovaryn_migrator";

  private static final String APP = "dovaryn_api";

  private static final String LEGACY_AUDIT_EVENT_TYPE =
      "LEGACY_UPGRADE_TEST";

  private static final String LEGACY_AUDIT_OUTCOME =
      "SUCCESS";

  private static final String LEGACY_AUDIT_ACTOR_TYPE =
      "ANONYMOUS";

  private static final String LEGACY_AUDIT_ENTITY_TYPE =
      "UPGRADE_TEST";

  private static final String LEGACY_AUDIT_ENTITY_ID =
      "legacy-row-1";

  private static final int LEGACY_BASELINE = 19;

  private static final int FINAL_VERSION = 36;

  private static final long PSQL_TIMEOUT_SECONDS = 120;

  private static final long PSQL_TERMINATION_TIMEOUT_SECONDS = 10;

  private static final String PERMISSION_DENIED = "42501";

  private static final Pattern JDBC_URL_PATTERN = Pattern.compile(
      "^jdbc:postgresql://(\\[[^]]+]|[^/:?]+)(?::(\\d+))?/([^?]+)(?:\\?.*)?$"
  );

  private static final List<String> ROLES = List.of(
      LEGACY_OWNER,
      LEGACY_MIGRATOR,
      LEGACY_APP,
      MIGRATOR,
      APP
  );

  private static final List<String> TABLES = List.of(
      "accounts",
      "addresses",
      "audit_events",
      "audit_event_query_snapshots",
      "audit_event_query_snapshot_items",
      "checking_accounts",
      "clients",
      "savings_accounts",
      "transaction_idempotency_requests",
      "transactions",
      "users"
  );

  private static final List<String> SEQUENCES = List.of(
      "account_number_seq",
      "accounts_id_seq",
      "addresses_id_seq",
      "audit_events_id_seq",
      "clients_id_seq",
      "employee_id_seq",
      "transaction_idempotency_requests_id_seq",
      "transactions_id_seq",
      "users_id_seq"
  );

  private static final List<String> FUNCTIONS = List.of(
      "trim_java(text)",
      "audit_events_reject_change()",
      "transactions_reject_change()",
      "validate_user_identity_before_insert()",
      "prevent_user_identity_update()",
      "protect_system_migration_identity()",
      "next_employee_id()"
  );

  @Test
  @DisplayName(
      "Preserves legacy data and migration history while upgrading to dovaryn_core"
  )
  void shouldUpgradeLegacyDatabaseWithoutLosingMigrationHistory()
      throws Exception {

    // Validate the target before loading any additional credentials.
    String databaseUrl = requiredEnvironmentVariable(
        "LEGACY_UPGRADE_DB_URL"
    );

    DatabaseConnectionInfo database = databaseConnectionInfo(databaseUrl);

    assertAllowedHost(database.host());

    assertEquals(
        DATABASE_NAME,
        database.database(),
        "Use a dedicated disposable database for this test."
    );

    UpgradeCredentials credentials =
        UpgradeCredentials.fromEnvironment(databaseUrl);

    try (Connection admin = DriverManager.getConnection(
        credentials.databaseUrl(),
        credentials.adminUsername(),
        credentials.adminPassword()
    )) {
      try (Statement statement = admin.createStatement()) {
        statement.execute("SET standard_conforming_strings = on");
      }

      assertDatabaseIsEmpty(admin);
      assertLegacyRolesAreAvailable(admin);

      createLegacyRoles(admin, credentials.ownerPassword());

      // -----------------------------------------------------------
      // Phase 1: reproduce the legacy database.
      // -----------------------------------------------------------

      migrateLegacyBaseline(
          credentials.databaseUrl(),
          credentials.ownerPassword()
      );

      Map<String, Integer> legacyChecksums;
      try (Connection legacyOwner = DriverManager.getConnection(
          credentials.databaseUrl(),
          LEGACY_OWNER,
          credentials.ownerPassword()
      )) {
        legacyChecksums = readBaselineChecksums(legacyOwner, "public");
      }

      assertEquals(
          LEGACY_BASELINE,
          legacyChecksums.size(),
          "The legacy baseline must contain V1 through V19."
      );

      assertEquals(
          LEGACY_OWNER,
          relationOwner(admin, "public.flyway_schema_history")
      );

      assertEquals(
          LEGACY_OWNER,
          relationOwner(admin, "public.accounts")
      );

      assertEquals(
          LEGACY_OWNER,
          relationOwner(admin, "public.audit_events")
      );

      // Insert representative legacy data before changing ownership
      // or moving any database objects.
      final AuditEventSnapshot legacyAuditEvent = insertLegacyAuditEvent(
          credentials.databaseUrl(),
          credentials.ownerPassword()
      );

      // -----------------------------------------------------------
      // Phase 2: bootstrap the new roles and transfer ownership.
      // -----------------------------------------------------------

      executeSqlScript(
          "scripts/db/bootstrap-roles.sql",
          database,
          credentials.adminUsername(),
          credentials.adminPassword()
      );

      setRolePasswords(
          admin,
          credentials.migratorPassword(),
          credentials.appPassword()
      );

      assertTrue(roleExists(admin, MIGRATOR));
      assertTrue(roleExists(admin, APP));

      assertFalse(roleExists(admin, LEGACY_MIGRATOR));
      assertFalse(roleExists(admin, LEGACY_APP));

      executeSqlScript(
          "scripts/db/transfer-existing-ownership.sql",
          database,
          credentials.adminUsername(),
          credentials.adminPassword()
      );

      assertEquals(
          MIGRATOR,
          relationOwner(admin, "public.flyway_schema_history"),
          "The ownership transfer must include Flyway history."
      );

      assertEquals(
          MIGRATOR,
          relationOwner(admin, "public.accounts"),
          "The ownership transfer must include application tables."
      );

      assertEquals(
          MIGRATOR,
          relationOwner(admin, "public.audit_events"),
          "The ownership transfer must include audit events."
      );

      executeSqlScript(
          "scripts/db/prepare-existing-schema.sql",
          database,
          credentials.adminUsername(),
          credentials.adminPassword()
      );

      assertNull(
          relationOwnerOrNull(admin, "public.flyway_schema_history"),
          "Flyway history must no longer remain in public."
      );

      assertEquals(
          MIGRATOR,
          relationOwner(admin, CORE_SCHEMA + ".flyway_schema_history")
      );

      assertTrue(
          migrationSucceeded(admin, LEGACY_BASELINE),
          "V19 must remain successful after the history table is moved."
      );

      assertFalse(
          migrationSucceeded(admin, 35),
          "V35 must not be applied during database preparation."
      );

      assertFalse(
          migrationSucceeded(admin, FINAL_VERSION),
          "V36 must not be applied during database preparation."
      );

      // -----------------------------------------------------------
      // Phase 3: apply V20-V34 without the final privilege callback.
      // -----------------------------------------------------------

      migrateIntermediateVersions(
          credentials.databaseUrl(),
          credentials.migratorPassword()
      );

      assertTrue(
          migrationSucceeded(admin, 34),
          "V34 must be applied before V35."
      );

      assertFalse(
          migrationSucceeded(admin, 35),
          "V35 must remain pending until the final migration phase."
      );

      assertFalse(
          migrationSucceeded(admin, FINAL_VERSION),
          "V36 must remain pending until the final migration phase."
      );

      assertEquals(
          MIGRATOR,
          relationOwner(admin, "public.accounts"),
          "The application tables must still be in public before V35."
      );

      assertNull(
          relationOwnerOrNull(admin, CORE_SCHEMA + ".accounts"),
          "V35 must be responsible for moving application tables."
      );

      // The audit row must also remain in the legacy schema until V35.
      assertEquals(
          legacyAuditEvent,
          readAuditEventSnapshot(
              admin,
              "public",
              legacyAuditEvent.id()
          ),
          "Legacy audit data must retain the same values before V35."
      );

      // -----------------------------------------------------------
      // Phase 4: apply V35, V36 and the final afterMigrate callback.
      // -----------------------------------------------------------

      migrateFinalVersion(
          credentials.databaseUrl(),
          credentials.migratorPassword()
      );

      assertTrue(
          migrationSucceeded(admin, 35),
          "V35 must be successfully recorded."
      );

      assertTrue(
          migrationSucceeded(admin, FINAL_VERSION),
          "V36 must be successfully recorded."
      );

      // -----------------------------------------------------------
      // Phase 5: verify history, data and object placement.
      // -----------------------------------------------------------

      Map<String, Integer> finalChecksums =
          readBaselineChecksums(admin, CORE_SCHEMA);

      assertEquals(
          legacyChecksums,
          finalChecksums,
          "V1-V19 checksums must remain unchanged."
      );

      assertEquals(
          FINAL_VERSION,
          countSuccessfulMigrations(admin),
          "All migrations V1-V36 must be successful."
      );

      assertNull(
          relationOwnerOrNull(admin, "public.flyway_schema_history"),
          "Flyway history must exist only in dovaryn_core."
      );

      assertEquals(
          MIGRATOR,
          relationOwner(admin, CORE_SCHEMA + ".flyway_schema_history")
      );

      assertApplicationObjectsWereMoved(admin);

      assertLegacyAuditEventWasPreserved(
          admin,
          legacyAuditEvent
      );

      assertSystemMigrationIdentityWasHardened(admin);

      // -----------------------------------------------------------
      // Phase 6: verify final ownership and privileges.
      // -----------------------------------------------------------

      assertEquals(
          MIGRATOR,
          schemaOwner(admin)
      );

      assertTrue(
          hasSchemaPrivilege(admin, MIGRATOR, CORE_SCHEMA, "CREATE"),
          "The migrator must retain CREATE on dovaryn_core."
      );

      assertFalse(
          hasSchemaPrivilege(admin, MIGRATOR, "public", "CREATE"),
          "The migrator must no longer have CREATE on public."
      );

      assertTrue(
          hasSchemaPrivilege(admin, APP, CORE_SCHEMA, "USAGE"),
          "The runtime role must have USAGE on dovaryn_core."
      );

      assertFalse(
          hasSchemaPrivilege(admin, APP, CORE_SCHEMA, "CREATE"),
          "The runtime role must not create objects in dovaryn_core."
      );

      assertFalse(
          hasSchemaPrivilege(admin, APP, "public", "CREATE"),
          "The runtime role must not create objects in public."
      );

      assertFalse(
          hasSchemaPrivilege(admin, APP, ADMIN_SCHEMA, "USAGE"),
          "The runtime role must not access the administrative schema."
      );

      assertNextEmployeeIdFunctionIsSecured(admin);

      // -----------------------------------------------------------
      // Phase 7: verify actual runtime database access.
      // -----------------------------------------------------------

      try (Connection app = DriverManager.getConnection(
          credentials.databaseUrl(),
          APP,
          credentials.appPassword()
      )) {
        verifyRuntimeRoleCanAccessApplicationData(app);
        verifyRuntimeRoleCannotAccessMigrationMetadata(app);
      }
    }
  }

  // ---------------------------------------------------------------------
  // Legacy database setup
  // ---------------------------------------------------------------------

  private static void assertDatabaseIsEmpty(Connection connection)
      throws SQLException {

    assertNull(
        relationOwnerOrNull(connection, "public.flyway_schema_history"),
        "The test database must not already contain Flyway history."
    );

    assertNull(
        relationOwnerOrNull(connection, CORE_SCHEMA + ".flyway_schema_history"),
        "The test database must not already contain the target history."
    );

    assertFalse(
        schemaExists(connection, CORE_SCHEMA),
        "The target application schema must not already exist."
    );

    assertFalse(
        schemaExists(connection, ADMIN_SCHEMA),
        "The administrative schema must not already exist."
    );

    for (String table : TABLES) {
      assertNull(
          relationOwnerOrNull(connection, "public." + table),
          () -> "Legacy table already exists: public." + table
      );

      assertNull(
          relationOwnerOrNull(connection, CORE_SCHEMA + "." + table),
          () -> "Target table already exists: " + CORE_SCHEMA + "." + table
      );
    }

    for (String sequence : SEQUENCES) {
      assertNull(
          relationOwnerOrNull(connection, "public." + sequence),
          () -> "Legacy sequence already exists: public." + sequence
      );

      assertNull(
          relationOwnerOrNull(connection, CORE_SCHEMA + "." + sequence),
          () -> "Target sequence already exists: "
              + CORE_SCHEMA + "." + sequence
      );
    }

    for (String function : FUNCTIONS) {
      assertNull(
          functionOwnerOrNull(connection, "public." + function),
          () -> "Legacy function already exists: public." + function
      );

      assertNull(
          functionOwnerOrNull(connection, CORE_SCHEMA + "." + function),
          () -> "Target function already exists: "
              + CORE_SCHEMA + "." + function
      );
    }
  }

  private static void assertLegacyRolesAreAvailable(Connection connection)
      throws SQLException {

    for (String role : ROLES) {
      assertFalse(
          roleExists(connection, role),
          () -> "Role already exists in the PostgreSQL cluster: " + role
      );
    }
  }

  private static void createLegacyRoles(
      Connection connection,
      String ownerPassword
  ) throws SQLException {

    try (Statement statement = connection.createStatement()) {
      statement.execute(
          "CREATE ROLE " + LEGACY_OWNER
              + " LOGIN PASSWORD " + sqlLiteral(ownerPassword)
      );

      statement.execute(
          "CREATE ROLE " + LEGACY_MIGRATOR + " LOGIN"
      );

      statement.execute(
          "CREATE ROLE " + LEGACY_APP + " LOGIN"
      );

      statement.execute(
          "GRANT CONNECT ON DATABASE " + DATABASE_NAME
              + " TO " + LEGACY_OWNER + ", "
              + LEGACY_MIGRATOR + ", " + LEGACY_APP
      );

      statement.execute(
          "GRANT USAGE, CREATE ON SCHEMA public TO " + LEGACY_OWNER
      );

      statement.execute(
          "GRANT USAGE ON SCHEMA public TO " + LEGACY_APP
      );
    }
  }

  private static void setRolePasswords(
      Connection connection,
      String migratorPassword,
      String appPassword
  ) throws SQLException {

    try (Statement statement = connection.createStatement()) {
      statement.execute(
          "ALTER ROLE " + MIGRATOR
              + " PASSWORD " + sqlLiteral(migratorPassword)
      );

      statement.execute(
          "ALTER ROLE " + APP
              + " PASSWORD " + sqlLiteral(appPassword)
      );
    }
  }

  private static String sqlLiteral(String value) {
    return "'" + value.replace("'", "''") + "'";
  }

  // ---------------------------------------------------------------------
  // Legacy data preservation
  // ---------------------------------------------------------------------

  private static AuditEventSnapshot insertLegacyAuditEvent(
      String databaseUrl,
      String ownerPassword
  ) throws SQLException {

    String sql =
        """
        INSERT INTO public.audit_events (
            event_type,
            outcome,
            actor_type,
            entity_type,
            entity_id
        )
        VALUES (?, ?, ?, ?, ?)
        RETURNING id
        """;

    try (Connection connection = DriverManager.getConnection(
        databaseUrl,
        LEGACY_OWNER,
        ownerPassword
    )) {

      long id;

      try (PreparedStatement statement = connection.prepareStatement(sql)) {
        statement.setString(1, LEGACY_AUDIT_EVENT_TYPE);
        statement.setString(2, LEGACY_AUDIT_OUTCOME);
        statement.setString(3, LEGACY_AUDIT_ACTOR_TYPE);
        statement.setString(4, LEGACY_AUDIT_ENTITY_TYPE);
        statement.setString(5, LEGACY_AUDIT_ENTITY_ID);

        try (ResultSet resultSet = statement.executeQuery()) {
          assertTrue(
              resultSet.next(),
              "The legacy audit event must be inserted."
          );

          id = resultSet.getLong("id");

          assertFalse(
              resultSet.next(),
              "Only one legacy audit event must be inserted."
          );
        }
      }

      return readAuditEventSnapshot(connection, "public", id);
    }
  }

  private static void assertLegacyAuditEventWasPreserved(
      Connection connection,
      AuditEventSnapshot legacyAuditEvent
  ) throws SQLException {

    AuditEventSnapshot migratedAuditEvent = readAuditEventSnapshot(
        connection,
        CORE_SCHEMA,
        legacyAuditEvent.id()
    );

    assertEquals(
        legacyAuditEvent,
        migratedAuditEvent,
        "The audit event must retain its complete original data after V35."
    );
  }

  private static void assertSystemMigrationIdentityWasHardened(
      Connection connection
  ) throws SQLException {

    String userSql =
        """
        SELECT
            username,
            email,
            password,
            user_type,
            role,
            active
        FROM dovaryn_core.users
        WHERE LOWER(dovaryn_core.trim_java(username)) = 'system_migration'
        """;

    try (Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(userSql)) {

      assertTrue(
          resultSet.next(),
          "The system_migration technical user must exist after V36."
      );

      assertEquals(
          "system_migration",
          resultSet.getString("username"),
          "The technical username must be canonical."
      );

      assertEquals(
          "system-migration@internal.invalid",
          resultSet.getString("email"),
          "The technical email must use the reserved internal address."
      );

      assertNull(
          resultSet.getString("password"),
          "The SYSTEM technical user must not retain a password hash."
      );

      assertEquals(
          "SYSTEM",
          resultSet.getString("user_type"),
          "The technical user must remain a SYSTEM identity."
      );

      assertEquals(
          "EMPLOYEE",
          resultSet.getString("role"),
          "The technical user must retain the EMPLOYEE role."
      );

      assertFalse(
          resultSet.getBoolean("active"),
          "The technical user must remain inactive."
      );

      assertFalse(
          resultSet.next(),
          "There must be exactly one system_migration identity."
      );
    }

    String constraintsSql =
        """
        SELECT COUNT(*)
        FROM pg_catalog.pg_constraint
        WHERE conrelid = pg_catalog.to_regclass('dovaryn_core.users')
          AND contype = 'c'
          AND convalidated
          AND conname IN (
              'ck_users_password_by_type',
              'ck_users_system_migration_identity',
              'ck_users_reserved_system_migration_email',
              'ck_users_system_migration_inactive',
              'ck_users_username_not_system'
          )
        """;

    try (Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(constraintsSql)) {

      assertTrue(resultSet.next());

      assertEquals(
          5,
          resultSet.getInt(1),
          "All three new V36 constraints and the updated V11/V15 "
              + "constraints must exist and be validated."
      );
    }

    String triggerSql =
        """
        SELECT COUNT(*)
        FROM pg_catalog.pg_trigger
        WHERE tgrelid = pg_catalog.to_regclass('dovaryn_core.users')
          AND tgname = 'trg_users_guard_system_migration_identity'
          AND tgfoid = pg_catalog.to_regprocedure(
              'dovaryn_core.protect_system_migration_identity()'
          )
          AND NOT tgisinternal
          AND tgenabled = 'O'
        """;

    try (Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(triggerSql)) {

      assertTrue(resultSet.next());

      assertEquals(
          1,
          resultSet.getInt(1),
          "The system migration identity protection trigger must exist "
              + "and be enabled."
      );
    }
  }

  private static AuditEventSnapshot readAuditEventSnapshot(
      Connection connection,
      String schema,
      long id
  ) throws SQLException {

    String sql =
        """
        SELECT
            id,
            event_type,
            outcome,
            actor_type,
            actor_user_id,
            actor_username,
            entity_type,
            entity_id,
            correlation_id,
            created_at
        FROM %s.audit_events
        WHERE id = ?
        """.formatted(schema);

    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setLong(1, id);

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(
            resultSet.next(),
            () -> "Audit event " + id + " was not found in " + schema + "."
        );

        AuditEventSnapshot snapshot = new AuditEventSnapshot(
            resultSet.getLong("id"),
            resultSet.getString("event_type"),
            resultSet.getString("outcome"),
            resultSet.getString("actor_type"),
            resultSet.getObject("actor_user_id", Long.class),
            resultSet.getString("actor_username"),
            resultSet.getString("entity_type"),
            resultSet.getString("entity_id"),
            resultSet.getObject("correlation_id", UUID.class),
            readAuditEventCreatedAt(resultSet)
        );

        assertFalse(
            resultSet.next(),
            () -> "Multiple audit events found for ID " + id + "."
        );

        return snapshot;
      }
    }
  }

  /**
   * Reads the audit timestamp according to its historical or current SQL type.
   *
   * <p>Before V24, the column is TIMESTAMP WITHOUT TIME ZONE and holds a
   * São Paulo wall-clock value. V24 converts it with
   * AT TIME ZONE 'America/Sao_Paulo' into TIMESTAMP WITH TIME ZONE, which
   * represents an instant. Both are normalized to Instant for comparison.
   *
   * <p>The PostgreSQL type name is used instead of the JDBC type code because
   * the driver may report both types as Types.TIMESTAMP.
   */
  private static Instant readAuditEventCreatedAt(
      ResultSet resultSet
  ) throws SQLException {

    String typeName = resultSet.getMetaData().getColumnTypeName(
        resultSet.findColumn("created_at")
    );

    if ("timestamp".equalsIgnoreCase(typeName)) {
      LocalDateTime legacyTimestamp = resultSet.getObject(
          "created_at",
          LocalDateTime.class
      );

      return legacyTimestamp
          .atZone(LEGACY_TIMESTAMP_ZONE)
          .toInstant();
    }

    if ("timestamptz".equalsIgnoreCase(typeName)) {
      OffsetDateTime timestampWithTimezone = resultSet.getObject(
          "created_at",
          OffsetDateTime.class
      );

      return timestampWithTimezone.toInstant();
    }

    throw new SQLException(
        "Unsupported SQL type for audit_events.created_at: " + typeName
    );
  }

  private record AuditEventSnapshot(
      long id,
      String eventType,
      String outcome,
      String actorType,
      Long actorUserId,
      String actorUsername,
      String entityType,
      String entityId,
      UUID correlationId,
      Instant createdAt
  ) {
  }

  // ---------------------------------------------------------------------
  // Flyway migration phases
  // ---------------------------------------------------------------------

  private static void migrateLegacyBaseline(
      String databaseUrl,
      String ownerPassword
  ) {
    Flyway.configure()
        .dataSource(
            databaseUrl,
            LEGACY_OWNER,
            ownerPassword
        )
        .defaultSchema("public")
        .schemas("public")
        .locations("filesystem:database/migration")
        .callbackLocations("classpath:db/legacy-upgrade-no-callbacks")
        .callbacks(new LegacyUpgradeTimezoneCallback())
        .target(MigrationVersion.fromVersion("19"))
        .skipDefaultCallbacks(true)
        .load()
        .migrate();
  }

  private static final class LegacyUpgradeTimezoneCallback
      implements Callback {

    @Override
    public boolean supports(Event event, Context context) {
      return event == Event.AFTER_CONNECT;
    }

    @Override
    public boolean canHandleInTransaction(Event event, Context context) {
      return true;
    }

    @Override
    public void handle(Event event, Context context) {
      try (Statement statement = context.getConnection().createStatement()) {
        statement.execute("SET TIME ZONE 'America/Sao_Paulo'");
      } catch (SQLException exception) {
        throw new IllegalStateException(
            "Failed to set the PostgreSQL session time zone.",
            exception
        );
      }
    }

    @Override
    public @NonNull String getCallbackName() {
      return "LegacyUpgradeTimezone";
    }
  }

  private static void migrateIntermediateVersions(
      String databaseUrl,
      String migratorPassword
  ) {
    Flyway.configure()
        .dataSource(
            databaseUrl,
            MIGRATOR,
            migratorPassword
        )
        .defaultSchema(CORE_SCHEMA)
        .schemas(CORE_SCHEMA, "public")
        .locations("filesystem:database/migration")
        .callbackLocations("filesystem:database/migration")
        .target(MigrationVersion.fromVersion("34"))
        .skipDefaultCallbacks(false)
        .load()
        .migrate();
  }

  private static void migrateFinalVersion(
      String databaseUrl,
      String migratorPassword
  ) {
    Flyway.configure()
        .dataSource(
            databaseUrl,
            MIGRATOR,
            migratorPassword
        )
        .defaultSchema(CORE_SCHEMA)
        .schemas(CORE_SCHEMA, "public")
        .locations("filesystem:database/migration")
        .callbackLocations(
            "filesystem:database/migration",
            "filesystem:database/callback"
        )
        .target(MigrationVersion.fromVersion("36"))
        .skipDefaultCallbacks(false)
        .load()
        .migrate();
  }

  // ---------------------------------------------------------------------
  // Migration history
  // ---------------------------------------------------------------------

  private static Map<String, Integer> readBaselineChecksums(
      Connection connection,
      String schema
  ) throws SQLException {

    Map<String, Integer> checksums = new HashMap<>();

    String sql =
        """
        SELECT version, checksum
        FROM %s.flyway_schema_history
        WHERE success
          AND type = 'SQL'
          AND version IS NOT NULL
          AND CASE
              WHEN version ~ '^[0-9]+([.][0-9]+)*$'
              THEN split_part(version, '.', 1)::integer BETWEEN 1 AND %d
              ELSE FALSE
          END
        ORDER BY version
        """.formatted(schema, LEGACY_BASELINE);

    try (Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {

      while (resultSet.next()) {
        checksums.put(
            resultSet.getString("version"),
            resultSet.getInt("checksum")
        );
      }
    }

    return checksums;
  }

  private static boolean migrationSucceeded(
      Connection connection,
      int version
  ) throws SQLException {

    String sql =
        """
        SELECT EXISTS (
            SELECT 1
            FROM %s.flyway_schema_history
            WHERE version = ?
              AND type = 'SQL'
              AND success
        )
        """.formatted(CORE_SCHEMA);

    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setString(1, Integer.toString(version));

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(resultSet.next());
        return resultSet.getBoolean(1);
      }
    }
  }

  private static int countSuccessfulMigrations(Connection connection)
      throws SQLException {

    String sql =
        """
        SELECT count(*)
        FROM %s.flyway_schema_history
        WHERE success
          AND type = 'SQL'
          AND version IS NOT NULL
        """.formatted(CORE_SCHEMA);

    try (Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {

      assertTrue(resultSet.next());
      return resultSet.getInt(1);
    }
  }

  // ---------------------------------------------------------------------
  // Object placement and ownership
  // ---------------------------------------------------------------------

  private static void assertApplicationObjectsWereMoved(
      Connection connection
  ) throws SQLException {

    for (String table : TABLES) {
      String target = CORE_SCHEMA + "." + table;

      assertNotNull(
          relationOwnerOrNull(connection, target),
          () -> "Missing table in target schema: " + target
      );

      assertNull(
          relationOwnerOrNull(connection, "public." + table),
          () -> "Legacy table still exists in public: " + table
      );

      assertEquals(
          MIGRATOR,
          relationOwner(connection, target),
          () -> "Unexpected owner for table: " + target
      );
    }

    for (String sequence : SEQUENCES) {
      String target = CORE_SCHEMA + "." + sequence;

      assertNotNull(
          relationOwnerOrNull(connection, target),
          () -> "Missing sequence in target schema: " + target
      );

      assertNull(
          relationOwnerOrNull(connection, "public." + sequence),
          () -> "Legacy sequence still exists in public: " + sequence
      );

      assertEquals(
          MIGRATOR,
          relationOwner(connection, target),
          () -> "Unexpected owner for sequence: " + target
      );
    }

    for (String function : FUNCTIONS) {
      String target = CORE_SCHEMA + "." + function;

      assertEquals(
          MIGRATOR,
          functionOwner(connection, target),
          () -> "Unexpected owner for function: " + target
      );

      assertNull(
          functionOwnerOrNull(connection, "public." + function),
          () -> "Function must not exist in public: " + function
      );
    }
  }

  private static void assertNextEmployeeIdFunctionIsSecured(
      Connection connection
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
        WHERE p.oid = to_regprocedure(
            '%s.next_employee_id()'
        )
        """.formatted(CORE_SCHEMA);

    try (Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {

      assertTrue(
          resultSet.next(),
          "next_employee_id() must exist in " + CORE_SCHEMA + "."
      );

      assertTrue(
          resultSet.getBoolean(1),
          "next_employee_id() must remain SECURITY DEFINER."
      );

      assertTrue(
          resultSet.getBoolean(2),
          "next_employee_id() must keep its pinned search_path."
      );
    }
  }

  private static String relationOwner(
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

  private static String relationOwnerOrNull(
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

  private static String functionOwner(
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

  private static String functionOwnerOrNull(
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

  private static String schemaOwner(
      Connection connection
  ) throws SQLException {

    String sql =
        """
        SELECT pg_get_userbyid(nspowner)
        FROM pg_namespace
        WHERE nspname = ?
        """;

    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setString(1, CORE_SCHEMA);

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(resultSet.next());
        return resultSet.getString(1);
      }
    }
  }

  private static boolean schemaExists(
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

  // ---------------------------------------------------------------------
  // Role and privilege verification
  // ---------------------------------------------------------------------

  private static boolean roleExists(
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

  private static boolean hasSchemaPrivilege(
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

  private static void verifyRuntimeRoleCanAccessApplicationData(
      Connection connection
  ) throws SQLException {

    String sql =
        """
        SELECT count(*)
        FROM %s.accounts
        """.formatted(CORE_SCHEMA);

    try (Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {

      assertTrue(
          resultSet.next(),
          "The runtime role must be able to query application tables."
      );
    }
  }

  private static void verifyRuntimeRoleCannotAccessMigrationMetadata(
      Connection connection
  ) throws SQLException {

    String sql =
        """
        SELECT *
        FROM %s.flyway_schema_history
        LIMIT 0
        """.formatted(CORE_SCHEMA);

    try (Statement statement = connection.createStatement()) {
      SQLException exception = assertThrows(
          SQLException.class,
          () -> statement.executeQuery(sql),
          "The runtime role must not read Flyway metadata."
      );

      assertEquals(
          PERMISSION_DENIED,
          exception.getSQLState()
      );
    }
  }

  // ---------------------------------------------------------------------
  // Administrative scripts
  // ---------------------------------------------------------------------

  private static void executeSqlScript(
      String script,
      DatabaseConnectionInfo database,
      String adminUsername,
      String adminPassword
  ) throws IOException, InterruptedException {

    Path scriptPath = Path.of(script).toAbsolutePath();

    assertTrue(
        Files.isRegularFile(scriptPath),
        () -> "SQL script was not found: " + scriptPath
    );

    String psqlExecutable = System.getenv("PSQL_PATH");

    if (psqlExecutable == null || psqlExecutable.isBlank()) {
      psqlExecutable = "psql";
    }

    List<String> command = new ArrayList<>();

    command.add(psqlExecutable);
    command.add("--no-psqlrc");
    command.add("--set=ON_ERROR_STOP=1");
    command.add("--host=" + database.host());
    command.add("--port=" + database.port());
    command.add("--username=" + adminUsername);
    command.add("--dbname=" + database.database());
    command.add("--file=" + scriptPath);

    Path outputFile = Files.createTempFile("psql-output-", ".log");

    try {
      ProcessBuilder processBuilder = new ProcessBuilder(command);

      processBuilder.redirectErrorStream(true);
      processBuilder.redirectOutput(outputFile.toFile());
      processBuilder.environment().put("PGPASSWORD", adminPassword);

      Process process = processBuilder.start();

      boolean finished = process.waitFor(
          PSQL_TIMEOUT_SECONDS,
          TimeUnit.SECONDS
      );

      if (!finished) {
        process.destroyForcibly();

        boolean terminated = process.waitFor(
            PSQL_TERMINATION_TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        );

        String output = Files.readString(
            outputFile,
            StandardCharsets.UTF_8
        );

        fail(
            "Timed out after " + PSQL_TIMEOUT_SECONDS
                + "s executing " + script
                + ". Process terminated: " + terminated
                + "\nOutput:\n" + output
        );

        return;
      }

      String output = Files.readString(
          outputFile,
          StandardCharsets.UTF_8
      );

      assertEquals(
          0,
          process.exitValue(),
          () -> "Failed to execute " + script + ":\n" + output
      );
    } finally {
      Files.deleteIfExists(outputFile);
    }
  }

  private static DatabaseConnectionInfo databaseConnectionInfo(
      String databaseUrl
  ) {

    Matcher matcher = JDBC_URL_PATTERN.matcher(databaseUrl);

    if (!matcher.matches()) {
      throw new IllegalArgumentException(
          "Unsupported PostgreSQL JDBC URL format for psql execution."
      );
    }

    String host = matcher.group(1);

    // JDBC wraps IPv6 literals in brackets; psql expects them bare.
    if (host.startsWith("[") && host.endsWith("]")) {
      host = host.substring(1, host.length() - 1);
    }

    String port = matcher.group(2) == null
        ? "5432"
        : matcher.group(2);

    String database = matcher.group(3);

    return new DatabaseConnectionInfo(host, port, database);
  }

  private static void assertAllowedHost(String host) {
    String allowedHosts = requiredEnvironmentVariable(
        "LEGACY_UPGRADE_ALLOWED_HOSTS"
    );

    boolean allowed = java.util.Arrays.stream(
            allowedHosts.split(",")
        )
        .map(String::trim)
        .filter(value -> !value.isEmpty())
        .anyMatch(value -> value.equalsIgnoreCase(host));

    assertTrue(
        allowed,
        () -> "Database host is not explicitly allowed: " + host
    );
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

  private record UpgradeCredentials(
      String databaseUrl,
      String adminUsername,
      String adminPassword,
      String ownerPassword,
      String migratorPassword,
      String appPassword
  ) {

    static UpgradeCredentials fromEnvironment(String databaseUrl) {
      return new UpgradeCredentials(
          databaseUrl,
          requiredEnvironmentVariable("LEGACY_UPGRADE_ADMIN_USER"),
          requiredEnvironmentVariable("LEGACY_UPGRADE_ADMIN_PASSWORD"),
          requiredEnvironmentVariable("LEGACY_UPGRADE_OWNER_PASSWORD"),
          requiredEnvironmentVariable("LEGACY_UPGRADE_MIGRATOR_PASSWORD"),
          requiredEnvironmentVariable("LEGACY_UPGRADE_APP_PASSWORD")
      );
    }

    @Override
    public @NonNull String toString() {
      return "UpgradeCredentials[credentials=REDACTED]";
    }
  }

  private record DatabaseConnectionInfo(
      String host,
      String port,
      String database
  ) {
  }
}
