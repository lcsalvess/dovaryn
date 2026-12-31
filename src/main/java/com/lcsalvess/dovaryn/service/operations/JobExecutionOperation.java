package com.lcsalvess.dovaryn.service.operations;

import com.lcsalvess.dovaryn.entity.operations.ExecutionTrigger;
import com.lcsalvess.dovaryn.entity.operations.JobName;
import com.lcsalvess.dovaryn.repository.operations.JobExecutionRepository;
import com.lcsalvess.dovaryn.repository.operations.LastSuccessfulExecution;
import com.lcsalvess.dovaryn.repository.operations.ReconciliationFindingRow;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional writes of the job history.
 *
 * <p>Each public operation runs in its own transaction, so a recorded failure
 * survives the rollback of the job that produced it.
 */
@Service
public class JobExecutionOperation {

  private final JobExecutionRepository repository;

  public JobExecutionOperation(JobExecutionRepository repository) {
    this.repository = repository;
  }

  /**
   * Starts a new job execution in an independent transaction.
   *
   * @param jobName job being executed
   * @param trigger trigger that initiated the execution
   * @return generated execution identifier
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public long start(JobName jobName, ExecutionTrigger trigger) {
    return repository.insertRunning(jobName, trigger);
  }

  /**
   * Persists reconciliation findings and marks the execution as successful.
   *
   * <p>Both operations are committed atomically. If the execution is no longer
   * running, the transaction is rolled back, including the inserted findings.
   *
   * @param executionId    execution identifier
   * @param processedCount number of processed records
   * @param findings       reconciliation findings to persist
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void succeedReconciliation(
      long executionId,
      int processedCount,
      List<ReconciliationFindingRow> findings
  ) {
    if (!findings.isEmpty()) {
      repository.insertFindings(executionId, findings);
    }

    requireSingleRow(
        repository.markSucceeded(executionId, processedCount, findings.size())
    );
  }

  /**
   * Marks a running execution as failed in an independent transaction.
   *
   * @param executionId execution identifier
   * @param errorType   type of failure
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void fail(long executionId, String errorType) {
    requireSingleRow(repository.markFailed(executionId, errorType));
  }

  /**
   * Marks all currently running executions as abandoned.
   *
   * @return number of executions marked as abandoned
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public int abandonRunning() {
    return repository.markRunningAsAbandoned();
  }

  /**
   * Deletes executions that exceed the configured retention period.
   *
   * @param retention retention period
   * @return number of deleted executions
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public int deleteExpired(Duration retention) {
    return repository.deleteExpired(retention);
  }

  /**
   * Retrieves the most recent successful execution for the specified job.
   *
   * @param jobName job whose execution history is queried
   * @return optional containing the most recent successful execution,
   * or empty if no successful execution exists
   */
  @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
  public Optional<LastSuccessfulExecution> findLastSuccessful(JobName jobName) {
    return repository.findLastSuccessful(jobName);
  }

  private static void requireSingleRow(int updatedRows) {
    if (updatedRows != 1) {
      throw new IllegalStateException("Job execution is not running.");
    }
  }
}
