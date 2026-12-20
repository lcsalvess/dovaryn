package com.lcsalvess.dovaryn.unit.exception.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.exception.database.DatabaseConstraint;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.springframework.dao.DataIntegrityViolationException;

class DatabaseConstraintTests {

  private static final String UNKNOWN_CONSTRAINT =
      "uk_unknown_constraint";

  @Nested
  @DisplayName("Constraint declarations")
  class DeclarationTests {

    @ParameterizedTest(name = "{0}")
    @EnumSource(DatabaseConstraint.class)
    @DisplayName("Should follow the uk_ and ck_ naming convention")
    void shouldFollowNamingConvention(DatabaseConstraint constraint) {
      assertTrue(
          constraint.getConstraintName()
              .matches("^(uk|ck)_[a-z0-9_]+$"),
          constraint.getConstraintName()
      );
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(DatabaseConstraint.class)
    @DisplayName("Should be created by some Flyway migration")
    void shouldBeDeclaredInMigrations(
        DatabaseConstraint constraint
    ) throws IOException {
      String migrations = activeDeclarations(readMigrations());

      Pattern declaration = Pattern.compile(
          "(?i)\\b(CONSTRAINT|INDEX)\\s+"
              + "(IF\\s+NOT\\s+EXISTS\\s+)?"
              + Pattern.quote(constraint.getConstraintName())
              + "\\b"
      );

      assertTrue(
          declaration.matcher(migrations).find(),
          "Constraint not created in any migration: "
              + constraint.getConstraintName()
      );
    }

    @Test
    @DisplayName("Should not declare duplicated names")
    void shouldNotDeclareDuplicatedNames() {
      Set<String> names = Arrays.stream(DatabaseConstraint.values())
          .map(DatabaseConstraint::getConstraintName)
          .collect(Collectors.toSet());

      assertEquals(DatabaseConstraint.values().length, names.size());
    }

    @Test
    @DisplayName("Should expose the exact database name")
    void shouldExposeTheExactName() {
      assertEquals(
          "uk_users_username",
          DatabaseConstraint.USER_USERNAME_UNIQUE.getConstraintName()
      );
      assertEquals(
          "uk_users_email",
          DatabaseConstraint.USER_EMAIL_UNIQUE.getConstraintName()
      );
      assertEquals(
          "ck_users_system_migration_inactive",
          DatabaseConstraint.SYSTEM_MIGRATION_USER_INACTIVE
              .getConstraintName()
      );
      assertEquals(
          "ck_users_system_migration_identity",
          DatabaseConstraint.SYSTEM_MIGRATION_IDENTITY
              .getConstraintName()
      );
      assertEquals(
          "ck_users_reserved_system_migration_email",
          DatabaseConstraint.SYSTEM_MIGRATION_EMAIL_RESERVED
              .getConstraintName()
      );
      assertEquals(
          "ck_users_username_not_system",
          DatabaseConstraint.USER_USERNAME_RESERVED
              .getConstraintName()
      );
      assertEquals(
          "uk_clients_cpf",
          DatabaseConstraint.CLIENT_CPF_UNIQUE.getConstraintName()
      );
      assertEquals(
          "uk_clients_email",
          DatabaseConstraint.CLIENT_EMAIL_UNIQUE.getConstraintName()
      );
      assertEquals(
          "uk_accounts_client_type_active",
          DatabaseConstraint.ACCOUNT_CLIENT_TYPE_ACTIVE_UNIQUE
              .getConstraintName()
      );
      assertEquals(
          "ck_accounts_balance_max",
          DatabaseConstraint.ACCOUNT_BALANCE_MAX.getConstraintName()
      );
    }
  }

  @Nested
  @DisplayName("Violation detection")
  class DetectionTests {

    @ParameterizedTest(name = "{0}")
    @EnumSource(DatabaseConstraint.class)
    @DisplayName("Should detect its own violation wrapped by Spring")
    void shouldDetectOwnViolation(DatabaseConstraint constraint) {
      DataIntegrityViolationException exception =
          integrityViolation(constraint.getConstraintName());

      assertTrue(constraint.isViolatedBy(exception));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(DatabaseConstraint.class)
    @DisplayName("Should detect its own PostgreSQL violation wrapped by Spring")
    void shouldDetectPostgresViolationWrappedBySpring(
        DatabaseConstraint constraint
    ) {
      DataIntegrityViolationException exception =
          new DataIntegrityViolationException(
              "could not execute statement",
              postgresViolation(constraint.getConstraintName())
          );

      assertTrue(constraint.isViolatedBy(exception));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(DatabaseConstraint.class)
    @DisplayName("Should not detect the violation of another constraint")
    void shouldNotDetectOtherConstraints(
        DatabaseConstraint constraint
    ) {
      Arrays.stream(DatabaseConstraint.values())
          .filter(other -> other != constraint)
          .forEach(other -> assertFalse(
              constraint.isViolatedBy(
                  integrityViolation(
                      other.getConstraintName()
                  )
              ),
              constraint + " detected " + other
          ));
    }

    @Test
    @DisplayName("Should detect the Hibernate exception passed directly")
    void shouldDetectHibernateExceptionDirectly() {
      ConstraintViolationException exception =
          hibernateViolation(
              DatabaseConstraint.USER_EMAIL_UNIQUE
                  .getConstraintName()
          );

      assertTrue(
          DatabaseConstraint.USER_EMAIL_UNIQUE
              .isViolatedBy(exception)
      );
    }

    @Test
    @DisplayName("Should fall back to PostgreSQL when Hibernate has no constraint name")
    void shouldFallBackToPostgresWhenHibernateConstraintNameIsMissing() {
      String constraintName =
          DatabaseConstraint.USER_EMAIL_UNIQUE.getConstraintName();

      ConstraintViolationException exception =
          new ConstraintViolationException(
              "duplicate key",
              postgresViolation(constraintName),
              null
          );

      assertTrue(
          DatabaseConstraint.USER_EMAIL_UNIQUE
              .isViolatedBy(exception)
      );
    }

    @Test
    @DisplayName("Should not detect a different PostgreSQL constraint")
    void shouldNotDetectAnotherPostgresConstraint() {
      DataIntegrityViolationException exception =
          new DataIntegrityViolationException(
              "could not execute statement",
              postgresViolation(
                  DatabaseConstraint.CLIENT_CPF_UNIQUE
                      .getConstraintName()
              )
          );

      assertFalse(
          DatabaseConstraint.USER_EMAIL_UNIQUE
              .isViolatedBy(exception)
      );
    }

    @Test
    @DisplayName("Should detect the violation deep in the cause chain")
    void shouldDetectViolationDeepInTheCauseChain() {
      RuntimeException exception = new RuntimeException(
          "outer",
          new IllegalStateException(
              "middle",
              integrityViolation(
                  DatabaseConstraint.CLIENT_CPF_UNIQUE
                      .getConstraintName()
              )
          )
      );

      assertTrue(
          DatabaseConstraint.CLIENT_CPF_UNIQUE
              .isViolatedBy(exception)
      );
    }

    @Test
    @DisplayName("Should not detect an unknown constraint name")
    void shouldNotDetectUnknownName() {
      DataIntegrityViolationException exception =
          integrityViolation(UNKNOWN_CONSTRAINT);

      for (DatabaseConstraint constraint : DatabaseConstraint.values()) {
        assertFalse(
            constraint.isViolatedBy(exception),
            constraint.name()
        );
      }
    }

    @Test
    @DisplayName("Should not detect a violation without a constraint name")
    void shouldNotDetectViolationWithoutName() {
      DataIntegrityViolationException exception =
          integrityViolation(null);

      for (DatabaseConstraint constraint : DatabaseConstraint.values()) {
        assertFalse(
            constraint.isViolatedBy(exception),
            constraint.name()
        );
      }
    }

    @Test
    @DisplayName("Should not detect a PostgreSQL violation without a constraint name")
    void shouldNotDetectPostgresViolationWithoutConstraintName() {
      PSQLException exception = postgresViolation(null);

      for (DatabaseConstraint constraint : DatabaseConstraint.values()) {
        assertFalse(
            constraint.isViolatedBy(exception),
            constraint.name()
        );
      }
    }

    @Test
    @DisplayName("Should compare names case-sensitively")
    void shouldBeCaseSensitive() {
      DataIntegrityViolationException exception =
          integrityViolation(
              DatabaseConstraint.USER_USERNAME_UNIQUE
                  .getConstraintName()
                  .toUpperCase(Locale.ROOT)
          );

      assertFalse(
          DatabaseConstraint.USER_USERNAME_UNIQUE
              .isViolatedBy(exception)
      );
    }

    @Test
    @DisplayName("Should not detect a generic SQLException without constraint metadata")
    void shouldNotDetectGenericSqlExceptionWithoutConstraintMetadata() {
      RuntimeException exception = new RuntimeException(
          "outer",
          new SQLException(
              "duplicate key value violates unique constraint"
          )
      );

      for (DatabaseConstraint constraint : DatabaseConstraint.values()) {
        assertFalse(
            constraint.isViolatedBy(exception),
            constraint.name()
        );
      }
    }

    @Test
    @DisplayName("Should not detect when the exception has no cause")
    void shouldNotDetectWithoutCause() {
      for (DatabaseConstraint constraint : DatabaseConstraint.values()) {
        assertFalse(
            constraint.isViolatedBy(
                new DataIntegrityViolationException("boom")
            ),
            constraint.name()
        );
      }
    }

    @Test
    @DisplayName("Should return false for a null throwable")
    void shouldReturnFalseForNullThrowable() {
      for (DatabaseConstraint constraint : DatabaseConstraint.values()) {
        assertFalse(
            constraint.isViolatedBy(null),
            constraint.name()
        );
      }
    }

    @Test
    @DisplayName("Should decide by the first named Hibernate exception")
    void shouldDecideByTheFirstHibernateException() {
      String matching =
          DatabaseConstraint.USER_EMAIL_UNIQUE.getConstraintName();

      String other =
          DatabaseConstraint.CLIENT_EMAIL_UNIQUE.getConstraintName();

      // A constraint name in the outer exception takes precedence.
      SQLException rootWithMatching =
          new SQLException("root", hibernateViolation(matching));

      ConstraintViolationException outerOther =
          new ConstraintViolationException(
              "outer",
              rootWithMatching,
              other
          );

      assertFalse(
          DatabaseConstraint.USER_EMAIL_UNIQUE
              .isViolatedBy(outerOther)
      );

      // The matching outer constraint takes precedence over the inner one.
      SQLException rootWithOther =
          new SQLException("root", hibernateViolation(other));

      ConstraintViolationException outerMatching =
          new ConstraintViolationException(
              "outer",
              rootWithOther,
              matching
          );

      assertTrue(
          DatabaseConstraint.USER_EMAIL_UNIQUE
              .isViolatedBy(outerMatching)
      );
    }
  }

  // ---------- Helpers ----------

  private static DataIntegrityViolationException integrityViolation(
      String constraintName
  ) {
    return new DataIntegrityViolationException(
        "could not execute statement",
        hibernateViolation(constraintName)
    );
  }

  private static ConstraintViolationException hibernateViolation(
      String constraintName
  ) {
    return new ConstraintViolationException(
        "duplicate key value violates unique constraint",
        new SQLException("duplicate key"),
        constraintName
    );
  }

  /**
   * Creates a PostgreSQL exception with SQLState 23505 and an optional
   * constraint name, using the PostgreSQL JDBC driver's error representation.
   */
  private static PSQLException postgresViolation(String constraintName) {
    StringBuilder serverError = new StringBuilder()
        .append('S').append("ERROR").append('\0')
        .append('C').append("23505").append('\0')
        .append('M')
        .append("duplicate key value violates unique constraint")
        .append('\0');

    if (constraintName != null) {
      serverError.append('n')
          .append(constraintName)
          .append('\0');
    }

    // Terminates the PostgreSQL ErrorResponse fields.
    serverError.append('\0');

    return new PSQLException(
        new ServerErrorMessage(serverError.toString())
    );
  }

  private static String readMigrations() throws IOException {
    Path migrationDirectory = Path.of("database", "migration");

    assertTrue(
        Files.isDirectory(migrationDirectory),
        "Flyway migration directory not found: "
            + migrationDirectory.toAbsolutePath()
    );

    List<Path> migrationFiles;

    try (var files = Files.list(migrationDirectory)) {
      migrationFiles = files
          .filter(Files::isRegularFile)
          .filter(path ->
              path.getFileName().toString().endsWith(".sql")
          )
          .sorted()
          .toList();
    }

    assertFalse(
        migrationFiles.isEmpty(),
        "No Flyway migration found in " + migrationDirectory
    );

    StringBuilder migrations = new StringBuilder();

    for (Path migration : migrationFiles) {
      migrations.append(
          Files.readString(migration, StandardCharsets.UTF_8)
      ).append('\n');
    }

    return migrations.toString();
  }

  /**
   * Removes SQL comments and DROP statements, so a name that was only
   * dropped (and never recreated) is not considered declared.
   */
  private static String activeDeclarations(String sql) {
    return sql
        .replaceAll("(?m)--.*$", "")
        .replaceAll(
            "(?i)DROP\\s+(CONSTRAINT|INDEX)\\s+"
                + "(IF\\s+EXISTS\\s+)?[a-z0-9_]+",
            ""
        );
  }
}
