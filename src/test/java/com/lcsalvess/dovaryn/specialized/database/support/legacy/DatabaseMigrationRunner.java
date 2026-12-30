package com.lcsalvess.dovaryn.specialized.database.support.legacy;

import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.jspecify.annotations.NonNull;

/**
 * Runs the Flyway phases used to reproduce and upgrade a legacy database.
 *
 * <p>Application schemas must be provisioned separately before migrations.
 * Flyway manages only its dedicated metadata schema.
 */
public final class DatabaseMigrationRunner {

  private static final String MIGRATION_LOCATION =
      "filesystem:database/migration";

  private static final String LEGACY_CALLBACK_LOCATION =
      "classpath:db/legacy-upgrade-no-callbacks";

  private static final String FINAL_CALLBACK_LOCATION =
      "filesystem:database/callback";

  private static final String LEGACY_TIME_ZONE =
      "America/Sao_Paulo";

  private DatabaseMigrationRunner() {
  }

  /**
   * Recreates the historical V1-to-target baseline in the public schema.
   * Default Flyway callbacks are disabled so that only the dedicated
   * timezone callback is applied during this legacy phase.
   */
  public static void migrateLegacyBaseline(
      String databaseUrl,
      String legacyOwner,
      String ownerPassword,
      int targetVersion
  ) {
    Flyway.configure()
        .dataSource(
            databaseUrl,
            legacyOwner,
            ownerPassword
        )
        .defaultSchema("public")
        .schemas("public")
        .createSchemas(false)
        .locations(MIGRATION_LOCATION)
        .callbackLocations(LEGACY_CALLBACK_LOCATION)
        .callbacks(new LegacyUpgradeTimezoneCallback())
        .target(MigrationVersion.fromVersion(Integer.toString(targetVersion)))
        .skipDefaultCallbacks(true)
        .load()
        .migrate();
  }

  /**
   * Applies intermediate migrations without the final runtime privilege
   * callback.
   *
   * <p>The application schema must already exist. Flyway manages only
   * its metadata schema.
   */
  public static void migrateIntermediateVersions(
      String databaseUrl,
      String migrator,
      String migratorPassword,
      String flywaySchema,
      int targetVersion
  ) {
    Flyway.configure()
        .dataSource(
            databaseUrl,
            migrator,
            migratorPassword
        )
        .defaultSchema(flywaySchema)
        .schemas(flywaySchema)
        .createSchemas(false)
        .locations(MIGRATION_LOCATION)
        .callbackLocations(MIGRATION_LOCATION)
        .target(MigrationVersion.fromVersion(Integer.toString(targetVersion)))
        .skipDefaultCallbacks(false)
        .load()
        .migrate();
  }

  /**
   * Applies the final migrations and the application runtime privilege
   * callback.
   *
   * <p>The application schema must already exist. Flyway manages only
   * its metadata schema.
   */
  public static void migrateFinalVersion(
      String databaseUrl,
      String migrator,
      String migratorPassword,
      String flywaySchema,
      int targetVersion
  ) {
    Flyway.configure()
        .dataSource(
            databaseUrl,
            migrator,
            migratorPassword
        )
        .defaultSchema(flywaySchema)
        .schemas(flywaySchema)
        .createSchemas(false)
        .locations(MIGRATION_LOCATION)
        .callbackLocations(
            MIGRATION_LOCATION,
            FINAL_CALLBACK_LOCATION
        )
        .target(MigrationVersion.fromVersion(Integer.toString(targetVersion)))
        .skipDefaultCallbacks(false)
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
        statement.execute("SET TIME ZONE '" + LEGACY_TIME_ZONE + "'");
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
}
