package com.lcsalvess.dovaryn.specialized.database.support.privilege;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.jspecify.annotations.NonNull;

/**
 * Runs Flyway as the migration role, with the runtime privilege callback loaded.
 */
public final class PrivilegeTestMigrationRunner {

  private PrivilegeTestMigrationRunner() {
  }

  /**
   * Applies all pending migrations and the filesystem callbacks.
   */
  public static void migrateWithCallbacks(
      PrivilegeTestCredentials credentials,
      String flywaySchema,
      Callback... callbacks
  ) {
    Flyway.configure()
        .dataSource(
            credentials.databaseUrl(),
            credentials.migratorUsername(),
            credentials.migratorPassword()
        )
        .defaultSchema(flywaySchema)
        .schemas(flywaySchema)
        .createSchemas(false)
        .locations("filesystem:database/migration")
        .callbackLocations(
            "filesystem:database/migration",
            "filesystem:database/callback"
        )
        .callbacks(callbacks)
        .load()
        .migrate();
  }

  /**
   * Fails the migration when its session does not use the business time zone.
   */
  public static Callback timezoneVerificationCallback() {
    return new Callback() {
      @Override
      public boolean supports(Event event, Context context) {
        return event == Event.BEFORE_EACH_MIGRATE;
      }

      @Override
      public boolean canHandleInTransaction(Event event, Context context) {
        return true;
      }

      @Override
      public void handle(Event event, Context context) {
        try (Statement statement = context.getConnection().createStatement();
             ResultSet resultSet = statement.executeQuery(
                 "SELECT current_setting('TimeZone')"
             )) {

          assertTrue(resultSet.next());

          assertEquals(
              "America/Sao_Paulo",
              resultSet.getString(1),
              "Flyway migration connection must use America/Sao_Paulo"
          );

        } catch (SQLException exception) {
          throw new AssertionError(
              "Could not verify Flyway session timezone",
              exception
          );
        }
      }

      @Override
      public @NonNull String getCallbackName() {
        return "TimezoneVerification";
      }
    };
  }
}
