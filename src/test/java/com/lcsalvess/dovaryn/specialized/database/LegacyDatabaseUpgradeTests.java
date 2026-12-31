package com.lcsalvess.dovaryn.specialized.database;

import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseDataAssertions.assertAuditEventUnchanged;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseDataAssertions.assertLegacyAuditEventWasPreserved;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseDataAssertions.assertSystemMigrationIdentityWasHardened;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseDataAssertions.insertLegacyAuditEvent;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseMigrationRunner.migrateFinalVersion;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseMigrationRunner.migrateIntermediateVersions;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseMigrationRunner.migrateLegacyBaseline;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseRoleProvisioner.createLegacyRoles;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseRoleProvisioner.setRolePasswords;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseRuntimeAssertions.assertRuntimeRoleCanAccessApplicationData;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseRuntimeAssertions.assertRuntimeRoleCannotAccessMigrationMetadata;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseSchemaAssertions.assertApplicationObjectsWereMoved;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseSchemaAssertions.assertDatabaseIsEmpty;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseSchemaAssertions.assertNextEmployeeIdFunctionIsSecured;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseSchemaAssertions.assertRolesAreAvailable;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseSchemaAssertions.hasSchemaPrivilege;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseSchemaAssertions.relationOwner;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseSchemaAssertions.relationOwnerOrNull;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseSchemaAssertions.roleExists;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseSchemaAssertions.schemaOwner;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseScriptExecutor.executeSqlScript;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.FlywayHistoryAssertions.assertAllMigrationsSuccessful;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.FlywayHistoryAssertions.assertBaselinePreserved;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.FlywayHistoryAssertions.assertHistoryLocation;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.FlywayHistoryAssertions.assertUnchanged;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.FlywayHistoryAssertions.capture;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.FlywayHistoryAssertions.captureBaseline;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.FlywayHistoryAssertions.migrationSucceeded;
import static com.lcsalvess.dovaryn.specialized.database.support.legacy.FlywayHistoryAssertions.simulateLegacyMetadataLocation;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseDataAssertions.AuditEventSnapshot;
import com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseScriptExecutor.DatabaseConnectionInfo;
import com.lcsalvess.dovaryn.specialized.database.support.legacy.DatabaseTestEnvironment;
import com.lcsalvess.dovaryn.specialized.database.support.legacy.FlywayHistoryAssertions.MigrationHistorySnapshot;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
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

  private static final String LEGACY_CORE_SCHEMA = "dovaryn_core";

  private static final String CORE_SCHEMA = "core";

  private static final String FLYWAY_SCHEMA = "flyway";

  private static final String ADMIN_SCHEMA = "dovaryn_admin";

  private static final String LEGACY_OWNER = "banking_legacy_owner";

  private static final String LEGACY_MIGRATOR = "banking_migrator";

  private static final String LEGACY_APP = "banking_app";

  private static final String MIGRATOR = "dovaryn_migrator";

  private static final String APP = "dovaryn_api";

  private static final int LEGACY_BASELINE = 19;

  private static final int APPLICATION_SCHEMA_MOVE_VERSION = 35;

  private static final int SYSTEM_MIGRATION_IDENTITY_VERSION = 36;

  private static final int CORE_SCHEMA_RENAME_VERSION = 37;

  private static final int FINAL_VERSION = 39;

  private static final String AUDIT_SCHEMA = "audit";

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

  private static final List<String> AUDIT_TABLES = List.of(
      "audit_events",
      "audit_event_query_snapshots",
      "audit_event_query_snapshot_items"
  );

  private static final List<String> AUDIT_SEQUENCES = List.of("audit_events_id_seq");

  private static final List<String> AUDIT_FUNCTIONS =
      List.of("audit_events_reject_change()");

  @Test
  @DisplayName(
      "Preserves legacy data and migration history while moving metadata to flyway"
  )
  void shouldUpgradeLegacyDatabaseWithoutLosingMigrationHistory()
      throws Exception {

    // Validate the target before loading any additional credentials.
    DatabaseTestEnvironment.TargetDatabase targetDatabase =
        DatabaseTestEnvironment.loadTargetDatabase();

    String databaseUrl = targetDatabase.databaseUrl();
    DatabaseConnectionInfo database = targetDatabase.connectionInfo();

    assertEquals(
        DATABASE_NAME,
        database.database(),
        "Use a dedicated disposable database for this test."
    );

    DatabaseTestEnvironment.Credentials credentials =
        DatabaseTestEnvironment.loadCredentials();

    try (Connection admin = DriverManager.getConnection(
        databaseUrl,
        credentials.adminUsername(),
        credentials.adminPassword()
    )) {
      try (Statement statement = admin.createStatement()) {
        statement.execute("SET standard_conforming_strings = on");
      }

      // Both application schema names must be absent before provisioning.
      assertNull(
          schemaNameOrNull(admin, LEGACY_CORE_SCHEMA),
          "The legacy application schema must not already exist."
      );

      assertNull(
          schemaNameOrNull(admin, CORE_SCHEMA),
          "The target application schema must not already exist."
      );

      assertNull(
          schemaNameOrNull(admin, AUDIT_SCHEMA),
          "The audit schema must not already exist."
      );

      assertNull(
          schemaNameOrNull(admin, "operations"),
          "The operations schema must not already exist."
      );

      assertDatabaseIsEmpty(
          admin,
          LEGACY_CORE_SCHEMA,
          FLYWAY_SCHEMA,
          ADMIN_SCHEMA,
          TABLES,
          SEQUENCES,
          FUNCTIONS
      );

      assertRolesAreAvailable(admin, ROLES);

      createLegacyRoles(
          admin,
          DATABASE_NAME,
          LEGACY_OWNER,
          LEGACY_MIGRATOR,
          LEGACY_APP,
          credentials.ownerPassword()
      );

      // -----------------------------------------------------------
      // Phase 1: reproduce the legacy database.
      // -----------------------------------------------------------

      migrateLegacyBaseline(
          databaseUrl,
          LEGACY_OWNER,
          credentials.ownerPassword(),
          LEGACY_BASELINE
      );

      Map<String, Integer> legacyChecksums;
      try (Connection legacyOwner = DriverManager.getConnection(
          databaseUrl,
          LEGACY_OWNER,
          credentials.ownerPassword()
      )) {
        legacyChecksums = captureBaseline(
            legacyOwner,
            "public"
        );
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
          databaseUrl,
          LEGACY_OWNER,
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
          MIGRATOR,
          credentials.migratorPassword(),
          APP,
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

      assertHistoryLocation(admin, FLYWAY_SCHEMA);

      assertEquals(
          MIGRATOR,
          relationOwner(admin, FLYWAY_SCHEMA + ".flyway_schema_history"),
          "Flyway history must be owned by the migrator in flyway."
      );

      assertTrue(
          migrationSucceeded(admin, LEGACY_BASELINE),
          "V19 must remain successful after the history table is moved."
      );

      assertFalse(
          migrationSucceeded(admin, APPLICATION_SCHEMA_MOVE_VERSION),
          "V35 must not be applied during database preparation."
      );

      assertFalse(
          migrationSucceeded(admin, SYSTEM_MIGRATION_IDENTITY_VERSION),
          "V36 must not be applied during database preparation."
      );

      assertFalse(
          migrationSucceeded(admin, CORE_SCHEMA_RENAME_VERSION),
          "V37 must not be applied during database preparation."
      );

      // -----------------------------------------------------------
      // Phase 3: apply V20-V34 without the final privilege callback.
      // -----------------------------------------------------------

      migrateIntermediateVersions(
          databaseUrl,
          MIGRATOR,
          credentials.migratorPassword(),
          FLYWAY_SCHEMA,
          34
      );

      assertTrue(
          migrationSucceeded(admin, 34),
          "V34 must be applied before V35."
      );

      assertFalse(
          migrationSucceeded(admin, APPLICATION_SCHEMA_MOVE_VERSION),
          "V35 must remain pending until the final migration phase."
      );

      assertFalse(
          migrationSucceeded(admin, SYSTEM_MIGRATION_IDENTITY_VERSION),
          "V36 must remain pending until the final migration phase."
      );

      assertFalse(
          migrationSucceeded(admin, CORE_SCHEMA_RENAME_VERSION),
          "V37 must remain pending until the final migration phase."
      );

      assertEquals(
          MIGRATOR,
          relationOwner(admin, "public.accounts"),
          "The application tables must still be in public before V35."
      );

      assertNull(
          relationOwnerOrNull(admin, LEGACY_CORE_SCHEMA + ".accounts"),
          "V35 must be responsible for moving application tables."
      );

      assertNull(
          relationOwnerOrNull(admin, CORE_SCHEMA + ".accounts"),
          "The final application schema must not exist before V37."
      );

      // The audit row must also remain in the legacy schema until V35.
      assertAuditEventUnchanged(
          admin,
          legacyAuditEvent,
          "public",
          "Legacy audit data must retain the same values before V35."
      );

      // -----------------------------------------------------------
      // Phase 4: apply V35 and V36, stopping before the schema rename.
      // -----------------------------------------------------------

      migrateIntermediateVersions(
          databaseUrl,
          MIGRATOR,
          credentials.migratorPassword(),
          FLYWAY_SCHEMA,
          SYSTEM_MIGRATION_IDENTITY_VERSION
      );

      assertFalse(
          migrationSucceeded(admin, CORE_SCHEMA_RENAME_VERSION),
          "V37 must remain pending before the history relocation."
      );

      // -----------------------------------------------------------
      // Phase 5: relocate metadata from a legacy dovaryn_core database.
      // -----------------------------------------------------------

      final List<MigrationHistorySnapshot> expectedHistory =
          capture(admin, FLYWAY_SCHEMA);

      // Reproduce a database at V36 that keeps its Flyway history in the
      // application schema and has no dedicated metadata schema yet.
      simulateLegacyMetadataLocation(
          admin,
          FLYWAY_SCHEMA,
          LEGACY_CORE_SCHEMA
      );

      try (Statement statement = admin.createStatement()) {
        statement.execute("DROP SCHEMA " + FLYWAY_SCHEMA);
      }

      assertHistoryLocation(admin, LEGACY_CORE_SCHEMA);

      // Follow the documented sequence: bootstrap first, then relocate.
      executeSqlScript(
          "scripts/db/bootstrap-roles.sql",
          database,
          credentials.adminUsername(),
          credentials.adminPassword()
      );

      // The second relocation verifies that rerunning the script is safe.
      for (int run = 1; run <= 2; run++) {
        executeSqlScript(
            "scripts/db/move-flyway-history-to-metadata-schema.sql",
            database,
            credentials.adminUsername(),
            credentials.adminPassword()
        );

        assertHistoryLocation(admin, FLYWAY_SCHEMA);

        assertUnchanged(
            admin,
            expectedHistory,
            FLYWAY_SCHEMA
        );
      }

      assertEquals(
          MIGRATOR,
          relationOwner(admin, FLYWAY_SCHEMA + ".flyway_schema_history"),
          "The relocated history table must remain owned by the migrator."
      );

      // -----------------------------------------------------------
      // Phase 6: apply V37 to V39, including the final afterMigrate callback.
      // -----------------------------------------------------------

      migrateFinalVersion(
          databaseUrl,
          MIGRATOR,
          credentials.migratorPassword(),
          FLYWAY_SCHEMA,
          FINAL_VERSION
      );

      assertTrue(
          migrationSucceeded(admin, APPLICATION_SCHEMA_MOVE_VERSION),
          "V35 must be successfully recorded."
      );

      assertTrue(
          migrationSucceeded(admin, SYSTEM_MIGRATION_IDENTITY_VERSION),
          "V36 must be successfully recorded."
      );

      assertTrue(
          migrationSucceeded(admin, CORE_SCHEMA_RENAME_VERSION),
          "V37 must be successfully recorded."
      );

      assertTrue(
          migrationSucceeded(admin, FINAL_VERSION),
          "V39 must be successfully recorded."
      );

      assertNull(
          schemaNameOrNull(admin, LEGACY_CORE_SCHEMA),
          "V37 must rename dovaryn_core to core."
      );

      // -----------------------------------------------------------
      // Phase 7: verify history, data and object placement.
      // -----------------------------------------------------------

      assertBaselinePreserved(
          admin,
          legacyChecksums,
          FLYWAY_SCHEMA
      );

      assertAllMigrationsSuccessful(
          admin,
          FINAL_VERSION
      );

      assertHistoryLocation(admin, FLYWAY_SCHEMA);

      assertEquals(
          MIGRATOR,
          relationOwner(admin, FLYWAY_SCHEMA + ".flyway_schema_history"),
          "Flyway history must exist in flyway and be owned by the migrator."
      );

      assertApplicationObjectsWereMoved(
          admin,
          CORE_SCHEMA,
          MIGRATOR,
          without(TABLES, AUDIT_TABLES),
          without(SEQUENCES, AUDIT_SEQUENCES),
          without(FUNCTIONS, AUDIT_FUNCTIONS)
      );

      assertApplicationObjectsWereMoved(
          admin,
          AUDIT_SCHEMA,
          MIGRATOR,
          AUDIT_TABLES,
          AUDIT_SEQUENCES,
          AUDIT_FUNCTIONS
      );

      assertLegacyAuditEventWasPreserved(
          admin,
          legacyAuditEvent,
          AUDIT_SCHEMA
      );

      assertSystemMigrationIdentityWasHardened(admin, CORE_SCHEMA);

      // -----------------------------------------------------------
      // Phase 8: verify final ownership and privileges.
      // -----------------------------------------------------------

      assertEquals(
          MIGRATOR,
          schemaOwner(admin, CORE_SCHEMA),
          "The application schema must be owned by the migrator."
      );

      assertEquals(
          MIGRATOR,
          schemaOwner(admin, FLYWAY_SCHEMA),
          "The Flyway metadata schema must be owned by the migrator."
      );

      assertTrue(
          hasSchemaPrivilege(admin, MIGRATOR, CORE_SCHEMA, "CREATE"),
          "The migrator must retain CREATE on core."
      );

      assertTrue(
          hasSchemaPrivilege(admin, MIGRATOR, FLYWAY_SCHEMA, "USAGE"),
          "The migrator must retain USAGE on flyway."
      );

      assertTrue(
          hasSchemaPrivilege(admin, MIGRATOR, FLYWAY_SCHEMA, "CREATE"),
          "The migrator must retain CREATE on flyway."
      );

      assertFalse(
          hasSchemaPrivilege(admin, MIGRATOR, "public", "CREATE"),
          "The migrator must no longer have CREATE on public."
      );

      assertTrue(
          hasSchemaPrivilege(admin, APP, CORE_SCHEMA, "USAGE"),
          "The runtime role must have USAGE on core."
      );

      assertFalse(
          hasSchemaPrivilege(admin, APP, CORE_SCHEMA, "CREATE"),
          "The runtime role must not create objects in core."
      );

      assertFalse(
          hasSchemaPrivilege(admin, APP, FLYWAY_SCHEMA, "USAGE"),
          "The runtime role must not have USAGE on flyway."
      );

      assertFalse(
          hasSchemaPrivilege(admin, APP, FLYWAY_SCHEMA, "CREATE"),
          "The runtime role must not have CREATE on flyway."
      );

      assertFalse(
          hasSchemaPrivilege(admin, APP, "public", "CREATE"),
          "The runtime role must not create objects in public."
      );

      assertFalse(
          hasSchemaPrivilege(admin, APP, ADMIN_SCHEMA, "USAGE"),
          "The runtime role must not access the administrative schema."
      );

      assertNextEmployeeIdFunctionIsSecured(admin, CORE_SCHEMA);

      // -----------------------------------------------------------
      // Phase 9: verify actual runtime database access.
      // -----------------------------------------------------------

      try (Connection app = DriverManager.getConnection(
          databaseUrl,
          APP,
          credentials.appPassword()
      )) {
        assertRuntimeRoleCanAccessApplicationData(app);
        assertRuntimeRoleCannotAccessMigrationMetadata(app);
      }

      // -----------------------------------------------------------
      // Phase 10: reject Flyway history stored in core.
      // -----------------------------------------------------------

      final List<MigrationHistorySnapshot> finalHistory =
          capture(admin, FLYWAY_SCHEMA);

      simulateLegacyMetadataLocation(
          admin,
          FLYWAY_SCHEMA,
          CORE_SCHEMA
      );

      AssertionError failure = assertThrows(
          AssertionError.class,
          () -> executeSqlScript(
              "scripts/db/move-flyway-history-to-metadata-schema.sql",
              database,
              credentials.adminUsername(),
              credentials.adminPassword()
          )
      );

      assertTrue(
          failure.getMessage().contains("Unsupported Flyway history location"),
          "The relocation must fail because of the history location."
      );

      // The rejected run must leave the history untouched.
      assertHistoryLocation(admin, CORE_SCHEMA);
      assertUnchanged(admin, finalHistory, CORE_SCHEMA);
    }
  }

  private static List<String> without(List<String> all, List<String> excluded) {
    return all.stream()
        .filter(name -> !excluded.contains(name))
        .toList();
  }

  private static String schemaNameOrNull(
      Connection connection,
      String schema
  ) throws Exception {
    try (PreparedStatement statement = connection.prepareStatement(
        "SELECT to_regnamespace(?)::text"
    )) {
      statement.setString(1, schema);

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(resultSet.next());
        return resultSet.getString(1);
      }
    }
  }
}
