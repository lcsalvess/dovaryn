package com.lcsalvess.dovaryn.service.operations;

import com.lcsalvess.dovaryn.service.operations.metrics.JobExecutionRecordingMetrics;
import com.lcsalvess.dovaryn.service.operations.metrics.JobExecutionRecordingMetrics.Operation;
import com.lcsalvess.dovaryn.util.time.AppTimeZone;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Removes job history older than the configured retention period.
 */
@Component
public class JobHistoryCleanupJob {

  // Matches the floor enforced by the database trigger.
  private static final Duration MINIMUM_RETENTION = Duration.ofDays(14);

  private static final Logger log = LoggerFactory.getLogger(JobHistoryCleanupJob.class);

  private final JobExecutionOperation operation;
  private final JobExecutionRecordingMetrics metrics;
  private final Duration retention;

  /**
   * Creates the job history cleanup task.
   *
   * @param operation service responsible for job execution history
   * @param metrics   metrics for recording cleanup failures
   * @param retention configured job history retention period
   * @throws IllegalStateException if the retention period is shorter than 14 days
   */
  public JobHistoryCleanupJob(
      JobExecutionOperation operation,
      JobExecutionRecordingMetrics metrics,
      @Value("${core.operations.history.retention}") Duration retention
  ) {
    if (retention.compareTo(MINIMUM_RETENTION) < 0) {
      throw new IllegalStateException(
          "core.operations.history.retention must be at least 14 days.");
    }

    this.operation = operation;
    this.metrics = metrics;
    this.retention = retention;
  }

  /**
   * Deletes expired job execution history according to the configured schedule.
   *
   * <p>Cleanup failures are recorded and logged without propagating exceptions
   * to the scheduler.
   */
  @Scheduled(
      cron = "${core.operations.history.cleanup-cron}",
      zone = AppTimeZone.ID
  )
  public void cleanUp() {
    try {
      int deleted = operation.deleteExpired(retention);

      if (deleted > 0) {
        log.info("Deleted {} expired job execution(s).", deleted);
      }
    } catch (RuntimeException ex) {
      metrics.recordFailure(Operation.CLEANUP);

      log.warn(
          "Could not delete expired job history. exceptionType={}",
          ex.getClass().getSimpleName()
      );
    }
  }
}
