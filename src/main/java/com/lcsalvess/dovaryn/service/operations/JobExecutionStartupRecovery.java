package com.lcsalvess.dovaryn.service.operations;

import com.lcsalvess.dovaryn.entity.operations.JobName;
import com.lcsalvess.dovaryn.service.operations.metrics.JobExecutionRecordingMetrics;
import com.lcsalvess.dovaryn.service.operations.metrics.JobExecutionRecordingMetrics.Operation;
import com.lcsalvess.dovaryn.service.transaction.reconciliation.metrics.BalanceReconciliationMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * Closes executions interrupted by a previous shutdown and restores the
 * gauges derived from the job history.
 *
 * <p>Runs before scheduled tasks are registered, so every RUNNING row
 * belongs to an earlier process. This assumes a single application instance.
 */
@Component
public class JobExecutionStartupRecovery implements SmartInitializingSingleton {

  private static final Logger log =
      LoggerFactory.getLogger(JobExecutionStartupRecovery.class);

  private final JobExecutionOperation operation;
  private final JobExecutionRecordingMetrics recordingMetrics;
  private final BalanceReconciliationMetrics reconciliationMetrics;
  private final JobHistoryCleanupJob cleanupJob;

  public JobExecutionStartupRecovery(
      JobExecutionOperation operation,
      JobExecutionRecordingMetrics recordingMetrics,
      BalanceReconciliationMetrics reconciliationMetrics,
      JobHistoryCleanupJob cleanupJob
  ) {
    this.operation = operation;
    this.recordingMetrics = recordingMetrics;
    this.reconciliationMetrics = reconciliationMetrics;
    this.cleanupJob = cleanupJob;
  }

  @Override
  public void afterSingletonsInstantiated() {
    attempt(() -> {
      int abandoned = operation.abandonRunning();

      if (abandoned > 0) {
        log.warn("Marked {} interrupted job execution(s) as abandoned.", abandoned);
      }
    });

    attempt(() -> operation
        .findLastSuccessful(JobName.BALANCE_RECONCILIATION)
        .ifPresent(last -> reconciliationMetrics.restoreLastSuccess(
            last.affectedCount(),
            last.finishedAt()
        )));

    // Covers instances that are not running at the scheduled time.
    cleanupJob.cleanUp();
  }

  private void attempt(Runnable recovery) {
    try {
      recovery.run();
    } catch (RuntimeException ex) {
      recordingMetrics.recordFailure(Operation.RECOVER);

      log.warn(
          "Could not recover the job execution history. exceptionType={}",
          ex.getClass().getSimpleName()
      );
    }
  }
}
