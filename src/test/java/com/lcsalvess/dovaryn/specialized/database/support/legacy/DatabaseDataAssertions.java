package com.lcsalvess.dovaryn.specialized.database.support.legacy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import java.util.UUID;

/**
 * Data-fixture creation and preservation assertions for legacy database
 * upgrade tests.
 */
public final class DatabaseDataAssertions {

  private static final ZoneId LEGACY_TIMESTAMP_ZONE =
      ZoneId.of("America/Sao_Paulo");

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

  private DatabaseDataAssertions() {
  }

  /**
   * Inserts a representative audit event using the legacy owner and captures
   * its complete persisted representation before the upgrade.
   */
  public static AuditEventSnapshot insertLegacyAuditEvent(
      String databaseUrl,
      String legacyOwner,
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
        legacyOwner,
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

  /** Verifies that an audit-event row still matches its captured snapshot. */
  public static void assertAuditEventUnchanged(
      Connection connection,
      AuditEventSnapshot expected,
      String schema,
      String assertionMessage
  ) throws SQLException {

    assertEquals(
        expected,
        readAuditEventSnapshot(connection, schema, expected.id()),
        assertionMessage
    );
  }

  /** Verifies that V35 preserved the complete legacy audit-event row. */
  public static void assertLegacyAuditEventWasPreserved(
      Connection connection,
      AuditEventSnapshot legacyAuditEvent,
      String coreSchema
  ) throws SQLException {

    assertAuditEventUnchanged(
        connection,
        legacyAuditEvent,
        coreSchema,
        "The audit event must retain its complete original data after V35."
    );
  }

  /**
   * Verifies the technical system-migration identity and the database
   * constraints and trigger that protect it after V36.
   */
  public static void assertSystemMigrationIdentityWasHardened(
      Connection connection,
      String coreSchema
  ) throws SQLException {

    String quotedSchema = quoteIdentifier(validateSchema(coreSchema));
    String usersTable = quotedSchema + "." + quoteIdentifier("users");
    String trimFunction = quotedSchema + "." + quoteIdentifier("trim_java");

    String userSql =
        """
        SELECT
            username,
            email,
            password,
            user_type,
            role,
            active
        FROM %s
        WHERE LOWER(%s(username)) = 'system_migration'
        """.formatted(usersTable, trimFunction);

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
        WHERE conrelid = pg_catalog.to_regclass(?)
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

    try (PreparedStatement statement = connection.prepareStatement(
        constraintsSql
    )) {
      statement.setString(1, coreSchema + ".users");

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(resultSet.next());

        assertEquals(
            5,
            resultSet.getInt(1),
            "All three new V36 constraints and the updated V11/V15 "
                + "constraints must exist and be validated."
        );
      }
    }

    String triggerSql =
        """
        SELECT COUNT(*)
        FROM pg_catalog.pg_trigger
        WHERE tgrelid = pg_catalog.to_regclass(?)
          AND tgname = 'trg_users_guard_system_migration_identity'
          AND tgfoid = pg_catalog.to_regprocedure(?)
          AND NOT tgisinternal
          AND tgenabled = 'O'
        """;

    try (PreparedStatement statement = connection.prepareStatement(
        triggerSql
    )) {
      statement.setString(1, coreSchema + ".users");
      statement.setString(
          2,
          coreSchema + ".protect_system_migration_identity()"
      );

      try (ResultSet resultSet = statement.executeQuery()) {
        assertTrue(resultSet.next());

        assertEquals(
            1,
            resultSet.getInt(1),
            "The system migration identity protection trigger must exist "
                + "and be enabled."
        );
      }
    }
  }

  private static AuditEventSnapshot readAuditEventSnapshot(
      Connection connection,
      String schema,
      long id
  ) throws SQLException {

    String qualifiedTable = quoteIdentifier(validateSchema(schema))
        + "." + quoteIdentifier("audit_events");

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
        FROM %s
        WHERE id = ?
        """.formatted(qualifiedTable);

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

  private static String validateSchema(String schema) {
    if (schema == null || !schema.matches("[a-z_][a-z0-9_]*")) {
      throw new IllegalArgumentException("Invalid PostgreSQL schema name.");
    }

    return schema;
  }

  private static String quoteIdentifier(String identifier) {
    return "\"" + identifier.replace("\"", "\"\"") + "\"";
  }

  /** Immutable representation of the persisted legacy audit-event row. */
  public record AuditEventSnapshot(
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
}
