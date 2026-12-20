package com.lcsalvess.dovaryn.integration.infrastructure.database;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.entity.user.UserType;
import com.lcsalvess.dovaryn.repository.UserRepository;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

/**
 * Verifies the database constraints that protect the system migration
 * identity and enforce password requirements according to user type.
 *
 * <p>These tests insert, update, and delete users directly through JDBC,
 * bypassing application-level validation. Each test runs in a transaction
 * that is rolled back, so test identities are not persisted.
 */
@ActiveProfiles("test")
@SpringBootTest
@Transactional
@DisplayName("System migration identity database constraints")
class SystemMigrationIdentityIntegrationTests {

  private static final String CORE_SCHEMA = "dovaryn_core";

  private static final String SYSTEM_MIGRATION_USERNAME =
      "system_migration";

  private static final String PASSWORD_BY_TYPE_CONSTRAINT =
      "ck_users_password_by_type";

  private static final String SYSTEM_MIGRATION_INACTIVE_CONSTRAINT =
      "ck_users_system_migration_inactive";

  private static final String SYSTEM_MIGRATION_IDENTITY_CONSTRAINT =
      "ck_users_system_migration_identity";

  private static final String RESERVED_SYSTEM_MIGRATION_EMAIL_CONSTRAINT =
      "ck_users_reserved_system_migration_email";

  private static final String CHECK_VIOLATION = "23514";

  private static final String TEST_PASSWORD_HASH =
      "test-password-hash";

  @Autowired
  private JdbcTemplate jdbcTemplate;

  @Autowired
  private UserRepository userRepository;

  // ---------------------------------------------------------------------
  // Password requirements by user type
  // ---------------------------------------------------------------------

  @Test
  @DisplayName("Database rejects HUMAN users without a password")
  void shouldRejectHumanUserWithoutPassword() {
    String username = uniqueUsername("human");

    assertConstraintViolation(
        PASSWORD_BY_TYPE_CONSTRAINT,
        () -> insertHumanUser(username, null)
    );
  }

  @Test
  @DisplayName("Database rejects SYSTEM users with a password")
  void shouldRejectSystemUserWithPassword() {
    String username = uniqueUsername("system");

    assertConstraintViolation(
        PASSWORD_BY_TYPE_CONSTRAINT,
        () -> insertSystemUser(username, TEST_PASSWORD_HASH)
    );
  }

  @Test
  @DisplayName("Database accepts HUMAN users with a password")
  void shouldAcceptHumanUserWithPassword() {
    String username = uniqueUsername("human");

    assertDoesNotThrow(
        () -> insertHumanUser(username, TEST_PASSWORD_HASH)
    );
  }

  @Test
  @DisplayName("Database accepts SYSTEM users without a password")
  void shouldAcceptSystemUserWithoutPassword() {
    String username = uniqueUsername("system");

    assertDoesNotThrow(
        () -> insertSystemUser(username, null)
    );
  }

  // ---------------------------------------------------------------------
  // Reserved system migration email
  // ---------------------------------------------------------------------

  @Test
  @DisplayName(
      "Database rejects the reserved system migration email "
          + "regardless of case and surrounding spaces"
  )
  void shouldRejectReservedEmailForAnotherIdentity() {
    String username = uniqueUsername("human");

    assertConstraintViolation(
        RESERVED_SYSTEM_MIGRATION_EMAIL_CONSTRAINT,
        () -> insertHumanUser(
            username,
            TEST_PASSWORD_HASH,
            " System-Migration@Internal.Invalid "
        )
    );
  }

  @Test
  @DisplayName(
      "Database rejects the reserved email preceded by a tab"
  )
  void shouldRejectReservedEmailWithLeadingTab() {
    String username = uniqueUsername("human");

    assertConstraintViolation(
        RESERVED_SYSTEM_MIGRATION_EMAIL_CONSTRAINT,
        () -> insertHumanUser(
            username,
            TEST_PASSWORD_HASH,
            "\tSystem-Migration@Internal.Invalid"
        )
    );
  }

  // ---------------------------------------------------------------------
  // System migration identity protection
  // ---------------------------------------------------------------------

  @Test
  @DisplayName(
      "Database rejects a non-canonical system migration username "
          + "preceded by a tab"
  )
  void shouldRejectNonCanonicalSystemMigrationUsername() {
    assertConstraintViolation(
        SYSTEM_MIGRATION_IDENTITY_CONSTRAINT,
        () -> insertSystemUser("\tsystem_migration", null)
    );
  }

  @Test
  @DisplayName("Database rejects changing the system migration email")
  void shouldRejectChangingSystemMigrationEmail() {
    long userId = systemMigrationUserId();

    assertConstraintViolation(
        SYSTEM_MIGRATION_IDENTITY_CONSTRAINT,
        () -> jdbcTemplate.update(
            """
            UPDATE %s.users
            SET email = ?
            WHERE id = ?
            """.formatted(CORE_SCHEMA),
            "changed-system-migration@example.invalid",
            userId
        )
    );
  }

  @Test
  @DisplayName("Database rejects changing the system migration role")
  void shouldRejectChangingSystemMigrationRole() {
    long userId = systemMigrationUserId();

    assertConstraintViolation(
        SYSTEM_MIGRATION_IDENTITY_CONSTRAINT,
        () -> jdbcTemplate.update(
            """
            UPDATE %s.users
            SET role = 'ADMIN'
            WHERE id = ?
            """.formatted(CORE_SCHEMA),
            userId
        )
    );
  }

  @Test
  @DisplayName(
      "Database rejects renaming the system migration user "
          + "while retaining its reserved email"
  )
  void shouldRejectRenamingSystemMigrationUser() {
    long userId = systemMigrationUserId();

    assertConstraintViolation(
        SYSTEM_MIGRATION_IDENTITY_CONSTRAINT,
        () -> jdbcTemplate.update(
            """
            UPDATE %s.users
            SET username = ?
            WHERE id = ?
            """.formatted(CORE_SCHEMA),
            uniqueUsername("renamed"),
            userId
        )
    );
  }

  @Test
  @DisplayName(
      "Database rejects changing all identity fields in a single update"
  )
  void shouldRejectSimultaneousSystemMigrationIdentityChange() {
    long userId = systemMigrationUserId();

    assertConstraintViolation(
        SYSTEM_MIGRATION_IDENTITY_CONSTRAINT,
        () -> jdbcTemplate.update(
            """
            UPDATE %s.users
            SET username = ?,
                email = ?,
                role = 'ADMIN',
                active = TRUE
            WHERE id = ?
            """.formatted(CORE_SCHEMA),
            uniqueUsername("another"),
            "another-system@internal.invalid",
            userId
        )
    );
  }

  @Test
  @DisplayName("Database rejects changing the system migration user ID")
  void shouldRejectChangingSystemMigrationUserId() {
    long userId = systemMigrationUserId();

    assertConstraintViolation(
        SYSTEM_MIGRATION_IDENTITY_CONSTRAINT,
        () -> jdbcTemplate.update(
            """
            UPDATE %s.users
            SET id = id + 1
            WHERE id = ?
            """.formatted(CORE_SCHEMA),
            userId
        )
    );
  }

  @Test
  @DisplayName("Database rejects changing the system migration full name")
  void shouldRejectChangingSystemMigrationFullName() {
    long userId = systemMigrationUserId();

    assertConstraintViolation(
        SYSTEM_MIGRATION_IDENTITY_CONSTRAINT,
        () -> jdbcTemplate.update(
            """
            UPDATE %s.users
            SET full_name = 'Changed Technical Identity'
            WHERE id = ?
            """.formatted(CORE_SCHEMA),
            userId
        )
    );
  }

  @Test
  @DisplayName("Database rejects deleting the system migration user")
  void shouldRejectDeletingSystemMigrationUser() {
    long userId = systemMigrationUserId();

    assertConstraintViolation(
        SYSTEM_MIGRATION_IDENTITY_CONSTRAINT,
        () -> jdbcTemplate.update(
            """
            DELETE FROM %s.users
            WHERE id = ?
            """.formatted(CORE_SCHEMA),
            userId
        )
    );
  }

  @Test
  @DisplayName("Database rejects changing the system migration user type")
  void shouldRejectChangingSystemMigrationUserType() {
    long userId = systemMigrationUserId();

    assertConstraintViolation(
        SYSTEM_MIGRATION_IDENTITY_CONSTRAINT,
        () -> jdbcTemplate.update(
            """
            UPDATE %s.users
            SET user_type = 'HUMAN'
            WHERE id = ?
            """.formatted(CORE_SCHEMA),
            userId
        )
    );
  }

  @Test
  @DisplayName(
      "Database rejects assigning an employee ID to the system migration user"
  )
  void shouldRejectChangingSystemMigrationEmployeeId() {
    long userId = systemMigrationUserId();

    assertConstraintViolation(
        SYSTEM_MIGRATION_IDENTITY_CONSTRAINT,
        () -> jdbcTemplate.update(
            """
            UPDATE %s.users
            SET employee_id = ?
            WHERE id = ?
            """.formatted(CORE_SCHEMA),
            "EMP-IDENTITY-TEST",
            userId
        )
    );
  }

  @Test
  @DisplayName("Database rejects reactivating the system migration user")
  void shouldRejectReactivatingSystemMigrationUser() {
    long userId = systemMigrationUserId();

    assertConstraintViolation(
        SYSTEM_MIGRATION_INACTIVE_CONSTRAINT,
        () -> jdbcTemplate.update(
            """
            UPDATE %s.users
            SET active = TRUE
            WHERE id = ?
            """.formatted(CORE_SCHEMA),
            userId
        )
    );
  }

  @Test
  @DisplayName("JPA loads the system migration user without a password")
  void shouldLoadSystemMigrationUserWithoutPassword() {
    User user = userRepository.findById(systemMigrationUserId())
        .orElseThrow();

    assertEquals(UserType.SYSTEM, user.getUserType());
    assertEquals(Role.EMPLOYEE, user.getRole());
    assertFalse(user.isActive());
    assertNull(user.getPassword());
  }

  @Test
  @DisplayName("Database rejects setting a password on the system migration user")
  void shouldRejectSettingPasswordOnSystemMigrationUser() {
    long userId = systemMigrationUserId();

    assertConstraintViolation(
        PASSWORD_BY_TYPE_CONSTRAINT,
        () -> jdbcTemplate.update(
            """
            UPDATE %s.users
            SET password = ?
            WHERE id = ?
            """.formatted(CORE_SCHEMA),
            TEST_PASSWORD_HASH,
            userId
        )
    );
  }

  // ---------------------------------------------------------------------
  // Database fixtures
  // ---------------------------------------------------------------------

  private void insertHumanUser(
      String username,
      String password
  ) {
    insertHumanUser(
        username,
        password,
        emailFor(username)
    );
  }

  private void insertHumanUser(
      String username,
      String password,
      String email
  ) {
    jdbcTemplate.update(
        """
        INSERT INTO %s.users (
            employee_id,
            full_name,
            username,
            email,
            password,
            role,
            active,
            created_at,
            updated_at,
            user_type
        )
        VALUES (
            %s.next_employee_id(),
            'Identity Test User',
            ?,
            ?,
            ?,
            'EMPLOYEE',
            TRUE,
            CURRENT_TIMESTAMP,
            CURRENT_TIMESTAMP,
            'HUMAN'
        )
        """.formatted(CORE_SCHEMA, CORE_SCHEMA),
        username,
        email,
        password
    );
  }

  private void insertSystemUser(
      String username,
      String password
  ) {
    jdbcTemplate.update(
        """
        INSERT INTO %s.users (
            employee_id,
            full_name,
            username,
            email,
            password,
            role,
            active,
            created_at,
            updated_at,
            user_type
        )
        VALUES (
            NULL,
            NULL,
            ?,
            ?,
            ?,
            'EMPLOYEE',
            TRUE,
            CURRENT_TIMESTAMP,
            CURRENT_TIMESTAMP,
            'SYSTEM'
        )
        """.formatted(CORE_SCHEMA),
        username,
        emailFor(username),
        password
    );
  }

  private long systemMigrationUserId() {
    Long userId = jdbcTemplate.queryForObject(
        """
        SELECT id
        FROM %s.users
        WHERE LOWER(%s.trim_java(username)) = ?
        """.formatted(CORE_SCHEMA, CORE_SCHEMA),
        Long.class,
        SYSTEM_MIGRATION_USERNAME
    );

    return Objects.requireNonNull(
        userId,
        "The system_migration user must exist before testing its constraints."
    );
  }

  // ---------------------------------------------------------------------
  // Assertion helpers
  // ---------------------------------------------------------------------

  private void assertConstraintViolation(
      String expectedConstraint,
      Runnable operation
  ) {
    DataIntegrityViolationException exception = assertThrows(
        DataIntegrityViolationException.class,
        operation::run,
        "The database must reject the operation through "
            + expectedConstraint
    );

    SQLException sqlException = findSqlException(exception);

    assertNotNull(
        sqlException,
        "The integrity violation must originate from PostgreSQL."
    );

    assertEquals(
        CHECK_VIOLATION,
        sqlException.getSQLState(),
        "The operation must fail with SQLSTATE 23514."
    );

    assertTrue(
        sqlException.getMessage().contains(expectedConstraint),
        () -> "Expected constraint "
            + expectedConstraint
            + " but PostgreSQL reported: "
            + sqlException.getMessage()
    );
  }

  private static SQLException findSqlException(Throwable throwable) {
    Throwable current = throwable;

    while (current != null) {
      if (current instanceof SQLException sqlException) {
        return sqlException;
      }

      current = current.getCause();
    }

    return null;
  }

  // ---------------------------------------------------------------------
  // Unique test identities
  // ---------------------------------------------------------------------

  private static String uniqueUsername(String prefix) {
    String suffix = UUID.randomUUID()
        .toString()
        .replace("-", "")
        .substring(0, 8);

    return prefix + "_" + suffix;
  }

  private static String emailFor(String username) {
    return username + "@identity-test.invalid";
  }
}
