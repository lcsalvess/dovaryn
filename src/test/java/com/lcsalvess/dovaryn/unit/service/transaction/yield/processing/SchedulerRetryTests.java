package com.lcsalvess.dovaryn.unit.service.transaction.yield.processing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.lcsalvess.dovaryn.entity.account.SavingsAccount;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldProcessingResult;
import com.lcsalvess.dovaryn.unit.service.transaction.yield.processing.support.YieldSchedulerTestSupport;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.PessimisticLockingFailureException;

@DisplayName("Yield scheduler retry handling")
class SchedulerRetryTests
    extends YieldSchedulerTestSupport {

  @Test
  @DisplayName("Should retry transient infrastructure failures")
  void shouldRetryTransientInfrastructureFailures() {
    SavingsAccount account = savingsAccount(
        1L, "00001", "1"
    );

    givenAccounts(account);

    when(dailyYieldService.processDailyYieldForDate(
        account.getAccountNumber(),
        account.getDigit(),
        TODAY
    ))
        .thenThrow(
            new PessimisticLockingFailureException(
                "Simulated temporary lock failure"
            )
        )
        .thenReturn(DailyYieldProcessingResult.APPLIED);

    scheduler.processDailyYields();

    verifyBatchLookups(1L);

    verify(dailyYieldService, times(2)).processDailyYieldForDate(
        account.getAccountNumber(),
        account.getDigit(),
        TODAY
    );

    verifyNoMoreInteractions(accountRepository, dailyYieldService);
  }

  @Test
  @DisplayName("Should continue with other accounts after exhausting retries")
  void shouldContinueWhenRetriesAreExhausted() {
    SavingsAccount first = savingsAccount(
        1L,
        SENSITIVE_ACCOUNT_NUMBER,
        SENSITIVE_ACCOUNT_DIGIT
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
        new PessimisticLockingFailureException("Temporary failure")
    );

    givenYieldResult(
        second,
        TODAY,
        DailyYieldProcessingResult.APPLIED
    );

    scheduler.processDailyYields();

    List<ILoggingEvent> warnings = eventsAt(Level.WARN);
    List<ILoggingEvent> errors = eventsAt(Level.ERROR);

    assertEquals(
        2,
        warnings.size(),
        "The first two attempts should generate warnings."
    );

    assertEquals(
        1,
        errors.size(),
        "The final failed attempt should generate one error."
    );

    for (int attempt = 1; attempt <= 2; attempt++) {
      ILoggingEvent warning = warnings.get(attempt - 1);

      assertTrue(
          warning.getFormattedMessage().contains("accountId=1")
      );

      assertTrue(
          warning.getFormattedMessage().contains(
              "Attempt " + attempt + "/3"
          )
      );

      assertTrue(
          warning.getFormattedMessage().contains(
              "exceptionType=PessimisticLockingFailureException"
          )
      );

      assertSanitizedLog(
          warning,
          first.getAccountNumber(),
          first.getDigit(),
          "Temporary failure"
      );
    }

    ILoggingEvent finalFailure = errors.getFirst();

    assertTrue(
        finalFailure.getFormattedMessage().contains("accountId=1")
    );

    assertTrue(
        finalFailure.getFormattedMessage().contains(TODAY.toString())
    );

    assertTrue(
        finalFailure.getFormattedMessage().contains(
            "exceptionType=PessimisticLockingFailureException"
        )
    );

    assertSanitizedLog(
        finalFailure,
        first.getAccountNumber(),
        first.getDigit(),
        "Temporary failure"
    );

    verifyBatchLookups(2L);

    verify(dailyYieldService, times(3)).processDailyYieldForDate(
        first.getAccountNumber(),
        first.getDigit(),
        TODAY
    );

    verifyTodayYieldCall(second);

    verifyNoMoreInteractions(accountRepository, dailyYieldService);
  }

  @Test
  @DisplayName("Should preserve interruption and avoid counting an incomplete retry")
  void shouldPreserveInterruptionDuringRetry() {
    SavingsAccount account = savingsAccount(
        101L,
        SENSITIVE_ACCOUNT_NUMBER,
        SENSITIVE_ACCOUNT_DIGIT
    );

    givenFirstBatch(account);

    when(dailyYieldService.processDailyYieldForDate(
        account.getAccountNumber(),
        account.getDigit(),
        TODAY
    )).thenThrow(
        new PessimisticLockingFailureException(
            SENSITIVE_EXCEPTION_MESSAGE
        )
    );

    try {
      Thread.currentThread().interrupt();

      scheduler.processDailyYields();

    } finally {
      assertTrue(
          Thread.interrupted(),
          "The scheduler should restore the interrupt flag."
      );
    }

    List<ILoggingEvent> warnings = eventsAt(Level.WARN);

    assertEquals(
        2,
        warnings.size(),
        "The retry and interruption should generate two warnings."
    );

    ILoggingEvent retryWarning = warnings.get(0);
    ILoggingEvent interruptionWarning = warnings.get(1);

    assertTrue(
        retryWarning.getFormattedMessage().contains("accountId=101")
    );

    assertTrue(
        retryWarning.getFormattedMessage().contains(
            "exceptionType=PessimisticLockingFailureException"
        )
    );

    assertTrue(
        interruptionWarning.getFormattedMessage().contains("accountId=101")
    );

    assertTrue(
        interruptionWarning.getFormattedMessage().contains(
            "exceptionType=InterruptedException"
        )
    );

    assertSanitizedLog(
        retryWarning,
        account.getAccountNumber(),
        account.getDigit(),
        SENSITIVE_EXCEPTION_MESSAGE
    );

    assertSanitizedLog(
        interruptionWarning,
        account.getAccountNumber(),
        account.getDigit(),
        SENSITIVE_EXCEPTION_MESSAGE
    );

    verify(dailyYieldService, times(1)).processDailyYieldForDate(
        account.getAccountNumber(),
        account.getDigit(),
        TODAY
    );

    verifyNoMoreInteractions(accountRepository, dailyYieldService);
  }

  @Test
  @DisplayName("Should succeed on the final attempt after two transient failures")
  void shouldSucceedOnFinalAttemptAfterTwoRetries() {
    SavingsAccount account = savingsAccount(
        1L, "00001", "1"
    );

    givenAccounts(account);

    when(dailyYieldService.processDailyYieldForDate(
        account.getAccountNumber(),
        account.getDigit(),
        TODAY
    ))
        .thenThrow(
            new PessimisticLockingFailureException(
                "First temporary failure"
            )
        )
        .thenThrow(
            new PessimisticLockingFailureException(
                "Second temporary failure"
            )
        )
        .thenReturn(DailyYieldProcessingResult.APPLIED);

    scheduler.processDailyYields();

    verifyBatchLookups(1L);

    verify(dailyYieldService, times(3)).processDailyYieldForDate(
        account.getAccountNumber(),
        account.getDigit(),
        TODAY
    );

    assertEquals(
        2,
        eventsAt(Level.WARN).size(),
        "Both transient failures should generate warnings."
    );

    verifyNoMoreInteractions(accountRepository, dailyYieldService);
  }
}
