package com.lcsalvess.dovaryn.unit.service.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.lcsalvess.dovaryn.entity.operations.ExecutionTrigger;
import com.lcsalvess.dovaryn.entity.operations.JobName;
import com.lcsalvess.dovaryn.repository.operations.ReconciliationFindingRow;
import com.lcsalvess.dovaryn.service.operations.JobExecutionOperation;
import com.lcsalvess.dovaryn.service.operations.JobExecutionRecorder;
import com.lcsalvess.dovaryn.service.operations.metrics.JobExecutionRecordingMetrics;
import com.lcsalvess.dovaryn.service.transaction.reconciliation.BalanceReconciliationResult;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("Job execution recorder")
class JobExecutionRecorderTests {

  @Mock
  private JobExecutionOperation operation;

  private SimpleMeterRegistry meterRegistry;
  private JobExecutionRecorder recorder;

  @BeforeEach
  void setUp() {
    meterRegistry = new SimpleMeterRegistry();
    recorder = new JobExecutionRecorder(
        operation,
        new JobExecutionRecordingMetrics(meterRegistry)
    );
  }

  @Test
  @DisplayName("returns the identifier of the started execution")
  void returnsExecutionId() {
    when(operation.start(JobName.BALANCE_RECONCILIATION, ExecutionTrigger.STARTUP))
        .thenReturn(7L);

    assertThat(recorder.start(
        JobName.BALANCE_RECONCILIATION, ExecutionTrigger.STARTUP))
        .hasValue(7L);
  }

  @Test
  @DisplayName("counts a start failure without propagating it")
  void toleratesStartFailure() {
    when(operation.start(JobName.BALANCE_RECONCILIATION, ExecutionTrigger.SCHEDULED))
        .thenThrow(new IllegalStateException("database unavailable"));

    assertThat(recorder.start(
        JobName.BALANCE_RECONCILIATION, ExecutionTrigger.SCHEDULED))
        .isEmpty();
    assertThat(failures("start")).isEqualTo(1);
  }

  @Test
  @DisplayName("does nothing when the execution was never persisted")
  void ignoresMissingExecution() {
    recorder.succeedReconciliation(OptionalLong.empty(), result());
    recorder.fail(OptionalLong.empty(), new IllegalStateException());

    verifyNoInteractions(operation);
  }

  @Test
  @DisplayName("maps the reconciliation findings")
  void mapsFindings() {
    recorder.succeedReconciliation(OptionalLong.of(7L), result());

    verify(operation).succeedReconciliation(
        7L, 5, List.of(new ReconciliationFindingRow(1L, true, null)));
  }

  @Test
  @DisplayName("stores only the exception type")
  void storesExceptionType() {
    recorder.fail(OptionalLong.of(7L), new IllegalStateException("sensitive"));

    verify(operation).fail(7L, "IllegalStateException");
  }

  @Test
  @DisplayName("counts a completion failure without propagating it")
  void toleratesCompletionFailure() {
    doThrow(new IllegalStateException())
        .when(operation)
        .succeedReconciliation(any(Long.class), any(Integer.class), any());

    assertThatCode(() ->
        recorder.succeedReconciliation(OptionalLong.of(7L), result()))
        .doesNotThrowAnyException();
    assertThat(failures("succeed")).isEqualTo(1);
  }

  @Test
  @DisplayName("counts a failure recording error without propagating it")
  void toleratesFailureRecordingError() {
    doThrow(new IllegalStateException())
        .when(operation)
        .fail(any(Long.class), any(String.class));

    assertThatCode(() ->
        recorder.fail(OptionalLong.of(7L), new IllegalStateException()))
        .doesNotThrowAnyException();
    assertThat(failures("fail")).isEqualTo(1);
  }

  @Test
  @DisplayName("falls back to RuntimeException for anonymous exception types")
  void fallsBackForAnonymousExceptionType() {
    RuntimeException anonymousFailure = new RuntimeException("sensitive") { };

    recorder.fail(OptionalLong.of(7L), anonymousFailure);

    verify(operation).fail(7L, "RuntimeException");
  }

  private static BalanceReconciliationResult result() {
    return new BalanceReconciliationResult(
        new TreeMap<>(Map.of(1L, new BalanceReconciliationResult.Finding(true, null))),
        5
    );
  }

  private double failures(String operationTag) {
    return meterRegistry
        .get("operations.job.execution.recording.failures")
        .tag("operation", operationTag)
        .counter()
        .count();
  }
}
