package com.lcsalvess.dovaryn.unit.service.transaction.reconciliation.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lcsalvess.dovaryn.service.transaction.reconciliation.BalanceReconciliationResult;
import com.lcsalvess.dovaryn.service.transaction.reconciliation.BalanceReconciliationResult.Finding;
import com.lcsalvess.dovaryn.service.transaction.reconciliation.metrics.BalanceReconciliationMetrics;
import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayName("Balance Reconciliation Metrics")
class ReconciliationMetricsTests {

  private static final String RUNS_METRIC =
      "balance.reconciliation.runs";

  private static final String DISCREPANCIES_METRIC =
      "balance.reconciliation.discrepancies";

  private static final String DURATION_METRIC =
      "balance.reconciliation.duration";

  private static final String LAST_SUCCESSFUL_RUN_AFFECTED_ACCOUNTS_METRIC =
      "balance.reconciliation.last.successful.run.affected.accounts";

  private static final String LAST_SUCCESSFUL_RUN_TIMESTAMP_METRIC =
      "balance.reconciliation.last.successful.run.timestamp";

  private MockClock clock;
  private SimpleMeterRegistry meterRegistry;
  private BalanceReconciliationMetrics metrics;

  @BeforeEach
  void setUp() {
    clock = new MockClock();
    meterRegistry = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock);
    metrics = new BalanceReconciliationMetrics(meterRegistry);
  }

  @AfterEach
  void tearDown() {
    meterRegistry.close();
  }

  @Nested
  class RecordExecution {

    @Test
    void shouldRecordDurationWhenExecutionSucceeds() {
      String result = metrics.recordExecution(() -> "completed");

      assertThat(result).isEqualTo("completed");
      assertThat(timerCount()).isOne();

      assertThat(successfulRuns()).isZero();
      assertThat(failedRuns()).isZero();
    }

    @Test
    void shouldRecordDurationAndFailureWhenExecutionThrows() {
      RuntimeException failure =
          new IllegalStateException("Database unavailable");

      assertThatThrownBy(() ->
          metrics.<Integer>recordExecution(() -> {
            throw failure;
          })
      ).isSameAs(failure);

      assertThat(timerCount()).isOne();
      assertThat(failedRuns()).isEqualTo(1.0);
      assertThat(successfulRuns()).isZero();
    }
  }

  @Nested
  class RecordSuccess {

    @Test
    void shouldRecordSuccessfulRunAndDiscrepancyCounts() {
      advanceClock(1_700_000_000L);

      BalanceReconciliationResult result = result(
          mismatch(),
          chainBreak(102L),
          both(103L)
      );

      metrics.recordSuccess(result);

      assertThat(successfulRuns()).isEqualTo(1.0);
      assertThat(failedRuns()).isZero();

      // Account 103 has both types of discrepancy, so it contributes
      // to both counters but only once to the affected-account gauge.
      assertThat(balanceMismatchCount()).isEqualTo(2.0);
      assertThat(transactionChainBreakCount()).isEqualTo(2.0);

      assertThat(lastSuccessfulRunAffectedAccounts()).isEqualTo(3.0);
      assertThat(lastSuccessfulRunTimestamp())
          .isEqualTo((double) expectedTimestamp());
    }

    @Test
    void shouldKeepDiscrepancyCountersCumulativeAndUpdateLastRunGauges() {
      advanceClock(1_700_000_000L);

      metrics.recordSuccess(result(
          mismatch(),
          chainBreak(202L),
          both(203L)
      ));

      advanceClock(5L);

      // A successful run without findings must still be recorded.
      metrics.recordSuccess(result());

      assertThat(successfulRuns()).isEqualTo(2.0);
      assertThat(failedRuns()).isZero();

      // Counters accumulate findings across successful executions.
      assertThat(balanceMismatchCount()).isEqualTo(2.0);
      assertThat(transactionChainBreakCount()).isEqualTo(2.0);

      // Gauges represent only the most recent successful execution.
      assertThat(lastSuccessfulRunAffectedAccounts()).isZero();
      assertThat(lastSuccessfulRunTimestamp())
          .isEqualTo((double) expectedTimestamp());
    }
  }

  @Nested
  class FailedExecution {

    @Test
    void shouldPreserveLastSuccessfulRunGaugesWhenExecutionFails() {
      advanceClock(1_700_000_000L);

      metrics.recordSuccess(result(
          mismatch(),
          chainBreak(302L)
      ));

      final double affectedAccountsBeforeFailure =
          lastSuccessfulRunAffectedAccounts();

      final double timestampBeforeFailure =
          lastSuccessfulRunTimestamp();

      advanceClock(10L);

      RuntimeException failure =
          new IllegalStateException("Database unavailable");

      assertThatThrownBy(() ->
          metrics.<Integer>recordExecution(() -> {
            throw failure;
          })
      ).isSameAs(failure);

      assertThat(failedRuns()).isEqualTo(1.0);
      assertThat(successfulRuns()).isEqualTo(1.0);

      assertThat(lastSuccessfulRunAffectedAccounts())
          .isEqualTo(affectedAccountsBeforeFailure);

      assertThat(lastSuccessfulRunTimestamp())
          .isEqualTo(timestampBeforeFailure);
    }
  }

  private double successfulRuns() {
    return meterRegistry.get(RUNS_METRIC)
        .tag("outcome", "success")
        .counter()
        .count();
  }

  private double failedRuns() {
    return meterRegistry.get(RUNS_METRIC)
        .tag("outcome", "failure")
        .counter()
        .count();
  }

  private double balanceMismatchCount() {
    return meterRegistry.get(DISCREPANCIES_METRIC)
        .tag("type", "balance_mismatch")
        .counter()
        .count();
  }

  private double transactionChainBreakCount() {
    return meterRegistry.get(DISCREPANCIES_METRIC)
        .tag("type", "transaction_chain_break")
        .counter()
        .count();
  }

  private long timerCount() {
    return meterRegistry.get(DURATION_METRIC)
        .timer()
        .count();
  }

  private double lastSuccessfulRunAffectedAccounts() {
    return meterRegistry.get(LAST_SUCCESSFUL_RUN_AFFECTED_ACCOUNTS_METRIC)
        .gauge()
        .value();
  }

  private double lastSuccessfulRunTimestamp() {
    return meterRegistry.get(LAST_SUCCESSFUL_RUN_TIMESTAMP_METRIC)
        .gauge()
        .value();
  }

  private long expectedTimestamp() {
    return TimeUnit.MILLISECONDS.toSeconds(clock.wallTime());
  }

  private void advanceClock(long amount) {
    clock.add(amount, TimeUnit.SECONDS);
  }

  @Test
  @DisplayName("restores the last successful run only while none is known")
  void restoresLastSuccessfulRun() {
    Instant finishedAt = Instant.parse("2026-01-10T06:00:00Z");

    metrics.restoreLastSuccess(4, finishedAt);
    metrics.restoreLastSuccess(9, finishedAt.plusSeconds(60));

    assertThat(meterRegistry
        .get("balance.reconciliation.last.successful.run.affected.accounts")
        .gauge()
        .value())
        .isEqualTo(4);

    assertThat(meterRegistry
        .get("balance.reconciliation.last.successful.run.timestamp")
        .gauge()
        .value())
        .isEqualTo((double) finishedAt.getEpochSecond());
  }

  @Test
  @DisplayName("does not override a run completed by this process")
  void keepsCurrentRunOnRestore() {
    advanceClock(100);
    metrics.recordSuccess(result());

    metrics.restoreLastSuccess(9, Instant.parse("2026-01-10T06:00:00Z"));

    assertThat(meterRegistry
        .get("balance.reconciliation.last.successful.run.affected.accounts")
        .gauge()
        .value())
        .isZero();
  }

  private static BalanceReconciliationResult result(Finding... findings) {
    NavigableMap<Long, Finding> findingsByAccount = new TreeMap<>();

    for (int index = 0; index < findings.length; index++) {
      findingsByAccount.put((long) index + 1, findings[index]);
    }

    return new BalanceReconciliationResult(findingsByAccount, findings.length);
  }

  private static Finding mismatch() {
    return new Finding(true, null);
  }

  private static Finding chainBreak(long transactionId) {
    return new Finding(false, transactionId);
  }

  private static Finding both(long transactionId) {
    return new Finding(true, transactionId);
  }
}
