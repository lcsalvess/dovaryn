package com.lcsalvess.dovaryn.unit.service.transaction.yield.processing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.lcsalvess.dovaryn.entity.account.AccountStatus;
import com.lcsalvess.dovaryn.entity.account.SavingsAccount;
import com.lcsalvess.dovaryn.exception.account.AccountIsNotActiveException;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldProcessingResult;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldRunStatus;
import com.lcsalvess.dovaryn.unit.service.transaction.yield.processing.support.YieldSchedulerTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

@DisplayName("Yield scheduler metrics")
class SchedulerMetricsTests
    extends YieldSchedulerTestSupport {

  @Test
  @DisplayName("Should record all recognized processing results")
  void shouldRecordAllRecognizedProcessingResults() {
    SavingsAccount applied = savingsAccount(
        1L, "00001", "1"
    );

    SavingsAccount alreadyProcessed = savingsAccount(
        2L, "00002", "2"
    );

    SavingsAccount notEligible = savingsAccount(
        3L, "00003", "3"
    );

    SavingsAccount noYield = savingsAccount(
        4L, "00004", "4"
    );

    SavingsAccount balanceLimitReached = savingsAccount(
        5L, "00005", "5"
    );

    givenAccounts(
        applied,
        alreadyProcessed,
        notEligible,
        noYield,
        balanceLimitReached
    );

    givenYieldResult(
        applied,
        TODAY,
        DailyYieldProcessingResult.APPLIED
    );

    givenYieldResult(
        alreadyProcessed,
        TODAY,
        DailyYieldProcessingResult.ALREADY_PROCESSED
    );

    givenYieldResult(
        notEligible,
        TODAY,
        DailyYieldProcessingResult.NOT_ELIGIBLE
    );

    givenYieldResult(
        noYield,
        TODAY,
        DailyYieldProcessingResult.NO_YIELD_AVAILABLE
    );

    givenYieldResult(
        balanceLimitReached,
        TODAY,
        DailyYieldProcessingResult.BALANCE_LIMIT_REACHED
    );

    scheduler.processDailyYields();

    assertEquals(
        1.0,
        metricCounter("yield.processing.periods", "result", "applied"),
        0.0
    );

    assertEquals(
        1.0,
        metricCounter(
            "yield.processing.periods",
            "result",
            "already_processed"
        ),
        0.0
    );

    assertEquals(
        1.0,
        metricCounter(
            "yield.processing.periods",
            "result",
            "not_eligible"
        ),
        0.0
    );

    assertEquals(
        1.0,
        metricCounter(
            "yield.processing.periods",
            "result",
            "no_yield_available"
        ),
        0.0
    );

    assertEquals(
        1.0,
        metricCounter(
            "yield.processing.periods",
            "result",
            "balance_limit_reached"
        ),
        0.0
    );

    assertEquals(
        5.0,
        simpleMetricCounter("yield.processing.periods.attempted"),
        0.0
    );

    assertEquals(
        1.0,
        metricCounter("yield.processing.runs", "outcome", "completed"),
        0.0
    );

    assertEquals(
        1L,
        metricTimerCount(DailyYieldRunStatus.COMPLETED)
    );

    assertEquals(
        (double) CLOCK.instant().getEpochSecond(),
        lastSuccessfulRunTimestamp(),
        0.0
    );
  }

  @Test
  @DisplayName("Should record failed periods")
  void shouldRecordFailedPeriods() {
    SavingsAccount account = savingsAccount(
        1L, "00001", "1"
    );

    givenAccounts(account);

    when(dailyYieldService.processDailyYieldForDate(
        account.getAccountNumber(),
        account.getDigit(),
        TODAY
    )).thenThrow(
        new IllegalStateException("Simulated processing failure")
    );

    scheduler.processDailyYields();

    assertEquals(
        1.0,
        metricCounter("yield.processing.periods", "result", "failed"),
        0.0
    );

    assertEquals(
        1.0,
        simpleMetricCounter("yield.processing.periods.attempted"),
        0.0
    );

    assertEquals(
        1.0,
        metricCounter(
            "yield.processing.runs",
            "outcome",
            "completed_with_failures"
        ),
        0.0
    );

    assertEquals(
        1L,
        metricTimerCount(DailyYieldRunStatus.COMPLETED_WITH_FAILURES)
    );

    assertEquals(
        0.0,
        lastSuccessfulRunTimestamp(),
        0.0
    );
  }

  @Test
  @DisplayName("Should record unknown processing results")
  void shouldRecordUnknownProcessingResults() {
    SavingsAccount account = savingsAccount(
        1L, "00001", "1"
    );

    givenAccounts(account);

    givenYieldResult(account, TODAY, null);

    scheduler.processDailyYields();

    assertEquals(
        1.0,
        metricCounter("yield.processing.periods", "result", "unknown"),
        0.0
    );

    assertEquals(
        1.0,
        simpleMetricCounter("yield.processing.periods.attempted"),
        0.0
    );

    assertEquals(
        1.0,
        metricCounter(
            "yield.processing.runs",
            "outcome",
            "completed_with_failures"
        ),
        0.0
    );

    assertEquals(
        0.0,
        lastSuccessfulRunTimestamp(),
        0.0
    );
  }

  @Test
  @DisplayName("Should record skipped accounts")
  void shouldRecordSkippedAccounts() {
    SavingsAccount account = savingsAccount(
        1L, "00001", "1"
    );

    givenAccounts(account);

    when(dailyYieldService.processDailyYieldForDate(
        account.getAccountNumber(),
        account.getDigit(),
        TODAY
    )).thenThrow(
        new AccountIsNotActiveException("Account is inactive")
    );

    scheduler.processDailyYields();

    assertEquals(
        1.0,
        simpleMetricCounter("yield.processing.accounts.skipped"),
        0.0
    );

    assertEquals(
        1.0,
        simpleMetricCounter("yield.processing.periods.attempted"),
        0.0
    );

    assertEquals(
        1.0,
        metricCounter("yield.processing.runs", "outcome", "completed"),
        0.0
    );

    assertEquals(
        (double) CLOCK.instant().getEpochSecond(),
        lastSuccessfulRunTimestamp(),
        0.0
    );
  }

  @Test
  @DisplayName("Should record retries after transient failures")
  void shouldRecordRetries() {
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
                "Simulated temporary failure"
            )
        )
        .thenReturn(DailyYieldProcessingResult.APPLIED);

    scheduler.processDailyYields();

    assertEquals(
        1.0,
        simpleMetricCounter("yield.processing.retries"),
        0.0
    );

    assertEquals(
        1.0,
        metricCounter("yield.processing.periods", "result", "applied"),
        0.0
    );

    assertEquals(
        1.0,
        metricCounter("yield.processing.runs", "outcome", "completed"),
        0.0
    );

    assertEquals(
        (double) CLOCK.instant().getEpochSecond(),
        lastSuccessfulRunTimestamp(),
        0.0
    );
  }

  @Test
  @DisplayName("Should record aborted executions without updating the successful timestamp")
  void shouldRecordAbortedExecutions() {
    SavingsAccount account = savingsAccount(
        1L, "00001", "1"
    );

    givenBatchLookupFailure(account);

    givenYieldResult(
        account,
        TODAY,
        DailyYieldProcessingResult.APPLIED
    );

    scheduler.processDailyYields();

    assertEquals(
        1.0,
        metricCounter("yield.processing.runs", "outcome", "aborted"),
        0.0
    );

    assertEquals(
        1L,
        metricTimerCount(DailyYieldRunStatus.ABORTED)
    );

    assertEquals(
        1.0,
        metricCounter("yield.processing.periods", "result", "applied"),
        0.0
    );

    assertEquals(
        0.0,
        lastSuccessfulRunTimestamp(),
        0.0
    );
  }

  @Test
  @DisplayName("Should record aborted execution metrics when an Error occurs")
  void shouldRecordAbortedExecutionWhenErrorOccurs() {
    when(accountRepository.findNextSavingsAccountsByStatus(
        eq(AccountStatus.ACTIVE),
        eq(0L),
        any(Pageable.class)
    )).thenThrow(
        new AssertionError("Simulated fatal error")
    );

    assertThrows(
        AssertionError.class,
        () -> scheduler.processDailyYields()
    );

    assertEquals(
        1.0,
        metricCounter("yield.processing.runs", "outcome", "aborted"),
        0.0
    );

    assertEquals(
        1L,
        metricTimerCount(DailyYieldRunStatus.ABORTED)
    );

    assertEquals(
        0.0,
        lastSuccessfulRunTimestamp(),
        0.0
    );
  }

  @Test
  @DisplayName("Should record successful run metrics when no pending dates exist")
  void shouldRecordSuccessfulRunMetricsWhenNoPendingDatesExist() {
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

    assertEquals(
        1.0,
        metricCounter("yield.processing.runs", "outcome", "completed"),
        0.0
    );

    assertEquals(
        1L,
        metricTimerCount(DailyYieldRunStatus.COMPLETED)
    );

    assertEquals(
        (double) CLOCK.instant().getEpochSecond(),
        lastSuccessfulRunTimestamp(),
        0.0
    );

    assertEquals(
        0.0,
        simpleMetricCounter("yield.processing.periods.attempted"),
        0.0
    );
  }
}
