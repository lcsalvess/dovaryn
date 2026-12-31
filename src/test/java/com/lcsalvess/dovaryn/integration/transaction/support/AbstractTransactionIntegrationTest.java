package com.lcsalvess.dovaryn.integration.transaction.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

import com.lcsalvess.dovaryn.entity.account.Account;
import com.lcsalvess.dovaryn.entity.account.CheckingAccount;
import com.lcsalvess.dovaryn.entity.account.SavingsAccount;
import com.lcsalvess.dovaryn.entity.client.Client;
import com.lcsalvess.dovaryn.entity.transaction.TransactionType;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.repository.AccountRepository;
import com.lcsalvess.dovaryn.repository.AddressRepository;
import com.lcsalvess.dovaryn.repository.ClientRepository;
import com.lcsalvess.dovaryn.repository.TransactionRepository;
import com.lcsalvess.dovaryn.repository.UserRepository;
import com.lcsalvess.dovaryn.repository.specification.TransactionSpecifications;
import com.lcsalvess.dovaryn.service.security.CurrentUserService;
import com.lcsalvess.dovaryn.support.cleanup.LedgerTestCleaner;
import com.lcsalvess.dovaryn.support.cleanup.OperationsTestCleaner;
import com.lcsalvess.dovaryn.support.cleanup.UserTestCleaner;
import com.lcsalvess.dovaryn.support.factory.ClientTestFactory;
import com.lcsalvess.dovaryn.support.factory.UserTestFactory;
import com.lcsalvess.dovaryn.support.factory.account.PersistedAccountTestFactory;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@ActiveProfiles("test")
@SpringBootTest
public abstract class AbstractTransactionIntegrationTest {

  protected static final ZoneId SAO_PAULO_ZONE =
      ZoneId.of("America/Sao_Paulo");

  @Autowired
  private LedgerTestCleaner ledgerTestCleaner;

  @Autowired
  private AddressRepository addressRepository;

  @Autowired
  private UserRepository userRepository;

  @Autowired
  private UserTestCleaner userTestCleaner;

  @Autowired
  protected AccountRepository accountRepository;

  @Autowired
  protected ClientRepository clientRepository;

  @Autowired
  protected TransactionRepository transactionRepository;

  @Autowired
  protected PersistedAccountTestFactory accountTestFactory;

  @Autowired
  protected Clock clock;

  @Autowired
  protected OperationsTestCleaner operationsTestCleaner;

  @MockitoBean
  protected CurrentUserService currentUserService;

  protected User testUser;

  @BeforeEach
  protected void setUpTransactionIntegrationTest() {
    beforeTransactionIntegrationCleanup();

    cleanTransactionIntegrationData();

    testUser = userRepository.saveAndFlush(
        UserTestFactory.userBuilder().build()
    );

    when(currentUserService.getCurrentUser()).thenReturn(testUser);
    when(currentUserService.getUsername()).thenReturn(testUser.getUsername());
  }

  /**
   * Allows subclasses to clean domain-specific data before
   * the shared transaction integration cleanup runs.
   */
  protected void beforeTransactionIntegrationCleanup() {
    // No additional cleanup required by default.
  }

  /**
   * Removes shared transaction integration test data.
   * Can also be invoked by subclasses during teardown.
   */
  protected void cleanTransactionIntegrationData() {
    operationsTestCleaner.deleteJobHistory();
    ledgerTestCleaner.deleteAllTransactions();
    accountRepository.deleteAll();
    clientRepository.deleteAll();
    addressRepository.deleteAll();
    userTestCleaner.deleteHumanUsers();
  }

  // ---------------------------------------------------------------------
  // Fixtures
  // ---------------------------------------------------------------------

  protected Client createClient() {
    return clientRepository.saveAndFlush(
        ClientTestFactory.clientBuilder("transaction-client").build()
    );
  }

  protected CheckingAccount createCheckingAccount(String initialBalance) {
    return accountTestFactory.createCheckingAccountWithBalance(
        createClient(),
        new BigDecimal(initialBalance)
    );
  }

  protected SavingsAccount createSavingsAccount(String initialBalance) {
    // Yield dates start yesterday, making the account eligible today.
    return accountTestFactory.createSavingsAccountWithBalance(
        createClient(),
        LocalDate.now(clock).minusDays(1),
        new BigDecimal(initialBalance)
    );
  }

  protected static Instant atSaoPaulo(LocalDate date, int hour, int minute) {
    return date.atTime(hour, minute)
        .atZone(SAO_PAULO_ZONE)
        .toInstant();
  }

  // ---------------------------------------------------------------------
  // Assertions and queries
  // ---------------------------------------------------------------------

  protected void assertBalance(String expected, Account account) {
    BigDecimal actual = accountRepository.findById(account.getId())
        .orElseThrow()
        .getBalance();

    assertEquals(
        0,
        new BigDecimal(expected).compareTo(actual),
        "Expected balance " + expected + " but was " + actual
    );
  }

  protected long countTransactions(Account account, TransactionType type) {
    return transactionRepository.count(
        TransactionSpecifications.byAccountAndFilters(
            account.getId(),
            type,
            null,
            null
        )
    );
  }
}
