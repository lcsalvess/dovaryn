package com.lcsalvess.dovaryn.unit.service.transaction.yield;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.lcsalvess.dovaryn.entity.account.Account;
import com.lcsalvess.dovaryn.entity.account.AccountStatus;
import com.lcsalvess.dovaryn.entity.account.CheckingAccount;
import com.lcsalvess.dovaryn.entity.account.SavingsAccount;
import com.lcsalvess.dovaryn.entity.transaction.Transaction;
import com.lcsalvess.dovaryn.entity.transaction.TransactionType;
import com.lcsalvess.dovaryn.event.transaction.TransactionOperationEvent;
import com.lcsalvess.dovaryn.exception.account.AccountIsNotActiveException;
import com.lcsalvess.dovaryn.exception.account.AccountIsNotSavingsException;
import com.lcsalvess.dovaryn.exception.messages.ApiErrorMessages;
import com.lcsalvess.dovaryn.repository.TransactionRepository;
import com.lcsalvess.dovaryn.service.account.AccountService;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldProcessingResult;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldService;
import com.lcsalvess.dovaryn.support.factory.account.AccountTestFactory;
import com.lcsalvess.dovaryn.util.actor.ActorIds;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class YieldServiceTests {

  private static final String ACCOUNT_NUMBER = "00001";
  private static final String ACCOUNT_DIGIT = "9";
  private static final Long ACCOUNT_ID = 1L;
  private static final String SAVINGS_NUMBER = "00002";
  private static final String SAVINGS_DIGIT = "7";
  private static final Long SAVINGS_ID = 2L;

  private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
  private static final LocalDateTime NOW = LocalDateTime.of(2026, 1, 15, 23, 30);
  private static final LocalDate TODAY = NOW.toLocalDate();
  private static final Clock CLOCK = Clock.fixed(NOW.atZone(ZONE).toInstant(), ZONE);
  private static final Instant DAY_START = TODAY.atStartOfDay(ZONE).toInstant();

  @Mock
  private TransactionRepository transactionRepository;

  @Mock
  private AccountService accountService;

  @Mock
  private ApplicationEventPublisher eventPublisher;

  private DailyYieldService dailyYieldService;

  @BeforeEach
  void setUp() {
    dailyYieldService = new DailyYieldService(
        transactionRepository,
        accountService,
        eventPublisher,
        CLOCK
    );
  }

  @Nested
  @DisplayName("processDailyYieldForDate(...)")
  class ProcessDailyYieldForDate {

    @Test
    @DisplayName("Should apply yield and advance processing date")
    void shouldApplyYieldAndAdvanceProcessingDate() {
      SavingsAccount account = eligibleSavingsAccount("1000.00");

      stubAccountOperationLookup(account);

      when(transactionRepository.existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      )).thenReturn(false);

      when(transactionRepository.calculateBalanceAtStartOfDay(
          SAVINGS_ID,
          TODAY,
          DAY_START
      )).thenReturn(new BigDecimal("1000.00"));

      stubSaveReturningArgument();

      DailyYieldProcessingResult result =
          dailyYieldService.processDailyYieldForDate(
              SAVINGS_NUMBER,
              SAVINGS_DIGIT,
              TODAY
          );

      assertEquals(DailyYieldProcessingResult.APPLIED, result);
      assertBalance("1000.17", account);
      assertEquals(TODAY, account.getLastYieldDate());
      assertEquals(TODAY, account.getLastYieldProcessedDate());

      verifyAccountOperationLookup(account);
      verify(transactionRepository).existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      );
      verify(transactionRepository).findBalanceAtStartOfDayFromSnapshot(
          SAVINGS_ID,
          TODAY,
          DAY_START
      );
      verify(transactionRepository).calculateBalanceAtStartOfDay(
          SAVINGS_ID,
          TODAY,
          DAY_START
      );
      verifyYieldSavedAndPublished("0.17");

      verifyNoMoreInteractionsOnMocks();
    }

    @Test
    @DisplayName("Should apply yield when the calculated amount is one cent")
    void shouldApplyYieldWhenCalculatedAmountIsOneCent() {
      SavingsAccount account = eligibleSavingsAccount("40.00");

      stubAccountOperationLookup(account);

      when(transactionRepository.existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      )).thenReturn(false);

      when(transactionRepository.calculateBalanceAtStartOfDay(
          SAVINGS_ID,
          TODAY,
          DAY_START
      )).thenReturn(new BigDecimal("40.00"));

      stubSaveReturningArgument();

      DailyYieldProcessingResult result =
          dailyYieldService.processDailyYieldForDate(
              SAVINGS_NUMBER,
              SAVINGS_DIGIT,
              TODAY
          );

      assertEquals(DailyYieldProcessingResult.APPLIED, result);
      assertBalance("40.01", account);
      assertEquals(TODAY, account.getLastYieldDate());
      assertEquals(TODAY, account.getLastYieldProcessedDate());

      verifyAccountOperationLookup(account);
      verify(transactionRepository).existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      );
      verify(transactionRepository).findBalanceAtStartOfDayFromSnapshot(
          SAVINGS_ID,
          TODAY,
          DAY_START
      );
      verify(transactionRepository).calculateBalanceAtStartOfDay(
          SAVINGS_ID,
          TODAY,
          DAY_START
      );
      verifyYieldSavedAndPublished("0.01");

      verifyNoMoreInteractionsOnMocks();
    }

    @Test
    @DisplayName("Should reject an account that is not a savings account")
    void shouldRejectAccountThatIsNotSavings() {
      CheckingAccount account = account();

      stubAccountOperationLookup(account);

      assertThrowsWithMessage(
          AccountIsNotSavingsException.class,
          ApiErrorMessages.ACCOUNT_NOT_SAVINGS,
          () -> dailyYieldService.processDailyYieldForDate(
              ACCOUNT_NUMBER,
              ACCOUNT_DIGIT,
              TODAY
          )
      );

      verifyAccountOperationLookup(account);
      verifyNoMoreInteractionsOnMocks();
    }

    @Test
    @DisplayName("Should reject an inactive savings account")
    void shouldRejectInactiveSavingsAccount() {
      SavingsAccount account = eligibleSavingsAccount("1000.00");
      ReflectionTestUtils.setField(account, "status", AccountStatus.CANCELLED);

      stubAccountOperationLookup(account);

      assertThrowsWithMessage(
          AccountIsNotActiveException.class,
          ApiErrorMessages.ACCOUNT_NOT_ACTIVE,
          () -> dailyYieldService.processDailyYieldForDate(
              SAVINGS_NUMBER,
              SAVINGS_DIGIT,
              TODAY
          )
      );

      assertBalance("1000.00", account);
      assertEquals(TODAY.minusDays(1), account.getLastYieldDate());

      verifyAccountOperationLookup(account);
      verifyNoMoreInteractionsOnMocks();
    }

    @Test
    @DisplayName("Should return already processed when yield already exists")
    void shouldReturnAlreadyProcessedWhenYieldAlreadyExists() {
      SavingsAccount account = eligibleSavingsAccount("1000.00");

      stubAccountOperationLookup(account);

      when(transactionRepository.existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      )).thenReturn(true);

      DailyYieldProcessingResult result =
          dailyYieldService.processDailyYieldForDate(
              SAVINGS_NUMBER,
              SAVINGS_DIGIT,
              TODAY
          );

      assertEquals(
          DailyYieldProcessingResult.ALREADY_PROCESSED,
          result
      );
      assertBalance("1000.00", account);
      assertEquals(TODAY, account.getLastYieldDate());
      assertEquals(TODAY, account.getLastYieldProcessedDate());

      verifyAccountOperationLookup(account);
      verify(transactionRepository).existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      );

      verifyNoMoreInteractionsOnMocks();
    }

    @Test
    @DisplayName("Should reject a future reference date")
    void shouldRejectFutureReferenceDate() {
      assertThrowsWithMessage(
          IllegalArgumentException.class,
          "A data de referência não pode estar no futuro.",
          () -> dailyYieldService.processDailyYieldForDate(
              SAVINGS_NUMBER,
              SAVINGS_DIGIT,
              TODAY.plusDays(1)
          )
      );

      verifyNoInteractionsOnMocks();
    }

    @Test
    @DisplayName("Should advance processing date when yield rounds to zero")
    void shouldAdvanceProcessingDateWhenYieldRoundsToZero() {
      SavingsAccount account = eligibleSavingsAccount("0.99");

      stubAccountOperationLookup(account);

      when(transactionRepository.existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      )).thenReturn(false);

      when(transactionRepository.calculateBalanceAtStartOfDay(
          SAVINGS_ID,
          TODAY,
          DAY_START
      )).thenReturn(new BigDecimal("0.99"));

      DailyYieldProcessingResult result =
          dailyYieldService.processDailyYieldForDate(
              SAVINGS_NUMBER,
              SAVINGS_DIGIT,
              TODAY
          );

      assertEquals(
          DailyYieldProcessingResult.NO_YIELD_AVAILABLE,
          result
      );
      assertBalance("0.99", account);
      assertEquals(TODAY.minusDays(1), account.getLastYieldDate());
      assertEquals(TODAY, account.getLastYieldProcessedDate());

      verifyAccountOperationLookup(account);
      verify(transactionRepository).existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      );
      verify(transactionRepository).findBalanceAtStartOfDayFromSnapshot(
          SAVINGS_ID,
          TODAY,
          DAY_START
      );
      verify(transactionRepository).calculateBalanceAtStartOfDay(
          SAVINGS_ID,
          TODAY,
          DAY_START
      );

      verifyNoMoreInteractionsOnMocks();
    }

    @Test
    @DisplayName("Should mark date processed when yield exceeds balance limit")
    void shouldMarkDateProcessedWhenYieldExceedsBalanceLimit() {
      SavingsAccount account = eligibleSavingsAccount(
          Account.MAX_BALANCE.toPlainString()
      );

      stubAccountOperationLookup(account);

      when(transactionRepository.existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      )).thenReturn(false);

      when(transactionRepository.calculateBalanceAtStartOfDay(
          SAVINGS_ID,
          TODAY,
          DAY_START
      )).thenReturn(Account.MAX_BALANCE);

      DailyYieldProcessingResult result =
          dailyYieldService.processDailyYieldForDate(
              SAVINGS_NUMBER,
              SAVINGS_DIGIT,
              TODAY
          );

      assertEquals(
          DailyYieldProcessingResult.BALANCE_LIMIT_REACHED,
          result
      );
      assertBalance(Account.MAX_BALANCE.toPlainString(), account);
      assertEquals(TODAY.minusDays(1), account.getLastYieldDate());
      assertEquals(TODAY, account.getLastYieldProcessedDate());

      verifyAccountOperationLookup(account);
      verify(transactionRepository).existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      );
      verify(transactionRepository).findBalanceAtStartOfDayFromSnapshot(
          SAVINGS_ID,
          TODAY,
          DAY_START
      );
      verify(transactionRepository).calculateBalanceAtStartOfDay(
          SAVINGS_ID,
          TODAY,
          DAY_START
      );

      verifyNoMoreInteractionsOnMocks();
    }

    @Test
    @DisplayName("Should reject a null reference date")
    void shouldRejectNullReferenceDate() {
      assertThrowsWithMessage(
          IllegalArgumentException.class,
          "A data de referência do rendimento é obrigatória.",
          () -> dailyYieldService.processDailyYieldForDate(
              SAVINGS_NUMBER,
              SAVINGS_DIGIT,
              null
          )
      );

      verifyNoInteractionsOnMocks();
    }

    @Test
    @DisplayName("Should reject a reference date that skips a pending day")
    void shouldRejectReferenceDateThatSkipsPendingDay() {
      SavingsAccount account = eligibleSavingsAccount("1000.00");
      ReflectionTestUtils.setField(account, "lastYieldProcessedDate", TODAY.minusDays(2));
      stubAccountOperationLookup(account);

      assertThrowsWithMessage(
          IllegalStateException.class,
          "As datas de rendimento devem ser processadas em ordem.",
          () -> dailyYieldService.processDailyYieldForDate(
              SAVINGS_NUMBER,
              SAVINGS_DIGIT,
              TODAY
          )
      );

      verifyAccountOperationLookup(account);
      verifyNoMoreInteractionsOnMocks();
    }

    @Test
    @DisplayName("Should use the start-of-day snapshot when available")
    void shouldUseStartOfDaySnapshotWhenAvailable() {
      SavingsAccount account = eligibleSavingsAccount("1000.00");
      stubAccountOperationLookup(account);

      when(transactionRepository.existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      )).thenReturn(false);

      when(transactionRepository.findBalanceAtStartOfDayFromSnapshot(
          SAVINGS_ID,
          TODAY,
          DAY_START
      )).thenReturn(Optional.of(new BigDecimal("1000.00")));

      stubSaveReturningArgument();

      DailyYieldProcessingResult result =
          dailyYieldService.processDailyYieldForDate(
              SAVINGS_NUMBER,
              SAVINGS_DIGIT,
              TODAY
          );

      assertEquals(DailyYieldProcessingResult.APPLIED, result);
      assertBalance("1000.17", account);
      verify(transactionRepository).findBalanceAtStartOfDayFromSnapshot(
          SAVINGS_ID,
          TODAY,
          DAY_START
      );
      verify(transactionRepository, never()).calculateBalanceAtStartOfDay(
          SAVINGS_ID,
          TODAY,
          DAY_START
      );
      verifyAccountOperationLookup(account);
      verifyYieldSavedAndPublished("0.17");
      verifyNoMoreInteractionsOnMocks();
    }

    @Test
    @DisplayName("Should return already processed when the date equals the last processed date")
    void shouldReturnAlreadyProcessedWhenDateEqualsLastProcessedDate() {
      SavingsAccount account = savingsAccountWithDates(
          TODAY.minusDays(1),
          TODAY
      );

      stubAccountOperationLookup(account);

      DailyYieldProcessingResult result =
          dailyYieldService.processDailyYieldForDate(
              SAVINGS_NUMBER,
              SAVINGS_DIGIT,
              TODAY
          );

      assertEquals(DailyYieldProcessingResult.ALREADY_PROCESSED, result);
      assertBalance("1000.00", account);
      assertEquals(TODAY.minusDays(1), account.getLastYieldDate());
      assertEquals(TODAY, account.getLastYieldProcessedDate());

      verifyAccountOperationLookup(account);
      verifyNoMoreInteractionsOnMocks();
    }

    @Test
    @DisplayName("Should return already processed when the date precedes the last processed date")
    void shouldReturnAlreadyProcessedWhenDatePrecedesLastProcessedDate() {
      SavingsAccount account = savingsAccountWithDates(
          TODAY.minusDays(1),
          TODAY
      );

      stubAccountOperationLookup(account);

      DailyYieldProcessingResult result =
          dailyYieldService.processDailyYieldForDate(
              SAVINGS_NUMBER,
              SAVINGS_DIGIT,
              TODAY.minusDays(1)
          );

      assertEquals(DailyYieldProcessingResult.ALREADY_PROCESSED, result);
      assertBalance("1000.00", account);
      assertEquals(TODAY.minusDays(1), account.getLastYieldDate());
      assertEquals(TODAY, account.getLastYieldProcessedDate());

      verifyAccountOperationLookup(account);
      verifyNoMoreInteractionsOnMocks();
    }

    @Test
    @DisplayName("Should keep the last yield date when the existing yield is on the same date")
    void shouldKeepLastYieldDateWhenExistingYieldIsOnSameDate() {
      SavingsAccount account = savingsAccountWithDates(
          TODAY,
          TODAY.minusDays(1)
      );

      stubAccountOperationLookup(account);

      when(transactionRepository.existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      )).thenReturn(true);

      DailyYieldProcessingResult result =
          dailyYieldService.processDailyYieldForDate(
              SAVINGS_NUMBER,
              SAVINGS_DIGIT,
              TODAY
          );

      assertEquals(DailyYieldProcessingResult.ALREADY_PROCESSED, result);
      assertBalance("1000.00", account);
      assertEquals(TODAY, account.getLastYieldDate());
      assertEquals(TODAY, account.getLastYieldProcessedDate());

      verifyAccountOperationLookup(account);
      verify(transactionRepository).existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      );

      verifyNoMoreInteractionsOnMocks();
    }

    @Test
    @DisplayName("Should not move the last yield date back when an existing yield is newer")
    void shouldNotMoveLastYieldDateBackWhenExistingYieldIsNewer() {
      SavingsAccount account = savingsAccountWithDates(
          TODAY.plusDays(1),
          TODAY.minusDays(1)
      );

      stubAccountOperationLookup(account);

      when(transactionRepository.existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      )).thenReturn(true);

      DailyYieldProcessingResult result =
          dailyYieldService.processDailyYieldForDate(
              SAVINGS_NUMBER,
              SAVINGS_DIGIT,
              TODAY
          );

      assertEquals(DailyYieldProcessingResult.ALREADY_PROCESSED, result);
      assertBalance("1000.00", account);
      assertEquals(TODAY.plusDays(1), account.getLastYieldDate());
      assertEquals(TODAY, account.getLastYieldProcessedDate());

      verifyAccountOperationLookup(account);
      verify(transactionRepository).existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      );

      verifyNoMoreInteractionsOnMocks();
    }

    @Test
    @DisplayName("Should mark date processed when the account is not eligible on that date")
    void shouldMarkDateProcessedWhenAccountIsNotEligibleOnThatDate() {
      SavingsAccount account = savingsAccountWithDates(
          TODAY,
          TODAY.minusDays(1)
      );

      stubAccountOperationLookup(account);

      when(transactionRepository.existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      )).thenReturn(false);

      DailyYieldProcessingResult result =
          dailyYieldService.processDailyYieldForDate(
              SAVINGS_NUMBER,
              SAVINGS_DIGIT,
              TODAY
          );

      assertEquals(DailyYieldProcessingResult.NOT_ELIGIBLE, result);
      assertBalance("1000.00", account);
      assertEquals(TODAY, account.getLastYieldDate());
      assertEquals(TODAY, account.getLastYieldProcessedDate());

      verifyAccountOperationLookup(account);
      verify(transactionRepository).existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      );

      verifyNoMoreInteractionsOnMocks();
    }

    @Test
    @DisplayName("Should mark date processed when the last yield date is after the reference date")
    void shouldMarkDateProcessedWhenLastYieldDateIsAfterReferenceDate() {
      SavingsAccount account = savingsAccountWithDates(
          TODAY.plusDays(1),
          TODAY.minusDays(1)
      );

      stubAccountOperationLookup(account);

      when(transactionRepository.existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      )).thenReturn(false);

      DailyYieldProcessingResult result =
          dailyYieldService.processDailyYieldForDate(
              SAVINGS_NUMBER,
              SAVINGS_DIGIT,
              TODAY
          );

      assertEquals(DailyYieldProcessingResult.NOT_ELIGIBLE, result);
      assertBalance("1000.00", account);
      assertEquals(TODAY.plusDays(1), account.getLastYieldDate());
      assertEquals(TODAY, account.getLastYieldProcessedDate());

      verifyAccountOperationLookup(account);
      verify(transactionRepository).existsByAccountIdAndTypeAndYieldDate(
          SAVINGS_ID,
          TransactionType.YIELD,
          TODAY
      );

      verifyNoMoreInteractionsOnMocks();
    }

  }

  private void stubAccountOperationLookup(Account account) {
    when(accountService.findEntityByAccountNumberForUpdate(
        account.getAccountNumber(),
        account.getDigit()
    )).thenReturn(account);
  }

  private void verifyAccountOperationLookup(Account account) {
    verify(accountService).findEntityByAccountNumberForUpdate(
        account.getAccountNumber(),
        account.getDigit()
    );
  }

  private void stubSaveReturningArgument() {
    when(transactionRepository.save(any(Transaction.class)))
        .thenAnswer(invocation -> invocation.getArgument(0));
  }

  private void verifyYieldSavedAndPublished(String amount) {
    ArgumentCaptor<Transaction> saved =
        ArgumentCaptor.forClass(Transaction.class);

    verify(transactionRepository).save(saved.capture());

    assertEquals(
        0,
        new BigDecimal(amount).compareTo(saved.getValue().getAmount())
    );

    verify(eventPublisher).publishEvent(
        new TransactionOperationEvent(
            TransactionType.YIELD,
            saved.getValue().getTransactionCode(),
            ActorIds.forSystem()
        )
    );
  }

  private void verifyNoInteractionsOnMocks() {
    verifyNoInteractions(transactionRepository, accountService, eventPublisher);
  }

  private void verifyNoMoreInteractionsOnMocks() {
    verifyNoMoreInteractions(transactionRepository, accountService, eventPublisher);
  }

  private static void assertThrowsWithMessage(
      Class<? extends Exception> type,
      String message,
      Executable executable
  ) {
    Exception exception = assertThrows(type, executable);
    assertEquals(message, exception.getMessage());
  }

  private static void assertBalance(String expected, Account account) {
    assertEquals(0, new BigDecimal(expected).compareTo(account.getBalance()));
  }

  private static CheckingAccount account() {
    return checkingAccount();
  }

  private static CheckingAccount checkingAccount() {
    return AccountTestFactory.checkingAccount(
        null,
        ACCOUNT_NUMBER,
        ACCOUNT_DIGIT,
        ACCOUNT_ID,
        new BigDecimal("100.00")
    );
  }

  private static SavingsAccount savingsAccount(String balance, LocalDate lastYieldDate) {
    return AccountTestFactory.savingsAccount(
        null,
        SAVINGS_NUMBER,
        SAVINGS_DIGIT,
        lastYieldDate,
        SAVINGS_ID,
        new BigDecimal(balance)
    );
  }

  private static SavingsAccount eligibleSavingsAccount(String balance) {
    return savingsAccount(balance, TODAY.minusDays(1));
  }

  private static SavingsAccount savingsAccountWithDates(
      LocalDate lastYieldDate,
      LocalDate lastYieldProcessedDate
  ) {
    SavingsAccount account = savingsAccount("1000.00", lastYieldDate);
    ReflectionTestUtils.setField(
        account,
        "lastYieldProcessedDate",
        lastYieldProcessedDate
    );
    return account;
  }
}
