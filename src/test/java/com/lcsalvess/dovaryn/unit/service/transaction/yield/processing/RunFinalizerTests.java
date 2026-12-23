package com.lcsalvess.dovaryn.unit.service.transaction.yield.processing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.lcsalvess.dovaryn.entity.account.AccountStatus;
import com.lcsalvess.dovaryn.entity.audit.AuditOutcome;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldRunStatus;
import com.lcsalvess.dovaryn.service.transaction.yield.metrics.YieldProcessingMetrics;
import com.lcsalvess.dovaryn.service.transaction.yield.processing.DailyYieldScheduler;
import com.lcsalvess.dovaryn.unit.service.transaction.yield.processing.support.YieldSchedulerTestSupport;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;

@DisplayName("Yield run finalization")
class RunFinalizerTests
    extends YieldSchedulerTestSupport {

  @Test
  @DisplayName("Should propagate a metrics publication failure when nothing else fails")
  void shouldPropagateMetricsPublicationFailure() {
    IllegalStateException metricsFailure =
        new IllegalStateException("Simulated metrics failure");

    givenAccounts();

    DailyYieldScheduler failingScheduler =
        schedulerWith(metricsFailingWith(metricsFailure));

    IllegalStateException thrown = assertThrows(
        IllegalStateException.class,
        failingScheduler::processDailyYields
    );

    assertSame(metricsFailure, thrown);
    assertEquals(0, thrown.getSuppressed().length);

    verifyNoInteractions(auditTrailRecorder);
  }

  @Test
  @DisplayName("Should suppress the metrics failure when audit recording also fails")
  void shouldSuppressMetricsFailureWhenAuditRecordingAlsoFails() {
    IllegalStateException auditFailure =
        new IllegalStateException("Simulated audit failure");

    IllegalStateException metricsFailure =
        new IllegalStateException("Simulated metrics failure");

    YieldProcessingMetrics failingMetrics =
        metricsFailingWith(metricsFailure);

    givenRepositoryFailsWith(
        new IllegalStateException("Simulated lookup failure")
    );

    doThrow(auditFailure)
        .when(auditTrailRecorder)
        .recordYieldRun(
            TODAY,
            AuditOutcome.FAILURE,
            DailyYieldRunStatus.ABORTED.name()
        );

    IllegalStateException thrown = assertThrows(
        IllegalStateException.class,
        schedulerWith(failingMetrics)::processDailyYields
    );

    assertSame(auditFailure, thrown);
    assertEquals(1, thrown.getSuppressed().length);
    assertSame(metricsFailure, thrown.getSuppressed()[0]);

    verify(failingMetrics).recordRun(
        eq(DailyYieldRunStatus.ABORTED),
        any(Duration.class),
        eq(CLOCK.instant())
    );
  }

  @Test
  @DisplayName("Should rethrow an Error raised during finalization")
  void shouldRethrowErrorRaisedDuringFinalization() {
    AssertionError auditError =
        new AssertionError("Simulated fatal audit error");

    givenRepositoryFailsWith(
        new IllegalStateException("Simulated lookup failure")
    );

    doThrow(auditError)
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

    assertSame(auditError, thrown);
    assertEquals(0, thrown.getSuppressed().length);

    assertEquals(
        1.0,
        metricCounter("yield.processing.runs", "outcome", "aborted"),
        0.0
    );
  }

  @Test
  @DisplayName("Should attach a metrics failure to the original Error")
  void shouldAttachMetricsFailureToOriginalError() {
    AssertionError processingError =
        new AssertionError("Simulated fatal processing error");

    IllegalStateException metricsFailure =
        new IllegalStateException("Simulated metrics failure");

    givenRepositoryFailsWith(processingError);

    AssertionError thrown = assertThrows(
        AssertionError.class,
        schedulerWith(metricsFailingWith(metricsFailure))::processDailyYields
    );

    assertSame(processingError, thrown);
    assertEquals(1, thrown.getSuppressed().length);
    assertSame(metricsFailure, thrown.getSuppressed()[0]);

    verify(auditTrailRecorder).recordYieldRun(
        TODAY,
        AuditOutcome.FAILURE,
        DailyYieldRunStatus.ABORTED.name()
    );
  }

  private void givenRepositoryFailsWith(Throwable failure) {
    when(accountRepository.findNextSavingsAccountsByStatus(
        eq(AccountStatus.ACTIVE),
        eq(0L),
        any(Pageable.class)
    )).thenThrow(failure);
  }

  private DailyYieldScheduler schedulerWith(
      YieldProcessingMetrics yieldProcessingMetrics
  ) {
    return new DailyYieldScheduler(
        accountRepository,
        accountProcessor,
        finalizerWith(yieldProcessingMetrics),
        CLOCK
    );
  }

  private static YieldProcessingMetrics metricsFailingWith(Throwable failure) {
    YieldProcessingMetrics failing = mock(YieldProcessingMetrics.class);

    doThrow(failure)
        .when(failing)
        .recordRun(
            any(DailyYieldRunStatus.class),
            any(Duration.class),
            any(Instant.class)
        );

    return failing;
  }
}
