package com.lcsalvess.dovaryn.service.transaction.reconciliation.metrics;

import com.lcsalvess.dovaryn.service.transaction.reconciliation.BalanceReconciliationResult;
import io.micrometer.core.instrument.Clock;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * Records execution metrics for account balance reconciliation.
 *
 * <p>Exposes execution outcomes, duration, discrepancy findings,
 * the number of affected accounts and the timestamp of the most
 * recent successful execution through Micrometer.
 */
@Component
public class BalanceReconciliationMetrics {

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

  private final Clock clock;
  private final Counter successfulRuns;
  private final Counter failedRuns;
  private final Counter balanceMismatches;
  private final Counter transactionChainBreaks;
  private final Timer reconciliationDuration;

  private final AtomicInteger lastSuccessfulRunAffectedAccounts =
      new AtomicInteger();

  // Zero until a successful run is restored or completed.
  private final AtomicLong lastSuccessfulRunEpochSeconds =
      new AtomicLong();

  public BalanceReconciliationMetrics(MeterRegistry meterRegistry) {
    this.clock = meterRegistry.config().clock();

    this.successfulRuns = Counter.builder(RUNS_METRIC)
        .description("Balance reconciliation executions by outcome")
        .tag("outcome", "success")
        .register(meterRegistry);

    this.failedRuns = Counter.builder(RUNS_METRIC)
        .description("Balance reconciliation executions by outcome")
        .tag("outcome", "failure")
        .register(meterRegistry);

    this.balanceMismatches = Counter.builder(DISCREPANCIES_METRIC)
        .description("Account discrepancy findings detected by balance reconciliation")
        .tag("type", "balance_mismatch")
        .register(meterRegistry);

    this.transactionChainBreaks = Counter.builder(DISCREPANCIES_METRIC)
        .description("Account discrepancy findings detected by balance reconciliation")
        .tag("type", "transaction_chain_break")
        .register(meterRegistry);

    this.reconciliationDuration = Timer.builder(DURATION_METRIC)
        .description("Balance reconciliation execution duration")
        .register(meterRegistry);

    Gauge.builder(
            LAST_SUCCESSFUL_RUN_AFFECTED_ACCOUNTS_METRIC,
            lastSuccessfulRunAffectedAccounts,
            AtomicInteger::get
        )
        .description("Affected accounts reported by the most recent successful run")
        .register(meterRegistry);

    Gauge.builder(
            LAST_SUCCESSFUL_RUN_TIMESTAMP_METRIC,
            lastSuccessfulRunEpochSeconds,
            AtomicLong::doubleValue
        )
        .baseUnit("seconds")
        .description("Unix time of the most recent successful run; 0 if none is known")
        .register(meterRegistry);
  }

  /**
   * Restores the last successful run from the job history, without
   * overriding a run already completed by this process.
   */
  public void restoreLastSuccess(int affectedAccounts, Instant finishedAt) {
    if (lastSuccessfulRunEpochSeconds.compareAndSet(0, finishedAt.getEpochSecond())) {
      lastSuccessfulRunAffectedAccounts.set(affectedAccounts);
    }
  }

  /**
   * Measures an execution and records failures while preserving the original exception.
   *
   * @param operation operation to measure
   * @param <T>       operation result type
   * @return the operation result
   */
  public <T> T recordExecution(Supplier<T> operation) {
    try {
      return reconciliationDuration.record(operation);
    } catch (RuntimeException ex) {
      failedRuns.increment();
      throw ex;
    }
  }

  /**
   * Records a successful reconciliation and its detected findings.
   *
   * @param result consolidated reconciliation result
   */
  public void recordSuccess(BalanceReconciliationResult result) {
    int mismatchAccountCount = result.mismatchAccountCount();
    int chainBreakAccountCount = result.chainBreakAccountCount();

    if (mismatchAccountCount > 0) {
      balanceMismatches.increment(mismatchAccountCount);
    }

    if (chainBreakAccountCount > 0) {
      transactionChainBreaks.increment(chainBreakAccountCount);
    }

    lastSuccessfulRunAffectedAccounts.set(
        result.affectedAccountCount()
    );

    lastSuccessfulRunEpochSeconds.set(
        TimeUnit.MILLISECONDS.toSeconds(clock.wallTime())
    );

    successfulRuns.increment();
  }
}
