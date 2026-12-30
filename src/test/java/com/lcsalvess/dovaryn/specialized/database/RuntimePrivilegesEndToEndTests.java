package com.lcsalvess.dovaryn.specialized.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import com.lcsalvess.dovaryn.dto.request.client.ClientUpdateRequestDto;
import com.lcsalvess.dovaryn.dto.request.security.ChangePasswordRequestDto;
import com.lcsalvess.dovaryn.dto.request.transaction.AccountOperationRequestDto;
import com.lcsalvess.dovaryn.dto.request.transaction.TransferRequestDto;
import com.lcsalvess.dovaryn.entity.account.Account;
import com.lcsalvess.dovaryn.entity.account.AccountStatus;
import com.lcsalvess.dovaryn.entity.account.CheckingAccount;
import com.lcsalvess.dovaryn.entity.account.SavingsAccount;
import com.lcsalvess.dovaryn.entity.address.Address;
import com.lcsalvess.dovaryn.entity.address.State;
import com.lcsalvess.dovaryn.entity.client.Client;
import com.lcsalvess.dovaryn.entity.transaction.Transaction;
import com.lcsalvess.dovaryn.entity.transaction.TransactionType;
import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.repository.AccountRepository;
import com.lcsalvess.dovaryn.repository.AddressRepository;
import com.lcsalvess.dovaryn.repository.ClientRepository;
import com.lcsalvess.dovaryn.repository.TransactionRepository;
import com.lcsalvess.dovaryn.repository.UserRepository;
import com.lcsalvess.dovaryn.service.account.AccountService;
import com.lcsalvess.dovaryn.service.client.ClientService;
import com.lcsalvess.dovaryn.service.security.CurrentUserService;
import com.lcsalvess.dovaryn.service.security.authentication.PasswordChangeService;
import com.lcsalvess.dovaryn.service.transaction.TransactionService;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldService;
import com.lcsalvess.dovaryn.service.user.UserService;
import com.lcsalvess.dovaryn.service.user.generator.EmployeeIdGenerator;
import com.lcsalvess.dovaryn.support.factory.ClientTestFactory;
import com.lcsalvess.dovaryn.support.factory.UserTestFactory;
import com.lcsalvess.dovaryn.support.factory.account.PersistedAccountTestFactory;
import com.lcsalvess.dovaryn.support.security.PasswordTestSupport;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs real application flows with the datasource connected as
 * {@code dovaryn_api} (column-level UPDATE privileges) and Flyway as
 * {@code dovaryn_migrator}, as in production.
 *
 * <p>Other integration tests run as the schema owner, so an UPDATE on a
 * column without a GRANT would only fail in production. Here, any flow
 * that modifies a column outside the policy fails with "permission denied".
 *
 * <p>The {@code privilege-e2e} profile does not exist as a configuration file.
 * It only overrides a possibly inherited {@code SPRING_PROFILES_ACTIVE=test}
 * environment setting and keeps {@code @Profile("!test")} components active.
 *
 * <p>Flyway stores its migration metadata in the dedicated {@code flyway}
 * schema, while application objects reside in {@code core}. V37 renames
 * the former application schema {@code dovaryn_core} to {@code core}.
 *
 * <p>The Flyway {@code afterMigrate} callback finalizes the migration
 * role's application schema privileges through a restricted administrative
 * helper. After V37, {@code dovaryn_migrator} must retain CREATE on
 * {@code core} and USAGE and CREATE on {@code flyway}, but must not have
 * CREATE on {@code public}. The runtime role must not access
 * {@code flyway} or {@code dovaryn_admin}.
 *
 * <p>The runtime role does not have DELETE privileges, so data created here
 * remains in the database. Identifiers are unique per execution. Use a
 * disposable database. This test is skipped when {@code PRIVILEGE_TEST_DB_URL}
 * is not defined; the CI {@code least-privilege} job configures it and
 * provisions the roles through {@code scripts/db/bootstrap-roles.sql}.
 */
@SpringBootTest
@ActiveProfiles("privilege-e2e")
@EnabledIfEnvironmentVariable(
    named = "PRIVILEGE_TEST_DB_URL",
    matches = ".+"
)
@DisplayName("Application flows under the restricted runtime role")
class RuntimePrivilegesEndToEndTests {

  private static final String CORE_SCHEMA = "core";

  private static final String FLYWAY_SCHEMA = "flyway";

  private static final String ADMIN_SCHEMA = "dovaryn_admin";

  private static final BigDecimal INITIAL_SAVINGS_BALANCE =
      new BigDecimal("1000.00");

  private String currentPassword;
  private String newPassword;

  @BeforeEach
  void setUpPasswords() {
    currentPassword = PasswordTestSupport.newValidPassword();
    newPassword = PasswordTestSupport.newValidPassword();
  }

  @DynamicPropertySource
  static void runtimeRoleProperties(DynamicPropertyRegistry registry) {
    registry.add(
        "spring.datasource.url",
        () -> requiredEnv("PRIVILEGE_TEST_DB_URL")
    );
    registry.add(
        "spring.datasource.username",
        () -> requiredEnv("PRIVILEGE_TEST_APP_USER")
    );
    registry.add(
        "spring.datasource.password",
        () -> requiredEnv("PRIVILEGE_TEST_APP_PASSWORD")
    );

    registry.add(
        "spring.datasource.hikari.schema",
        () -> CORE_SCHEMA
    );

    registry.add(
        "spring.flyway.url",
        () -> requiredEnv("PRIVILEGE_TEST_DB_URL")
    );
    registry.add(
        "spring.flyway.default-schema",
        () -> FLYWAY_SCHEMA
    );
    registry.add(
        "spring.flyway.schemas",
        () -> FLYWAY_SCHEMA
    );
    registry.add(
        "spring.flyway.create-schemas",
        () -> "false"
    );
    registry.add(
        "spring.flyway.user",
        () -> requiredEnv("PRIVILEGE_TEST_MIGRATOR_USER")
    );
    registry.add(
        "spring.flyway.password",
        () -> requiredEnv("PRIVILEGE_TEST_MIGRATOR_PASSWORD")
    );
    registry.add(
        "spring.flyway.locations",
        () -> "filesystem:database/migration"
    );

    registry.add(
        "spring.flyway.callback-locations",
        () -> "filesystem:database/migration,filesystem:database/callback"
    );

    registry.add(
        "core.security.jwt.secret",
        () -> requiredEnv("JWT_SECRET")
    );
    registry.add("bootstrap.admin.required", () -> "false");
    registry.add(
        "core.audit.pseudonymization.key",
        () -> requiredEnv("AUDIT_TEST_HMAC_KEY")
    );
  }

  @Autowired
  private TransactionService transactionService;

  @Autowired
  private AccountService accountService;

  @Autowired
  private DailyYieldService dailyYieldService;

  @Autowired
  private PasswordChangeService passwordChangeService;

  @Autowired
  private UserService userService;

  @Autowired
  private ClientService clientService;

  @Autowired
  private PersistedAccountTestFactory accountTestFactory;

  @Autowired
  private EmployeeIdGenerator employeeIdGenerator;

  @Autowired
  private UserRepository userRepository;

  @Autowired
  private ClientRepository clientRepository;

  @Autowired
  private AddressRepository addressRepository;

  @Autowired
  private AccountRepository accountRepository;

  @Autowired
  private TransactionRepository transactionRepository;

  @Autowired
  private PasswordEncoder passwordEncoder;

  @Autowired
  private PlatformTransactionManager transactionManager;

  @Autowired
  private JdbcTemplate jdbcTemplate;

  @Autowired
  private Clock clock;

  @MockitoBean
  private CurrentUserService currentUserService;

  // ---------------------------------------------------------------------
  // Database privilege verification
  // ---------------------------------------------------------------------

  @Test
  @DisplayName("Flyway callback keeps migration privileges finalized after application startup")
  void shouldKeepMigratorCorePrivilegesFinalizedAfterStartup() {
    String migratorUser = requiredEnv("PRIVILEGE_TEST_MIGRATOR_USER");
    String appUser = requiredEnv("PRIVILEGE_TEST_APP_USER");

    final boolean migratorCanCreateCore = hasSchemaPrivilege(
        migratorUser,
        CORE_SCHEMA,
        "CREATE"
    );

    final boolean migratorCanUseFlyway = hasSchemaPrivilege(
        migratorUser,
        FLYWAY_SCHEMA,
        "USAGE"
    );

    final boolean migratorCanCreateFlyway = hasSchemaPrivilege(
        migratorUser,
        FLYWAY_SCHEMA,
        "CREATE"
    );

    final boolean migratorCanCreatePublic = hasSchemaPrivilege(
        migratorUser,
        "public",
        "CREATE"
    );

    final boolean runtimeCanAccessFlywaySchema = hasSchemaPrivilege(
        appUser,
        FLYWAY_SCHEMA,
        "USAGE"
    );

    final boolean runtimeCanCreateFlywaySchema = hasSchemaPrivilege(
        appUser,
        FLYWAY_SCHEMA,
        "CREATE"
    );

    final boolean runtimeCanAccessAdminSchema = hasSchemaPrivilege(
        appUser,
        ADMIN_SCHEMA,
        "USAGE"
    );

    assertTrue(
        migratorCanCreateCore,
        "Migrator must retain CREATE on " + CORE_SCHEMA + "."
    );

    assertTrue(
        migratorCanUseFlyway,
        "Migrator must retain USAGE on " + FLYWAY_SCHEMA + "."
    );

    assertTrue(
        migratorCanCreateFlyway,
        "Migrator must retain CREATE on " + FLYWAY_SCHEMA + "."
    );

    assertFalse(
        migratorCanCreatePublic,
        "Migrator must not retain CREATE on public."
    );

    assertFalse(
        runtimeCanAccessFlywaySchema,
        "Runtime role must not have USAGE on " + FLYWAY_SCHEMA + "."
    );

    assertFalse(
        runtimeCanCreateFlywaySchema,
        "Runtime role must not have CREATE on " + FLYWAY_SCHEMA + "."
    );

    assertFalse(
        runtimeCanAccessAdminSchema,
        "Runtime role must not access " + ADMIN_SCHEMA + "."
    );
  }

  // ---------------------------------------------------------------------
  // Financial operations
  // ---------------------------------------------------------------------

  @Test
  @DisplayName("Deposit, withdrawal and transfer update balances and append to the ledger")
  void shouldRunFinancialOperations() {
    actAs(createUser(Role.EMPLOYEE));

    CheckingAccount source = createCheckingAccount();
    CheckingAccount destination = createCheckingAccount();

    transactionService.deposit(operation(source, "100.00"));
    transactionService.withdraw(operation(source, "30.00"));
    transactionService.transfer(new TransferRequestDto(
        source.getAccountNumber(),
        source.getDigit(),
        destination.getAccountNumber(),
        destination.getDigit(),
        new BigDecimal("20.00")
    ));

    assertBalance("50.00", source);
    assertBalance("20.00", destination);
    assertEquals(3, countTransactions(source));
    assertEquals(1, countTransactions(destination));
  }

  @Test
  @DisplayName("Cancelling an empty account updates only its status")
  void shouldCancelEmptyAccount() {
    actAs(createUser(Role.EMPLOYEE));

    CheckingAccount account = createCheckingAccount();

    accountService.cancel(account.getAccountNumber(), account.getDigit());

    assertEquals(
        AccountStatus.CANCELLED,
        accountRepository.findById(account.getId())
            .orElseThrow()
            .getStatus()
    );
  }

  @Test
  @DisplayName("Daily yield credits a savings account and records the system transaction")
  void shouldApplyDailyYield() {
    User employee = createUser(Role.EMPLOYEE);
    actAs(employee);

    LocalDate today = LocalDate.now(clock);
    LocalDate referenceDate = today.minusDays(1);

    SavingsAccount savings = createSavingsAccount(today.minusDays(2));

    // Ledger entry from before the reference day, so the yield has a balance to apply to.
    transactionRepository.saveAndFlush(
        Transaction.create(
            TransactionType.DEPOSIT,
            INITIAL_SAVINGS_BALANCE,
            clock.instant().minus(3, ChronoUnit.DAYS),
            savings,
            employee,
            savings.getBalance()
        )
    );

    // The startup recovery runs in the background and may process the same
    // date first, so the assertions are on the resulting state.
    dailyYieldService.processDailyYieldForDate(
        savings.getAccountNumber(),
        savings.getDigit(),
        referenceDate
    );

    Integer yields = jdbcTemplate.queryForObject(
        """
        SELECT count(*)
        FROM %s.transactions
        WHERE account_id = ?
          AND transaction_type = 'YIELD'
          AND yield_date = ?
        """.formatted(CORE_SCHEMA),
        Integer.class,
        savings.getId(),
        referenceDate
    );

    assertEquals(
        1,
        Objects.requireNonNull(yields, "Transaction yield count returned NULL.")
    );

    Account reloaded = accountRepository.findById(savings.getId())
        .orElseThrow();

    assertTrue(
        reloaded.getBalance().compareTo(INITIAL_SAVINGS_BALANCE) > 0,
        "The yield should have increased the balance"
    );
  }

  // ---------------------------------------------------------------------
  // Users and authentication
  // ---------------------------------------------------------------------

  @Test
  @DisplayName("Changing the password updates the hash and the token version")
  void shouldChangePassword() {
    User user = createUser(Role.EMPLOYEE);
    actAs(user);

    passwordChangeService.changePassword(
        new ChangePasswordRequestDto(currentPassword, newPassword)
    );

    User reloaded = userRepository.findById(user.getId()).orElseThrow();

    assertEquals(1, reloaded.getTokenVersion());
    assertTrue(passwordEncoder.matches(newPassword, reloaded.getPassword()));
  }

  @Test
  @DisplayName("Deactivating a user updates the active flag and the token version")
  void shouldDeactivateUser() {
    actAs(createUser(Role.ADMIN));

    User target = createUser(Role.EMPLOYEE);

    userService.deactivate(target.getEmployeeId());

    User reloaded = userRepository.findById(target.getId()).orElseThrow();

    assertFalse(reloaded.isActive());
    assertEquals(1, reloaded.getTokenVersion());
  }

  // ---------------------------------------------------------------------
  // Clients and addresses
  // ---------------------------------------------------------------------

  @Test
  @DisplayName("Updating client contact data touches only the granted columns")
  void shouldUpdateClientContactData() {
    actAs(createUser(Role.EMPLOYEE));

    Client client = createClient();
    String newEmail = "e2e-updated-" + shortId() + "@test.com";

    clientService.update(
        client.getId(),
        new ClientUpdateRequestDto(null, newEmail, "11988887777", null)
    );

    Client reloaded = clientRepository.findById(client.getId())
        .orElseThrow();

    assertEquals(newEmail, reloaded.getEmail());
    assertEquals("11988887777", reloaded.getPhoneNumber());
  }

  @Test
  @DisplayName("Updating every mutable address column is allowed")
  void shouldUpdateAddress() {
    Client client = createClient();
    Long addressId = client.getAddress().getId();

    new TransactionTemplate(transactionManager).executeWithoutResult(
        status -> addressRepository.findById(addressId)
            .orElseThrow()
            .updateFrom(
                "Praça Floriano",
                "100",
                "Apto 2",
                "Centro",
                "Rio de Janeiro",
                State.RJ,
                "20031050"
            )
    );

    Address reloaded = addressRepository.findById(addressId).orElseThrow();

    assertEquals("Praça Floriano", reloaded.getStreetName());
    assertEquals("Rio de Janeiro", reloaded.getCity());
    assertEquals(State.RJ, reloaded.getState());
  }

  // ---------------------------------------------------------------------
  // Fixtures
  // ---------------------------------------------------------------------

  private boolean hasSchemaPrivilege(
      String role,
      String schema,
      String privilege
  ) {
    Boolean result = jdbcTemplate.queryForObject(
        """
        SELECT has_schema_privilege(
            CAST(? AS name),
            CAST(? AS name),
            CAST(? AS text)
        )
        """,
        Boolean.class,
        role,
        schema,
        privilege
    );

    return Objects.requireNonNull(
        result,
        "has_schema_privilege returned NULL for role "
            + role
            + ", schema "
            + schema
            + " and privilege "
            + privilege
    );
  }

  private void actAs(User user) {
    when(currentUserService.getCurrentUser()).thenReturn(user);
    when(currentUserService.findCurrentUser())
        .thenReturn(Optional.of(user));
    when(currentUserService.getUsername()).thenReturn(user.getUsername());
  }

  private User createUser(Role role) {
    return userRepository.saveAndFlush(
        UserTestFactory.userBuilder("e2e")
            .withEmployeeId(employeeIdGenerator.generate())
            .withPassword(currentPassword, passwordEncoder)
            .withRole(role)
            .build()
    );
  }

  private Client createClient() {
    String id = shortId();

    Address address = new Address(
        "Avenida Senador Teotônio Vilela",
        "261",
        null,
        "Interlagos",
        "São Paulo",
        State.SP,
        "04801010"
    );

    Client client = ClientTestFactory.clientBuilder("e2e")
        .withName("Client E2E " + id)
        .withPhoneNumber("11999999999")
        .withAddress(address)
        .build();

    return clientRepository.saveAndFlush(client);
  }

  private CheckingAccount createCheckingAccount() {
    return accountTestFactory.createCheckingAccount(createClient());
  }

  private SavingsAccount createSavingsAccount(LocalDate initialYieldDate) {
    return accountTestFactory.createSavingsAccountWithBalance(
        createClient(),
        initialYieldDate,
        INITIAL_SAVINGS_BALANCE
    );
  }

  private AccountOperationRequestDto operation(
      Account account,
      String amount
  ) {
    return new AccountOperationRequestDto(
        account.getAccountNumber(),
        account.getDigit(),
        new BigDecimal(amount)
    );
  }

  private void assertBalance(String expected, Account account) {
    BigDecimal actual = accountRepository.findById(account.getId())
        .orElseThrow()
        .getBalance();

    assertEquals(
        0,
        new BigDecimal(expected).compareTo(actual),
        "Expected balance " + expected + " but was " + actual
    );
  }

  private int countTransactions(Account account) {
    Integer total = jdbcTemplate.queryForObject(
        "SELECT count(*) FROM %s.transactions WHERE account_id = ?"
            .formatted(CORE_SCHEMA),
        Integer.class,
        account.getId()
    );

    return Objects.requireNonNull(
        total,
        "Transaction count returned NULL for account " + account.getId()
    );
  }

  private static String requiredEnv(String name) {
    String value = System.getenv(name);

    if (value == null || value.isBlank()) {
      throw new IllegalStateException(
          "Required environment variable is missing: " + name
      );
    }

    return value;
  }

  private static String shortId() {
    return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
  }
}
