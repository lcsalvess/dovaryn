package com.lcsalvess.dovaryn.unit.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.lcsalvess.dovaryn.bootstrap.AdminBootstrapRunner;
import com.lcsalvess.dovaryn.bootstrap.AdminBootstrapService;
import com.lcsalvess.dovaryn.config.bootstrap.AdminBootstrapProperties;
import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.entity.user.UserType;
import com.lcsalvess.dovaryn.repository.UserRepository;
import com.lcsalvess.dovaryn.service.user.generator.EmployeeIdGenerator;
import com.lcsalvess.dovaryn.support.security.PasswordTestSupport;
import com.lcsalvess.dovaryn.validation.messages.ValidationMessages;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
class AdminBootstrapRunnerTests {

  private static final String PROVIDER =
      "com.lcsalvess.dovaryn.unit.bootstrap.AdminBootstrapRunnerTests#";

  private static final String VALID_ADMINISTRATOR_ROOT_FULL_NAME =
      "  Administrator   Root  ";
  private static final String EXPECTED_ADMINISTRATOR_ROOT_FULL_NAME =
      "Administrator Root";
  private static final String VALID_USERNAME = "Admin.Root";
  private static final String VALID_EMAIL = "Admin@Example.com";
  private static final String VALID_EMPLOYEE_ID = "EMP-000001";
  private static final String ENCODED_PASSWORD = "encoded-password";

  private static final String INVALID_CREDENTIALS_PREFIX =
      "Initial administrator credentials are invalid";

  private static final String INACTIVE_ADMINISTRATORS_ERROR_MESSAGE =
      "Administrator bootstrap cannot proceed because administrator "
          + "accounts exist, but none are active. "
          + "Restore administrator access using the documented "
          + "recovery procedure before restarting the application.";

  private static ValidatorFactory validatorFactory;
  private static Validator validator;

  @Mock
  private UserRepository userRepository;

  @Mock
  private EmployeeIdGenerator employeeIdGenerator;

  @Mock
  private PasswordEncoder passwordEncoder;

  @Mock
  private AdminBootstrapService adminBootstrapService;

  private AdminBootstrapRunner runner;

  @BeforeAll
  static void createValidator() {
    validatorFactory = Validation.buildDefaultValidatorFactory();
    validator = validatorFactory.getValidator();
  }

  @AfterAll
  static void closeValidator() {
    validatorFactory.close();
  }

  @Nested
  @DisplayName("When an active administrator already exists")
  class ActiveAdministratorExistsTests {

    @Test
    @DisplayName("Should skip the bootstrap without touching credentials")
    void shouldSkipWhenActiveAdministratorExists() {
      configure(
          VALID_ADMINISTRATOR_ROOT_FULL_NAME,
          VALID_USERNAME,
          VALID_EMAIL,
          PasswordTestSupport.newValidPassword(),
          true
      );
      when(userRepository.existsByRoleAndActiveTrue(Role.ADMIN)).thenReturn(true);

      runner.run();

      verify(userRepository).existsByRoleAndActiveTrue(Role.ADMIN);
      verifyNoMoreInteractions(userRepository);
      verifyNoInteractions(employeeIdGenerator, passwordEncoder, adminBootstrapService);
    }

    @Test
    @DisplayName("Should skip even when the configured credentials are invalid")
    void shouldSkipWhenActiveAdministratorExistsAndCredentialsAreInvalid() {
      configure("12345", "x".repeat(21), "invalid", "short", true);
      when(userRepository.existsByRoleAndActiveTrue(Role.ADMIN)).thenReturn(true);

      runner.run();

      verify(userRepository).existsByRoleAndActiveTrue(Role.ADMIN);
      verifyNoMoreInteractions(userRepository);
      verifyNoInteractions(employeeIdGenerator, passwordEncoder, adminBootstrapService);
    }
  }

  @Nested
  @DisplayName("When administrator accounts exist but none are active")
  class InactiveAdministratorAccountsExistTests {

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("Should fail startup regardless of whether bootstrap is required")
    void shouldFailWhenAllAdministratorsAreInactive(boolean bootstrapRequired) {
      configure(
          VALID_ADMINISTRATOR_ROOT_FULL_NAME,
          VALID_USERNAME,
          VALID_EMAIL,
          PasswordTestSupport.newValidPassword(),
          bootstrapRequired
      );
      when(userRepository.existsByRoleAndActiveTrue(Role.ADMIN)).thenReturn(false);
      when(userRepository.existsByRole(Role.ADMIN)).thenReturn(true);

      IllegalStateException exception =
          assertThrows(IllegalStateException.class, () -> runner.run());

      assertEquals(INACTIVE_ADMINISTRATORS_ERROR_MESSAGE, exception.getMessage());

      verify(userRepository).existsByRoleAndActiveTrue(Role.ADMIN);
      verify(userRepository).existsByRole(Role.ADMIN);
      verifyNoMoreInteractions(userRepository);
      verifyNoInteractions(employeeIdGenerator, passwordEncoder, adminBootstrapService);
    }
  }

  @Nested
  @DisplayName("When the initial credentials are not configured")
  class CredentialsNotConfiguredTests {

    @ParameterizedTest(name = "{0}")
    @MethodSource(PROVIDER + "missingCredentials")
    @DisplayName("Should skip with a warning when the bootstrap is not required")
    void shouldSkipWhenBootstrapIsNotRequired(
        String scenario,
        String fullName,
        String username,
        String email,
        String password) {

      configure(fullName, username, email, password, false);
      when(userRepository.existsByRoleAndActiveTrue(Role.ADMIN)).thenReturn(false);
      when(userRepository.existsByRole(Role.ADMIN)).thenReturn(false);

      runner.run();

      verify(userRepository).existsByRoleAndActiveTrue(Role.ADMIN);
      verify(userRepository).existsByRole(Role.ADMIN);
      verifyNoMoreInteractions(userRepository);
      verifyNoInteractions(employeeIdGenerator, passwordEncoder, adminBootstrapService);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource(PROVIDER + "missingCredentials")
    @DisplayName("Should fail the startup when the bootstrap is required")
    void shouldFailWhenBootstrapIsRequired(
        String scenario,
        String fullName,
        String username,
        String email,
        String password) {

      configure(fullName, username, email, password, true);
      when(userRepository.existsByRoleAndActiveTrue(Role.ADMIN)).thenReturn(false);
      when(userRepository.existsByRole(Role.ADMIN)).thenReturn(false);

      IllegalStateException exception =
          assertThrows(IllegalStateException.class, () -> runner.run());

      assertTrue(exception.getMessage().contains("ADMIN_FULL_NAME"));
      assertTrue(exception.getMessage().contains("ADMIN_USERNAME"));
      assertTrue(exception.getMessage().contains("ADMIN_EMAIL"));
      assertTrue(exception.getMessage().contains("ADMIN_PASSWORD"));

      verify(userRepository).existsByRoleAndActiveTrue(Role.ADMIN);
      verify(userRepository).existsByRole(Role.ADMIN);
      verifyNoMoreInteractions(userRepository);
      verifyNoInteractions(employeeIdGenerator, passwordEncoder, adminBootstrapService);
    }
  }

  @Nested
  @DisplayName("When the configured credentials are invalid")
  class InvalidCredentialsTests {

    @ParameterizedTest(name = "{0}")
    @MethodSource(PROVIDER + "invalidCredentials")
    @DisplayName("Should fail the startup without generating an employee ID, encoding or saving")
    void shouldFailWhenCredentialsAreInvalid(
        String scenario,
        String fullName,
        String username,
        String email,
        String password,
        String expectedMessage) {

      configure(fullName, username, email, password, false);
      when(userRepository.existsByRoleAndActiveTrue(Role.ADMIN)).thenReturn(false);
      when(userRepository.existsByRole(Role.ADMIN)).thenReturn(false);

      IllegalStateException exception =
          assertThrows(IllegalStateException.class, () -> runner.run());

      assertTrue(exception.getMessage().startsWith(INVALID_CREDENTIALS_PREFIX));
      assertTrue(exception.getMessage().contains(expectedMessage));

      verify(userRepository).existsByRoleAndActiveTrue(Role.ADMIN);
      verify(userRepository).existsByRole(Role.ADMIN);
      verifyNoMoreInteractions(userRepository);
      verifyNoInteractions(employeeIdGenerator, passwordEncoder, adminBootstrapService);
    }

    @Test
    @DisplayName("Should never expose the password in the exception message")
    void shouldNotExposePasswordInTheMessage() {
      String shortPassword = "abc";

      configure(
          VALID_ADMINISTRATOR_ROOT_FULL_NAME,
          VALID_USERNAME,
          VALID_EMAIL,
          shortPassword,
          false
      );
      when(userRepository.existsByRoleAndActiveTrue(Role.ADMIN)).thenReturn(false);
      when(userRepository.existsByRole(Role.ADMIN)).thenReturn(false);

      IllegalStateException exception =
          assertThrows(IllegalStateException.class, () -> runner.run());

      assertFalse(exception.getMessage().contains(shortPassword));

      verify(userRepository).existsByRoleAndActiveTrue(Role.ADMIN);
      verify(userRepository).existsByRole(Role.ADMIN);
      verifyNoMoreInteractions(userRepository);
      verifyNoInteractions(employeeIdGenerator, passwordEncoder, adminBootstrapService);
    }

    @Test
    @DisplayName("Should report every violation at once")
    void shouldReportAllViolations() {
      configure("12345", "x".repeat(21), "invalid", "short", false);
      when(userRepository.existsByRoleAndActiveTrue(Role.ADMIN)).thenReturn(false);
      when(userRepository.existsByRole(Role.ADMIN)).thenReturn(false);

      IllegalStateException exception =
          assertThrows(IllegalStateException.class, () -> runner.run());

      assertTrue(exception.getMessage()
          .contains(ValidationMessages.INVALID_FULL_NAME_NUMERIC));
      assertTrue(exception.getMessage()
          .contains(ValidationMessages.INVALID_USERNAME_LENGTH));
      assertTrue(exception.getMessage().contains(ValidationMessages.INVALID_EMAIL));
      assertTrue(exception.getMessage()
          .contains(ValidationMessages.PASSWORD_TOO_SHORT_OR_LONG));

      verify(userRepository).existsByRoleAndActiveTrue(Role.ADMIN);
      verify(userRepository).existsByRole(Role.ADMIN);
      verifyNoMoreInteractions(userRepository);
      verifyNoInteractions(employeeIdGenerator, passwordEncoder, adminBootstrapService);
    }
  }

  @Nested
  @DisplayName("When the configured credentials are valid")
  class ValidCredentialsTests {

    @Test
    @DisplayName("Should create the administrator with normalized identity and encoded password")
    void shouldCreateAdministrator() {
      final String password = PasswordTestSupport.newValidPassword();

      configure(
          VALID_ADMINISTRATOR_ROOT_FULL_NAME,
          VALID_USERNAME,
          VALID_EMAIL,
          password,
          true
      );
      when(userRepository.existsByRoleAndActiveTrue(Role.ADMIN)).thenReturn(false);
      when(userRepository.existsByRole(Role.ADMIN)).thenReturn(false);
      when(employeeIdGenerator.generate()).thenReturn(VALID_EMPLOYEE_ID);
      when(passwordEncoder.encode(password)).thenReturn(ENCODED_PASSWORD);

      runner.run();

      ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);

      verify(userRepository).existsByRoleAndActiveTrue(Role.ADMIN);
      verify(userRepository).existsByRole(Role.ADMIN);
      verify(employeeIdGenerator).generate();
      verify(passwordEncoder).encode(password);
      verify(adminBootstrapService).create(captor.capture());
      verifyNoMoreInteractions(
          userRepository,
          employeeIdGenerator,
          passwordEncoder,
          adminBootstrapService
      );

      User saved = captor.getValue();

      assertEquals(VALID_EMPLOYEE_ID, saved.getEmployeeId());
      assertEquals(EXPECTED_ADMINISTRATOR_ROOT_FULL_NAME, saved.getFullName());
      assertEquals("admin.root", saved.getUsername());
      assertEquals("admin@example.com", saved.getEmail());
      assertEquals(ENCODED_PASSWORD, saved.getPassword());
      assertEquals(Role.ADMIN, saved.getRole());
      assertEquals(UserType.HUMAN, saved.getUserType());
    }

    @Test
    @DisplayName("Should create the administrator when the bootstrap is not required")
    void shouldCreateAdministratorWhenNotRequired() {
      final String password = PasswordTestSupport.newValidPassword();

      configure(
          VALID_ADMINISTRATOR_ROOT_FULL_NAME,
          VALID_USERNAME,
          VALID_EMAIL,
          password,
          false
      );
      when(userRepository.existsByRoleAndActiveTrue(Role.ADMIN)).thenReturn(false);
      when(userRepository.existsByRole(Role.ADMIN)).thenReturn(false);
      when(employeeIdGenerator.generate()).thenReturn(VALID_EMPLOYEE_ID);
      when(passwordEncoder.encode(password)).thenReturn(ENCODED_PASSWORD);

      runner.run();

      verify(userRepository).existsByRoleAndActiveTrue(Role.ADMIN);
      verify(userRepository).existsByRole(Role.ADMIN);
      verify(employeeIdGenerator).generate();
      verify(passwordEncoder).encode(password);
      verify(adminBootstrapService).create(any(User.class));
      verifyNoMoreInteractions(
          userRepository,
          employeeIdGenerator,
          passwordEncoder,
          adminBootstrapService
      );
    }

    @Test
    @DisplayName("Should accept a password with exactly 64 characters")
    void shouldAcceptPasswordWithExactlyMaxCharacters() {
      final String password = "Aa1!" + "a".repeat(60);

      assertEquals(64, password.length());

      configure(
          VALID_ADMINISTRATOR_ROOT_FULL_NAME,
          VALID_USERNAME,
          VALID_EMAIL,
          password,
          false
      );
      when(userRepository.existsByRoleAndActiveTrue(Role.ADMIN)).thenReturn(false);
      when(userRepository.existsByRole(Role.ADMIN)).thenReturn(false);
      when(employeeIdGenerator.generate()).thenReturn(VALID_EMPLOYEE_ID);
      when(passwordEncoder.encode(password)).thenReturn(ENCODED_PASSWORD);

      runner.run();

      verify(userRepository).existsByRoleAndActiveTrue(Role.ADMIN);
      verify(userRepository).existsByRole(Role.ADMIN);
      verify(employeeIdGenerator).generate();
      verify(passwordEncoder).encode(password);
      verify(adminBootstrapService).create(any(User.class));
      verifyNoMoreInteractions(
          userRepository,
          employeeIdGenerator,
          passwordEncoder,
          adminBootstrapService
      );
    }

    @Test
    @DisplayName("Should accept a username with exactly 20 characters")
    void shouldAcceptUsernameWithExactlyMaxLength() {
      final String username = "a".repeat(20);
      final String password = PasswordTestSupport.newValidPassword();

      configure(
          VALID_ADMINISTRATOR_ROOT_FULL_NAME,
          username,
          VALID_EMAIL,
          password,
          false
      );
      when(userRepository.existsByRoleAndActiveTrue(Role.ADMIN)).thenReturn(false);
      when(userRepository.existsByRole(Role.ADMIN)).thenReturn(false);
      when(employeeIdGenerator.generate()).thenReturn(VALID_EMPLOYEE_ID);
      when(passwordEncoder.encode(password)).thenReturn(ENCODED_PASSWORD);

      runner.run();

      verify(userRepository).existsByRoleAndActiveTrue(Role.ADMIN);
      verify(userRepository).existsByRole(Role.ADMIN);
      verify(employeeIdGenerator).generate();
      verify(passwordEncoder).encode(password);
      verify(adminBootstrapService).create(any(User.class));
      verifyNoMoreInteractions(
          userRepository,
          employeeIdGenerator,
          passwordEncoder,
          adminBootstrapService
      );
    }
  }

  // ---------- providers ----------

  @SuppressWarnings("unused")
  static Stream<Arguments> missingCredentials() {
    return Stream.of(
        Arguments.of("all null", null, null, null, null),
        Arguments.of("all empty", "", "", "", ""),
        Arguments.of(
            "full name blank",
            "   ",
            VALID_USERNAME,
            VALID_EMAIL,
            PasswordTestSupport.newValidPassword()
        ),
        Arguments.of(
            "full name missing",
            null,
            VALID_USERNAME,
            VALID_EMAIL,
            PasswordTestSupport.newValidPassword()
        ),
        Arguments.of(
            "username blank",
            VALID_ADMINISTRATOR_ROOT_FULL_NAME,
            "   ",
            VALID_EMAIL,
            PasswordTestSupport.newValidPassword()
        ),
        Arguments.of(
            "username missing",
            VALID_ADMINISTRATOR_ROOT_FULL_NAME,
            null,
            VALID_EMAIL,
            PasswordTestSupport.newValidPassword()
        ),
        Arguments.of(
            "e-mail blank",
            VALID_ADMINISTRATOR_ROOT_FULL_NAME,
            VALID_USERNAME,
            "   ",
            PasswordTestSupport.newValidPassword()
        ),
        Arguments.of(
            "e-mail missing",
            VALID_ADMINISTRATOR_ROOT_FULL_NAME,
            VALID_USERNAME,
            null,
            PasswordTestSupport.newValidPassword()
        ),
        Arguments.of(
            "password blank",
            VALID_ADMINISTRATOR_ROOT_FULL_NAME,
            VALID_USERNAME,
            VALID_EMAIL,
            "   "
        ),
        Arguments.of(
            "password missing",
            VALID_ADMINISTRATOR_ROOT_FULL_NAME,
            VALID_USERNAME,
            VALID_EMAIL,
            null
        )
    );
  }

  @SuppressWarnings("unused")
  static Stream<Arguments> invalidCredentials() {

    // 64 + 1 + 186 + 4 = 255 characters, exceeding the 254-character limit.
    String longEmail = "a".repeat(64) + "@" + "b".repeat(186) + ".com";

    return Stream.of(
        Arguments.of(
            "full name containing only numbers",
            "12345",
            VALID_USERNAME,
            VALID_EMAIL,
            PasswordTestSupport.newValidPassword(),
            ValidationMessages.INVALID_FULL_NAME_NUMERIC
        ),
        Arguments.of(
            "full name with 151 characters",
            "A".repeat(151),
            VALID_USERNAME,
            VALID_EMAIL,
            PasswordTestSupport.newValidPassword(),
            ValidationMessages.INVALID_FULL_NAME_LENGTH.formatted(150)
        ),
        Arguments.of(
            "username with 21 characters",
            VALID_ADMINISTRATOR_ROOT_FULL_NAME,
            "a".repeat(21),
            VALID_EMAIL,
            PasswordTestSupport.newValidPassword(),
            ValidationMessages.INVALID_USERNAME_LENGTH
        ),
        Arguments.of(
            "username with whitespace",
            VALID_ADMINISTRATOR_ROOT_FULL_NAME,
            "admin root",
            VALID_EMAIL,
            PasswordTestSupport.newValidPassword(),
            ValidationMessages.INVALID_USERNAME_FORMAT
        ),
        Arguments.of(
            "username with accented character",
            VALID_ADMINISTRATOR_ROOT_FULL_NAME,
            "admín",
            VALID_EMAIL,
            PasswordTestSupport.newValidPassword(),
            ValidationMessages.INVALID_USERNAME_FORMAT
        ),
        Arguments.of(
            "username with symbol",
            VALID_ADMINISTRATOR_ROOT_FULL_NAME,
            "admin@root",
            VALID_EMAIL,
            PasswordTestSupport.newValidPassword(),
            ValidationMessages.INVALID_USERNAME_FORMAT
        ),
        Arguments.of(
            "username reserved for the system",
            VALID_ADMINISTRATOR_ROOT_FULL_NAME,
            "SYSTEM",
            VALID_EMAIL,
            PasswordTestSupport.newValidPassword(),
            ValidationMessages.RESERVED_USERNAME
        ),
        Arguments.of(
            "e-mail without at sign",
            VALID_ADMINISTRATOR_ROOT_FULL_NAME,
            VALID_USERNAME,
            "admin.example.com",
            PasswordTestSupport.newValidPassword(),
            ValidationMessages.INVALID_EMAIL
        ),
        Arguments.of(
            "e-mail above 254 characters",
            VALID_ADMINISTRATOR_ROOT_FULL_NAME,
            VALID_USERNAME,
            longEmail,
            PasswordTestSupport.newValidPassword(),
            ValidationMessages.INVALID_EMAIL_LENGTH
        ),
        Arguments.of(
            "password with 7 characters",
            VALID_ADMINISTRATOR_ROOT_FULL_NAME,
            VALID_USERNAME,
            VALID_EMAIL,
            "1234567",
            ValidationMessages.PASSWORD_TOO_SHORT_OR_LONG
        ),
        Arguments.of(
            "password with 73 bytes",
            VALID_ADMINISTRATOR_ROOT_FULL_NAME,
            VALID_USERNAME,
            VALID_EMAIL,
            "a".repeat(73),
            ValidationMessages.PASSWORD_EXCEEDS_MAX_BYTE_LENGTH
        ),
        Arguments.of(
            "password with 74 bytes in 37 multibyte characters",
            VALID_ADMINISTRATOR_ROOT_FULL_NAME,
            VALID_USERNAME,
            VALID_EMAIL,
            "é".repeat(37),
            ValidationMessages.PASSWORD_EXCEEDS_MAX_BYTE_LENGTH
        )
    );
  }

  // ---------- helpers ----------

  private void configure(
      String fullName,
      String username,
      String email,
      String password,
      boolean bootstrapRequired) {

    AdminBootstrapProperties properties = new AdminBootstrapProperties(
        fullName,
        username,
        email,
        password,
        bootstrapRequired
    );

    runner = new AdminBootstrapRunner(
        userRepository,
        employeeIdGenerator,
        passwordEncoder,
        validator,
        properties,
        adminBootstrapService
    );
  }
}
