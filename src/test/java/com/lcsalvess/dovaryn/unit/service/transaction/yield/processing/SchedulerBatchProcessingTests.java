package com.lcsalvess.dovaryn.unit.service.transaction.yield.processing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.lcsalvess.dovaryn.entity.account.SavingsAccount;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldProcessingResult;
import com.lcsalvess.dovaryn.unit.service.transaction.yield.processing.support.YieldSchedulerTestSupport;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;

@DisplayName("Daily yield scheduler batch processing")
class SchedulerBatchProcessingTests
    extends YieldSchedulerTestSupport {

  @Test
  @DisplayName("Should process all active savings accounts in batches")
  void shouldProcessAllSavingsAccountsInBatches() {
    SavingsAccount first = savingsAccount(
        1L, "00001", "1"
    );

    SavingsAccount second = savingsAccount(
        2L, "00002", "2"
    );

    givenAccounts(first, second);

    givenYieldResult(
        first,
        TODAY,
        DailyYieldProcessingResult.APPLIED
    );

    givenYieldResult(
        second,
        TODAY,
        DailyYieldProcessingResult.APPLIED
    );

    scheduler.processDailyYields();

    verifyBatchLookups(2L);
    verifyTodayYieldCall(first);
    verifyTodayYieldCall(second);

    verifyNoMoreInteractions(accountRepository, dailyYieldService);
  }

  @Test
  @DisplayName("Should finish when there are no active savings accounts")
  void shouldFinishWhenThereAreNoActiveSavingsAccounts() {
    givenAccounts();

    scheduler.processDailyYields();

    verifyBatchLookups();

    verifyNoMoreInteractions(accountRepository);
    verifyNoInteractions(dailyYieldService, auditTrailRecorder);
  }

  @Test
  @DisplayName("Should continue processing when one account fails")
  void shouldContinueProcessingWhenOneAccountFails() {
    SavingsAccount first = savingsAccount(
        1L, "00001", "1"
    );

    SavingsAccount second = savingsAccount(
        2L, "00002", "2"
    );

    givenAccounts(first, second);

    when(dailyYieldService.processDailyYieldForDate(
        first.getAccountNumber(),
        first.getDigit(),
        TODAY
    )).thenThrow(
        new IllegalStateException("Simulated failure")
    );

    givenYieldResult(
        second,
        TODAY,
        DailyYieldProcessingResult.APPLIED
    );

    scheduler.processDailyYields();

    verifyBatchLookups(2L);
    verifyTodayYieldCall(first);
    verifyTodayYieldCall(second);

    verifyNoMoreInteractions(accountRepository, dailyYieldService);
  }

  @Test
  @DisplayName("Should continue after an account has no yield available")
  void shouldContinueWhenYieldIsNotAvailable() {
    SavingsAccount first = savingsAccount(
        1L, "00001", "1"
    );

    SavingsAccount second = savingsAccount(
        2L, "00002", "2"
    );

    givenAccounts(first, second);

    givenYieldResult(
        first,
        TODAY,
        DailyYieldProcessingResult.NO_YIELD_AVAILABLE
    );

    givenYieldResult(
        second,
        TODAY,
        DailyYieldProcessingResult.APPLIED
    );

    scheduler.processDailyYields();

    verifyBatchLookups(2L);
    verifyTodayYieldCall(first);
    verifyTodayYieldCall(second);

    verifyNoMoreInteractions(accountRepository, dailyYieldService);
  }

  @Test
  @DisplayName("Should process pending dates in chronological order")
  void shouldProcessPendingDatesInChronologicalOrder() {
    SavingsAccount account = savingsAccount(
        1L, "00001", "1"
    );

    ReflectionTestUtils.setField(
        account,
        "lastYieldProcessedDate",
        TODAY.minusDays(3)
    );

    givenAccounts(account);

    LocalDate firstDate = TODAY.minusDays(2);
    LocalDate secondDate = TODAY.minusDays(1);

    givenYieldResult(
        account,
        firstDate,
        DailyYieldProcessingResult.APPLIED
    );

    givenYieldResult(
        account,
        secondDate,
        DailyYieldProcessingResult.APPLIED
    );

    givenYieldResult(
        account,
        TODAY,
        DailyYieldProcessingResult.APPLIED
    );

    scheduler.processDailyYields();

    InOrder inOrder = inOrder(dailyYieldService);

    inOrder.verify(dailyYieldService).processDailyYieldForDate(
        account.getAccountNumber(),
        account.getDigit(),
        firstDate
    );

    inOrder.verify(dailyYieldService).processDailyYieldForDate(
        account.getAccountNumber(),
        account.getDigit(),
        secondDate
    );

    inOrder.verify(dailyYieldService).processDailyYieldForDate(
        account.getAccountNumber(),
        account.getDigit(),
        TODAY
    );

    verifyBatchLookups(1L);

    verifyNoMoreInteractions(accountRepository, dailyYieldService);
  }

  @Test
  @DisplayName("Should not process dates when there are no pending dates")
  void shouldNotProcessWhenThereAreNoPendingDates() {
    SavingsAccount account = savingsAccount(
        1L, "00001", "1"
    );

    ReflectionTestUtils.setField(
        account,
        "lastYieldProcessedDate",
        TODAY
    );

    givenAccounts(account);

    scheduler.processDailyYields();

    verifyBatchLookups(1L);

    verifyNoInteractions(dailyYieldService, auditTrailRecorder);
  }

  @Test
  @DisplayName("Should log aborted when fetching the next batch fails")
  void shouldLogAbortedWhenFetchingNextBatchFails() {
    SavingsAccount first = savingsAccount(
        1L, "00001", "1"
    );

    SavingsAccount second = savingsAccount(
        2L, "00002", "2"
    );

    givenBatchLookupFailure(first, second);

    givenYieldResult(
        first,
        TODAY,
        DailyYieldProcessingResult.APPLIED
    );

    givenYieldResult(
        second,
        TODAY,
        DailyYieldProcessingResult.APPLIED
    );

    scheduler.processDailyYields();

    assertTrue(
        eventsAt(Level.INFO).stream()
            .map(ILoggingEvent::getFormattedMessage)
            .anyMatch(message ->
                message.contains(
                    "Daily yield processing aborted for " + TODAY
                )
            ),
        "The scheduler should log that processing was aborted."
    );

    List<ILoggingEvent> errors = eventsAt(Level.ERROR);

    assertEquals(
        1,
        errors.size(),
        "The batch retrieval failure should generate one error."
    );

    ILoggingEvent error = errors.getFirst();

    assertTrue(
        error.getFormattedMessage().contains(
            "Daily yield processing stopped while retrieving accounts"
        )
    );

    assertTrue(
        error.getFormattedMessage().contains("accountId=2")
    );

    assertTrue(
        error.getFormattedMessage().contains(
            "exceptionType=IllegalStateException"
        )
    );

    assertSanitizedLog(
        error,
        first.getAccountNumber(),
        second.getAccountNumber(),
        "Simulated batch lookup failure"
    );

    verifyBatchLookups(2L);
    verifyTodayYieldCall(first);
    verifyTodayYieldCall(second);

    verifyNoMoreInteractions(accountRepository, dailyYieldService);
  }
}
