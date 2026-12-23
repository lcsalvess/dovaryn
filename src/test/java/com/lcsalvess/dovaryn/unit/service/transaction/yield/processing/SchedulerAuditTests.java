package com.lcsalvess.dovaryn.unit.service.transaction.yield.processing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.lcsalvess.dovaryn.entity.account.AccountStatus;
import com.lcsalvess.dovaryn.entity.account.SavingsAccount;
import com.lcsalvess.dovaryn.entity.audit.AuditOutcome;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldProcessingResult;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldRunStatus;
import com.lcsalvess.dovaryn.unit.service.transaction.yield.processing.support.YieldSchedulerTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

@DisplayName("Yield scheduler audit recording")
class SchedulerAuditTests
    extends YieldSchedulerTestSupport {

  @Test
  @DisplayName("Should record a successfully completed run")
  void shouldRecordCompletedRun() {
    SavingsAccount account = savingsAccount(
        1L, "00001", "1"
    );

    givenAccounts(account);

    givenYieldResult(
        account,
        TODAY,
        DailyYieldProcessingResult.APPLIED
    );

    scheduler.processDailyYields();

    verify(auditTrailRecorder).recordYieldRun(
        TODAY,
        AuditOutcome.SUCCESS,
        DailyYieldRunStatus.COMPLETED.name()
    );
  }

  @Test
  @DisplayName("Should record a completed run with failures")
  void shouldRecordCompletedRunWithFailures() {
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

    verify(auditTrailRecorder).recordYieldRun(
        TODAY,
        AuditOutcome.FAILURE,
        DailyYieldRunStatus.COMPLETED_WITH_FAILURES.name()
    );
  }

  @Test
  @DisplayName("Should record an aborted run")
  void shouldRecordAbortedRun() {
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

    verify(auditTrailRecorder).recordYieldRun(
        TODAY,
        AuditOutcome.FAILURE,
        DailyYieldRunStatus.ABORTED.name()
    );
  }

  @Test
  @DisplayName("Should record an aborted run when an Error occurs")
  void shouldRecordAbortedRunWhenErrorOccurs() {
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

    verify(auditTrailRecorder).recordYieldRun(
        TODAY,
        AuditOutcome.FAILURE,
        DailyYieldRunStatus.ABORTED.name()
    );

    verifyNoInteractions(dailyYieldService);
  }

  @Test
  @DisplayName("Should preserve the original Error when audit recording also fails")
  void shouldPreserveProcessingErrorWhenAuditRecordingAlsoFails() {
    AssertionError processingError =
        new AssertionError("Simulated fatal processing error");

    IllegalStateException auditFailure =
        new IllegalStateException("Simulated audit failure");

    when(accountRepository.findNextSavingsAccountsByStatus(
        eq(AccountStatus.ACTIVE),
        eq(0L),
        any(Pageable.class)
    )).thenThrow(processingError);

    doThrow(auditFailure)
        .when(auditTrailRecorder)
        .recordYieldRun(
            TODAY,
            AuditOutcome.FAILURE,
            DailyYieldRunStatus.ABORTED.name()
        );

    AssertionError thrown = assertThrows(
        AssertionError.class,
        () -> scheduler.processDailyYields()
    );

    assertSame(processingError, thrown);

    assertEquals(1, thrown.getSuppressed().length);
    assertSame(auditFailure, thrown.getSuppressed()[0]);

    verify(auditTrailRecorder).recordYieldRun(
        TODAY,
        AuditOutcome.FAILURE,
        DailyYieldRunStatus.ABORTED.name()
    );

    verifyNoInteractions(dailyYieldService);
  }

  @Test
  @DisplayName("Should record an aborted run even when no accounts were attempted")
  void shouldRecordAbortedRunWithoutAttempts() {
    when(accountRepository.findNextSavingsAccountsByStatus(
        eq(AccountStatus.ACTIVE),
        eq(0L),
        any(Pageable.class)
    )).thenThrow(
        new IllegalStateException("Simulated batch lookup failure")
    );

    scheduler.processDailyYields();

    verify(auditTrailRecorder).recordYieldRun(
        TODAY,
        AuditOutcome.FAILURE,
        DailyYieldRunStatus.ABORTED.name()
    );

    verifyNoInteractions(dailyYieldService);
  }

  @Test
  @DisplayName("Should not record a run when there are no pending dates")
  void shouldNotRecordRunWhenThereAreNoPendingDates() {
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
  @DisplayName("Should publish processing metrics when audit recording fails")
  void shouldPublishMetricsWhenAuditRecordingFails() {
    SavingsAccount account = savingsAccount(
        1L, "00001", "1"
    );

    givenAccounts(account);

    givenYieldResult(
        account,
        TODAY,
        DailyYieldProcessingResult.APPLIED
    );

    doThrow(new IllegalStateException("Simulated audit failure"))
        .when(auditTrailRecorder)
        .recordYieldRun(
            TODAY,
            AuditOutcome.SUCCESS,
            DailyYieldRunStatus.COMPLETED.name()
        );

    assertThrows(
        IllegalStateException.class,
        () -> scheduler.processDailyYields()
    );

    verify(auditTrailRecorder).recordYieldRun(
        TODAY,
        AuditOutcome.SUCCESS,
        DailyYieldRunStatus.COMPLETED.name()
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
}
