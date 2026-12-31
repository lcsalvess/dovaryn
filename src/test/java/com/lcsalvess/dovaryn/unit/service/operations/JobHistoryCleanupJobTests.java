package com.lcsalvess.dovaryn.unit.service.operations;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lcsalvess.dovaryn.service.operations.JobExecutionOperation;
import com.lcsalvess.dovaryn.service.operations.JobHistoryCleanupJob;
import com.lcsalvess.dovaryn.service.operations.metrics.JobExecutionRecordingMetrics;
import com.lcsalvess.dovaryn.service.operations.metrics.JobExecutionRecordingMetrics.Operation;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("Job history cleanup job")
class JobHistoryCleanupJobTests {

  @Mock
  private JobExecutionOperation operation;

  @Mock
  private JobExecutionRecordingMetrics metrics;

  @Test
  @DisplayName("deletes history using the configured retention")
  void deletesExpiredHistory() {
    when(operation.deleteExpired(Duration.ofDays(30))).thenReturn(2);

    new JobHistoryCleanupJob(operation, metrics, Duration.ofDays(30)).cleanUp();

    verify(operation).deleteExpired(Duration.ofDays(30));
  }

  @Test
  @DisplayName("rejects a retention below the database floor")
  void rejectsShortRetention() {
    assertThatThrownBy(() ->
        new JobHistoryCleanupJob(operation, metrics, Duration.ofDays(13)))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("counts a failure without propagating it")
  void toleratesFailure() {
    when(operation.deleteExpired(Duration.ofDays(14)))
        .thenThrow(new IllegalStateException());

    JobHistoryCleanupJob job =
        new JobHistoryCleanupJob(operation, metrics, Duration.ofDays(14));

    assertThatCode(job::cleanUp).doesNotThrowAnyException();
    verify(metrics).recordFailure(Operation.CLEANUP);
  }
}
