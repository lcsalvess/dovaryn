package com.lcsalvess.dovaryn.unit.service.operations;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lcsalvess.dovaryn.entity.operations.JobName;
import com.lcsalvess.dovaryn.repository.operations.LastSuccessfulExecution;
import com.lcsalvess.dovaryn.service.operations.JobExecutionOperation;
import com.lcsalvess.dovaryn.service.operations.JobExecutionStartupRecovery;
import com.lcsalvess.dovaryn.service.operations.JobHistoryCleanupJob;
import com.lcsalvess.dovaryn.service.operations.metrics.JobExecutionRecordingMetrics;
import com.lcsalvess.dovaryn.service.operations.metrics.JobExecutionRecordingMetrics.Operation;
import com.lcsalvess.dovaryn.service.transaction.reconciliation.metrics.BalanceReconciliationMetrics;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("Job execution startup recovery")
class JobExecutionStartupRecoveryTests {

  @Mock
  private JobExecutionOperation operation;

  @Mock
  private JobExecutionRecordingMetrics recordingMetrics;

  @Mock
  private BalanceReconciliationMetrics reconciliationMetrics;

  @Mock
  private JobHistoryCleanupJob cleanupJob;

  private JobExecutionStartupRecovery recovery;

  @BeforeEach
  void setUp() {
    recovery = new JobExecutionStartupRecovery(
        operation, recordingMetrics, reconciliationMetrics, cleanupJob);
  }

  @Test
  @DisplayName("abandons running executions and restores the gauges")
  void recoversHistory() {
    Instant finishedAt = Instant.parse("2026-01-10T06:00:00Z");

    when(operation.abandonRunning()).thenReturn(2);
    when(operation.findLastSuccessful(JobName.BALANCE_RECONCILIATION))
        .thenReturn(Optional.of(new LastSuccessfulExecution(finishedAt, 2)));

    recovery.afterSingletonsInstantiated();

    verify(operation).abandonRunning();
    verify(reconciliationMetrics).restoreLastSuccess(2, finishedAt);
    verify(cleanupJob).cleanUp();
  }

  @Test
  @DisplayName("keeps the application starting when the history is unavailable")
  void toleratesFailures() {
    when(operation.abandonRunning()).thenThrow(new IllegalStateException());
    when(operation.findLastSuccessful(JobName.BALANCE_RECONCILIATION))
        .thenReturn(Optional.empty());

    assertThatCode(() -> recovery.afterSingletonsInstantiated())
        .doesNotThrowAnyException();

    verify(recordingMetrics).recordFailure(Operation.RECOVER);
  }
}
