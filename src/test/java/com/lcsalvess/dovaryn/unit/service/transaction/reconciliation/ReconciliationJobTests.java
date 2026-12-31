package com.lcsalvess.dovaryn.unit.service.transaction.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.lcsalvess.dovaryn.entity.operations.ExecutionTrigger;
import com.lcsalvess.dovaryn.entity.operations.JobName;
import com.lcsalvess.dovaryn.service.operations.JobExecutionRecorder;
import com.lcsalvess.dovaryn.service.transaction.reconciliation.BalanceReconciliationJob;
import com.lcsalvess.dovaryn.service.transaction.reconciliation.BalanceReconciliationResult;
import com.lcsalvess.dovaryn.service.transaction.reconciliation.BalanceReconciliationService;
import com.lcsalvess.dovaryn.service.transaction.reconciliation.metrics.BalanceReconciliationMetrics;
import com.lcsalvess.dovaryn.support.logging.LogCaptureExtension;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("Balance Reconciliation Job")
class ReconciliationJobTests {

  @Mock
  private BalanceReconciliationService balanceReconciliationService;

  @Mock
  private BalanceReconciliationMetrics balanceReconciliationMetrics;

  @Mock
  private JobExecutionRecorder jobExecutionRecorder;

  private BalanceReconciliationJob job;

  @RegisterExtension
  private final LogCaptureExtension logs =
      LogCaptureExtension.forClasses(BalanceReconciliationJob.class);

  @BeforeEach
  void setUp() {
    job = new BalanceReconciliationJob(
        balanceReconciliationService,
        balanceReconciliationMetrics,
        jobExecutionRecorder
    );

    // Execute the supplied operation to preserve the job's execution flow.
    when(balanceReconciliationMetrics.<Integer>recordExecution(any()))
        .thenAnswer(invocation -> {
          Supplier<Integer> operation = invocation.getArgument(0);
          return operation.get();
        });
  }

  @Nested
  @DisplayName("reconcile() without findings")
  class ReconcileWithoutFindings {

    @Test
    @DisplayName("returns 0 and records a clean successful reconciliation")
    void returnsZeroAndRecordsSuccess() {
      BalanceReconciliationResult reconciliationResult = result(Map.of());

      when(balanceReconciliationService.reconcile())
          .thenReturn(reconciliationResult);

      int affected = job.reconcile(ExecutionTrigger.SCHEDULED);

      assertThat(affected).isZero();

      assertThat(logMessages(Level.INFO))
          .containsExactly(
              "Balance reconciliation completed: no mismatches found."
          );

      assertThat(logMessages(Level.ERROR)).isEmpty();

      verify(balanceReconciliationService).reconcile();
      verify(balanceReconciliationMetrics).recordExecution(any());
      verify(balanceReconciliationMetrics).recordSuccess(reconciliationResult);
      verify(jobExecutionRecorder).start(
          JobName.BALANCE_RECONCILIATION,
          ExecutionTrigger.SCHEDULED
      );
      verify(jobExecutionRecorder).succeedReconciliation(
          OptionalLong.empty(),
          reconciliationResult
      );
    }
  }

  @Nested
  @DisplayName("reconcile() with findings")
  class ReconcileWithFindings {

    @Test
    @DisplayName("logs only balance mismatches when there are no chain breaks")
    void onlyMismatches() {
      BalanceReconciliationResult reconciliationResult = result(
          Map.of(
              1L, mismatchFinding(),
              2L, mismatchFinding()
          )
      );

      when(balanceReconciliationService.reconcile())
          .thenReturn(reconciliationResult);

      int affected = job.reconcile(ExecutionTrigger.SCHEDULED);

      assertThat(affected).isEqualTo(2);

      assertThat(logMessages(Level.ERROR))
          .hasSize(3)
          .anyMatch(m ->
              m.startsWith("Balance mismatch: accountId=1,"))
          .anyMatch(m ->
              m.startsWith("Balance mismatch: accountId=2,"))
          .anyMatch(m -> m.equals(
              "Balance reconciliation completed with 2 affected account(s)."
          ))
          .noneMatch(m -> m.startsWith("Balance chain break"));

      verify(balanceReconciliationMetrics).recordSuccess(reconciliationResult);
    }

    @Test
    @DisplayName("logs only chain breaks when there are no balance mismatches")
    void onlyChainBreaks() {
      BalanceReconciliationResult reconciliationResult = result(
          Map.of(
              3L, chainBreakFinding(300L),
              4L, chainBreakFinding(400L)
          )
      );

      when(balanceReconciliationService.reconcile())
          .thenReturn(reconciliationResult);

      int affected = job.reconcile(ExecutionTrigger.SCHEDULED);

      assertThat(affected).isEqualTo(2);

      assertThat(logMessages(Level.ERROR))
          .hasSize(3)
          .contains(
              "Balance chain break: accountId=3, firstChainBreakTransactionId=300",
              "Balance chain break: accountId=4, firstChainBreakTransactionId=400",
              "Balance reconciliation completed with 2 affected account(s)."
          )
          .noneMatch(m -> m.startsWith("Balance mismatch"));

      verify(balanceReconciliationMetrics).recordSuccess(reconciliationResult);
    }

    @Test
    @DisplayName("logs accounts with both a mismatch and a chain break")
    void overlappingMismatchesAndChainBreaks() {
      BalanceReconciliationResult reconciliationResult = result(
          Map.of(
              1L, mismatchFinding(),
              2L, new BalanceReconciliationResult.Finding(
                  true,
                  200L
              ),
              3L, chainBreakFinding(300L)
          )
      );

      when(balanceReconciliationService.reconcile())
          .thenReturn(reconciliationResult);

      int affected = job.reconcile(ExecutionTrigger.SCHEDULED);

      // Accounts 1, 2 and 3: account 2 has both findings.
      assertThat(affected).isEqualTo(3);

      assertThat(logMessages(Level.ERROR))
          .hasSize(4)
          // Account 1: mismatch without a chain break.
          .anyMatch(m ->
              m.startsWith("Balance mismatch: accountId=1,")
                  && m.endsWith("firstChainBreakTransactionId=null"))
          // Account 2: mismatch with the chain break ID attached.
          .anyMatch(m ->
              m.startsWith("Balance mismatch: accountId=2,")
                  && m.endsWith("firstChainBreakTransactionId=200"))
          // Account 3: chain break without a mismatch.
          .contains(
              "Balance chain break: accountId=3, firstChainBreakTransactionId=300"
          )
          .contains(
              "Balance reconciliation completed with 3 affected account(s)."
          );

      verify(balanceReconciliationMetrics).recordSuccess(reconciliationResult);
    }

    @Test
    @DisplayName("logs only identifiers and never balances or account numbers")
    void logsOnlyIdentifiers() {
      BalanceReconciliationResult reconciliationResult = result(
          Map.of(1L, mismatchFinding())
      );

      when(balanceReconciliationService.reconcile())
          .thenReturn(reconciliationResult);

      job.reconcile(ExecutionTrigger.SCHEDULED);

      assertThat(logMessages(Level.ERROR))
          .contains(
              "Balance mismatch: accountId=1, firstChainBreakTransactionId=null"
          )
          .noneMatch(m ->
              m.contains("accountNumber")
                  || m.contains("accountBalance")
                  || m.contains("ledgerBalance"));
    }
  }

  @Nested
  @DisplayName("reconcile() failures")
  class ReconcileFailures {

    @Test
    @DisplayName("propagates the original exception without logging an operational failure")
    void recordsFailureAndRethrows() {
      IllegalStateException failure =
          new IllegalStateException("database unavailable");

      when(balanceReconciliationService.reconcile())
          .thenThrow(failure);

      assertThatThrownBy(() -> job.reconcile(ExecutionTrigger.SCHEDULED))
          .isSameAs(failure);

      verify(jobExecutionRecorder).fail(OptionalLong.empty(), failure);

      verify(balanceReconciliationMetrics).recordExecution(any());
      verify(balanceReconciliationMetrics, never())
          .recordSuccess(any(BalanceReconciliationResult.class));

      assertThat(logMessages(Level.ERROR)).isEmpty();
    }
  }

  @Nested
  @DisplayName("run()")
  class Run {

    @Test
    @DisplayName("delegates to reconcile and completes normally on success")
    void executesReconciliation() {
      BalanceReconciliationResult reconciliationResult = result(Map.of());

      when(balanceReconciliationService.reconcile())
          .thenReturn(reconciliationResult);

      assertThatCode(() -> job.run())
          .doesNotThrowAnyException();

      verify(balanceReconciliationService).reconcile();
      verify(balanceReconciliationMetrics).recordExecution(any());
      verify(balanceReconciliationMetrics).recordSuccess(reconciliationResult);

      assertThat(logMessages(Level.ERROR)).isEmpty();
    }

    @Test
    @DisplayName("swallows runtime exceptions and logs the failure")
    void logsErrorAndDoesNotPropagate() {
      IllegalStateException failure =
          new IllegalStateException("database unavailable");

      when(balanceReconciliationService.reconcile())
          .thenThrow(failure);

      assertThatCode(() -> job.run())
          .doesNotThrowAnyException();

      verify(balanceReconciliationMetrics).recordExecution(any());
      verify(balanceReconciliationMetrics, never())
          .recordSuccess(any(BalanceReconciliationResult.class));

      List<ILoggingEvent> errors = logs.events(Level.ERROR);

      assertThat(errors).hasSize(1);

      assertThat(errors.getFirst().getFormattedMessage())
          .isEqualTo(
              "Scheduled balance reconciliation failed. "
                  + "exceptionType=IllegalStateException"
          );

      assertThat(errors.getFirst().getThrowableProxy()).isNull();

      assertThat(errors.getFirst().getFormattedMessage())
          .doesNotContain("database unavailable");
    }
  }

  // ---------------------------------------------------------------------------
  // Helpers
  // ---------------------------------------------------------------------------

  private BalanceReconciliationResult result(
      Map<Long, BalanceReconciliationResult.Finding> findings
  ) {
    return new BalanceReconciliationResult(new TreeMap<>(findings), findings.size());
  }

  private BalanceReconciliationResult.Finding mismatchFinding() {
    return new BalanceReconciliationResult.Finding(true, null);
  }

  private BalanceReconciliationResult.Finding chainBreakFinding(
      long transactionId
  ) {
    return new BalanceReconciliationResult.Finding(
        false,
        transactionId
    );
  }

  private List<String> logMessages(Level level) {
    return logs.events(level).stream()
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
  }
}
