package com.lcsalvess.dovaryn.unit.service.transaction.yield.processing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.lcsalvess.dovaryn.entity.account.SavingsAccount;
import com.lcsalvess.dovaryn.exception.account.AccountIsNotActiveException;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldProcessingResult;
import com.lcsalvess.dovaryn.unit.service.transaction.yield.processing.support.YieldSchedulerTestSupport;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.PessimisticLockingFailureException;

@DisplayName("Daily yield scheduler log sanitization")
class SchedulerLogSanitizationTests
    extends YieldSchedulerTestSupport {

  @Test
  @DisplayName("Should log account ID without exposing account number or digit")
  void shouldSanitizeInactiveAccountLog() {
    SavingsAccount account = savingsAccount(
        101L,
        SENSITIVE_ACCOUNT_NUMBER,
        SENSITIVE_ACCOUNT_DIGIT
    );

    String sensitiveMessage = "Sensitive inactive account detail";

    givenAccounts(account);

    when(dailyYieldService.processDailyYieldForDate(
        account.getAccountNumber(),
        account.getDigit(),
        TODAY
    )).thenThrow(
        new AccountIsNotActiveException(sensitiveMessage)
    );

    scheduler.processDailyYields();

    List<ILoggingEvent> infoEvents = eventsAt(Level.INFO).stream()
        .filter(event ->
            event.getFormattedMessage().startsWith(
                "Daily yield recovery stopped for inactive"
            )
        )
        .toList();

    assertEquals(
        1,
        infoEvents.size(),
        "The inactive account should generate one informational log."
    );

    ILoggingEvent event = infoEvents.getFirst();

    assertTrue(
        event.getFormattedMessage().contains("accountId=101")
    );

    assertTrue(
        event.getFormattedMessage().contains(TODAY.toString())
    );

    assertSanitizedLog(
        event,
        account.getAccountNumber(),
        account.getDigit(),
        sensitiveMessage
    );

    verifyTodayYieldCall(account);
  }

  @Test
  @DisplayName("Should not expose exception details when account processing fails")
  void shouldSanitizeAccountProcessingFailureLog() {
    SavingsAccount account = savingsAccount(
        101L,
        SENSITIVE_ACCOUNT_NUMBER,
        SENSITIVE_ACCOUNT_DIGIT
    );

    givenAccounts(account);

    when(dailyYieldService.processDailyYieldForDate(
        account.getAccountNumber(),
        account.getDigit(),
        TODAY
    )).thenThrow(
        new IllegalStateException(SENSITIVE_EXCEPTION_MESSAGE)
    );

    scheduler.processDailyYields();

    List<ILoggingEvent> errors = eventsAt(Level.ERROR).stream()
        .filter(event ->
            event.getFormattedMessage().startsWith(
                "Daily yield recovery stopped for savings account"
            )
        )
        .toList();

    assertEquals(
        1,
        errors.size(),
        "The account processing failure should generate one error."
    );

    ILoggingEvent event = errors.getFirst();

    assertTrue(
        event.getFormattedMessage().contains("accountId=101")
    );

    assertTrue(
        event.getFormattedMessage().contains(TODAY.toString())
    );

    assertTrue(
        event.getFormattedMessage().contains(
            "exceptionType=IllegalStateException"
        )
    );

    assertSanitizedLog(
        event,
        account.getAccountNumber(),
        account.getDigit(),
        SENSITIVE_EXCEPTION_MESSAGE
    );

    verifyTodayYieldCall(account);
  }

  @Test
  @DisplayName("Should not expose exception details during transient retries")
  void shouldSanitizeTransientRetryLog() {
    SavingsAccount account = savingsAccount(
        101L,
        SENSITIVE_ACCOUNT_NUMBER,
        SENSITIVE_ACCOUNT_DIGIT
    );

    givenAccounts(account);

    when(dailyYieldService.processDailyYieldForDate(
        account.getAccountNumber(),
        account.getDigit(),
        TODAY
    ))
        .thenThrow(
            new PessimisticLockingFailureException(
                SENSITIVE_EXCEPTION_MESSAGE
            )
        )
        .thenReturn(DailyYieldProcessingResult.APPLIED);

    scheduler.processDailyYields();

    List<ILoggingEvent> warnings = eventsAt(Level.WARN);

    assertEquals(
        1,
        warnings.size(),
        "The transient failure should generate one warning."
    );

    ILoggingEvent warning = warnings.getFirst();

    assertTrue(
        warning.getFormattedMessage().contains("accountId=101")
    );

    assertTrue(
        warning.getFormattedMessage().contains(TODAY.toString())
    );

    assertTrue(
        warning.getFormattedMessage().contains("Attempt 1/3")
    );

    assertTrue(
        warning.getFormattedMessage().contains(
            "exceptionType=PessimisticLockingFailureException"
        )
    );

    assertSanitizedLog(
        warning,
        account.getAccountNumber(),
        account.getDigit(),
        SENSITIVE_EXCEPTION_MESSAGE
    );

    verify(dailyYieldService, times(2)).processDailyYieldForDate(
        account.getAccountNumber(),
        account.getDigit(),
        TODAY
    );
  }
}
