package com.lcsalvess.dovaryn.repository.operations;

import com.lcsalvess.dovaryn.entity.operations.ExecutionTrigger;
import com.lcsalvess.dovaryn.entity.operations.JobName;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Persists the job execution history.
 *
 * <p>Plain SQL is used on purpose: the runtime role holds column-level
 * privileges, so each statement must name only the permitted columns.
 */
@Repository
public class JobExecutionRepository {

  private static final String OPERATIONS_SCHEMA = "operations";

  private static final String INSERT_RUNNING_SQL =
      """
      INSERT INTO %s.job_executions (job_name, execution_trigger)
      VALUES (?, ?)
      RETURNING id
      """.formatted(OPERATIONS_SCHEMA);

  private static final String MARK_SUCCEEDED_SQL =
      """
      UPDATE %s.job_executions
      SET status = 'SUCCEEDED',
          processed_count = ?,
          affected_count = ?
      WHERE id = ?
        AND status = 'RUNNING'
      """.formatted(OPERATIONS_SCHEMA);

  private static final String MARK_FAILED_SQL =
      """
      UPDATE %s.job_executions
      SET status = 'FAILED',
          error_type = ?
      WHERE id = ?
        AND status = 'RUNNING'
      """.formatted(OPERATIONS_SCHEMA);

  private static final String MARK_RUNNING_AS_ABANDONED_SQL =
      """
      UPDATE %s.job_executions
      SET status = 'ABANDONED'
      WHERE status = 'RUNNING'
      """.formatted(OPERATIONS_SCHEMA);

  private static final String INSERT_FINDINGS_SQL =
      """
      INSERT INTO %s.reconciliation_findings (
          execution_id,
          account_id,
          balance_mismatch,
          first_chain_break_transaction_id
      )
      VALUES (?, ?, ?, ?)
      """.formatted(OPERATIONS_SCHEMA);

  private static final String DELETE_EXPIRED_SQL =
      """
      SELECT %s.delete_expired_job_executions(?)
      """.formatted(OPERATIONS_SCHEMA);

  private static final String FIND_LAST_SUCCESSFUL_SQL =
      """
      SELECT finished_at, affected_count
      FROM %s.job_executions
      WHERE job_name = ?
        AND status = 'SUCCEEDED'
      ORDER BY finished_at DESC, id DESC
      LIMIT 1
      """.formatted(OPERATIONS_SCHEMA);

  private final JdbcTemplate jdbcTemplate;

  public JobExecutionRepository(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  /**
   * Creates a running execution record for the specified job and trigger.
   *
   * @param jobName job being executed
   * @param trigger trigger that initiated the execution
   * @return generated execution identifier
   */
  public long insertRunning(JobName jobName, ExecutionTrigger trigger) {
    Long id = jdbcTemplate.queryForObject(
        INSERT_RUNNING_SQL,
        Long.class,
        jobName.name(),
        trigger.name()
    );

    return Objects.requireNonNull(id);
  }

  /**
   * Marks a running execution as successful and records its processing counts.
   *
   * @param id execution identifier
   * @param processedCount number of processed records
   * @param affectedCount number of affected accounts
   * @return number of updated rows
   */
  public int markSucceeded(long id, int processedCount, int affectedCount) {
    return jdbcTemplate.update(
        MARK_SUCCEEDED_SQL,
        processedCount,
        affectedCount,
        id
    );
  }

  /**
   * Marks a running execution as failed and records its error type.
   *
   * @param id execution identifier
   * @param errorType type of failure
   * @return number of updated rows
   */
  public int markFailed(long id, String errorType) {
    return jdbcTemplate.update(
        MARK_FAILED_SQL,
        errorType,
        id
    );
  }

  /**
   * Marks all currently running executions as abandoned.
   *
   * @return number of updated rows
   */
  public int markRunningAsAbandoned() {
    return jdbcTemplate.update(MARK_RUNNING_AS_ABANDONED_SQL);
  }

  /**
   * Persists reconciliation findings associated with an execution.
   *
   * @param executionId execution identifier
   * @param findings reconciliation findings to persist
   */
  public void insertFindings(long executionId, List<ReconciliationFindingRow> findings) {
    jdbcTemplate.batchUpdate(
        INSERT_FINDINGS_SQL,
        findings.stream()
            .map(finding -> new Object[] {
                executionId,
                finding.accountId(),
                finding.balanceMismatch(),
                finding.firstChainBreakTransactionId()
            })
            .toList()
    );
  }

  /**
   * Deletes executions older than the retention period, keeping the most
   * recent successful execution of each job.
   *
   * <p>The database function enforces the minimum retention period and
   * controls which executions can be deleted.
   *
   * @param retention retention period
   * @return number of deleted executions
   */
  public int deleteExpired(Duration retention) {
    Integer deleted = jdbcTemplate.queryForObject(
        DELETE_EXPIRED_SQL,
        Integer.class,
        retention.toSeconds()
    );

    return Objects.requireNonNull(deleted);
  }

  /**
   * Retrieves the most recent successful execution for the specified job.
   *
   * @param jobName job whose execution history is queried
   * @return optional containing the most recent successful execution,
   *         or empty if no successful execution exists
   */
  public Optional<LastSuccessfulExecution> findLastSuccessful(JobName jobName) {
    return jdbcTemplate.query(
            FIND_LAST_SUCCESSFUL_SQL,
            (resultSet, rowNumber) -> new LastSuccessfulExecution(
                resultSet.getObject("finished_at", OffsetDateTime.class).toInstant(),
                resultSet.getInt("affected_count")
            ),
            jobName.name()
        )
        .stream()
        .findFirst();
  }
}
