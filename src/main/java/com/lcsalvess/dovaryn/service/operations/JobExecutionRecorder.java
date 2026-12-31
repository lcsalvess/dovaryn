package com.lcsalvess.dovaryn.service.operations;

import com.lcsalvess.dovaryn.entity.operations.ExecutionTrigger;
import com.lcsalvess.dovaryn.entity.operations.JobName;
import com.lcsalvess.dovaryn.repository.operations.ReconciliationFindingRow;
import com.lcsalvess.dovaryn.service.operations.metrics.JobExecutionRecordingMetrics;
import com.lcsalvess.dovaryn.service.operations.metrics.JobExecutionRecordingMetrics.Operation;
import com.lcsalvess.dovaryn.service.transaction.reconciliation.BalanceReconciliationResult;
import java.util.List;
import java.util.OptionalLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Best-effort facade over {@link JobExecutionOperation}.
 *
 * <p>It stays outside the transaction so that commit failures are also
 * caught. Recording problems never interrupt the job being recorded.
 */
@Component
public class JobExecutionRecorder {

  private static final Logger log = LoggerFactory.getLogger(JobExecutionRecorder.class);

  private final JobExecutionOperation operation;
  private final JobExecutionRecordingMetrics metrics;

  public JobExecutionRecorder(
      JobExecutionOperation operation,
      JobExecutionRecordingMetrics metrics
  ) {
    this.operation = operation;
    this.metrics = metrics;
  }

  /**
   * Attempts to start a job execution without interrupting the job if recording fails.
   *
   * @param jobName job being executed
   * @param trigger trigger that initiated the execution
   * @return execution identifier, or empty if recording fails
   */
  public OptionalLong start(JobName jobName, ExecutionTrigger trigger) {
    try {
      return OptionalLong.of(operation.start(jobName, trigger));
    } catch (RuntimeException ex) {
      recordingFailed(Operation.START, ex);
      return OptionalLong.empty();
    }
  }

  /**
   * Attempts to record reconciliation findings and mark the execution as successful.
   *
   * <p>Recording failures are logged and measured without interrupting the
   * reconciliation process.
   *
   * @param executionId optional execution identifier
   * @param result      result containing the reconciliation findings and processing counts
   */
  public void succeedReconciliation(
      OptionalLong executionId,
      BalanceReconciliationResult result
  ) {
    if (executionId.isEmpty()) {
      return;
    }

    try {
      List<ReconciliationFindingRow> findings = result.findings().entrySet().stream()
          .map(entry -> new ReconciliationFindingRow(
              entry.getKey(),
              entry.getValue().hasBalanceMismatch(),
              entry.getValue().firstChainBreakTransactionId()
          ))
          .toList();

      operation.succeedReconciliation(
          executionId.getAsLong(),
          result.checkedAccountCount(),
          findings
      );
    } catch (RuntimeException ex) {
      recordingFailed(Operation.SUCCEED, ex);
    }
  }

  /**
   * Attempts to record a failed job execution without interrupting failure handling.
   *
   * @param executionId optional execution identifier
   * @param failure     original execution failure
   */
  public void fail(OptionalLong executionId, RuntimeException failure) {
    if (executionId.isEmpty()) {
      return;
    }

    try {
      operation.fail(executionId.getAsLong(), errorType(failure));
    } catch (RuntimeException ex) {
      recordingFailed(Operation.FAIL, ex);
    }
  }

  private static String errorType(RuntimeException failure) {
    String name = failure.getClass().getSimpleName();

    if (name.isEmpty()) {
      return "RuntimeException";
    }

    return name.length() <= 120 ? name : name.substring(0, 120);
  }

  private void recordingFailed(Operation failedOperation, RuntimeException ex) {
    metrics.recordFailure(failedOperation);

    log.warn(
        "Could not record job execution. operation={}, exceptionType={}",
        failedOperation,
        ex.getClass().getSimpleName()
    );
  }
}
