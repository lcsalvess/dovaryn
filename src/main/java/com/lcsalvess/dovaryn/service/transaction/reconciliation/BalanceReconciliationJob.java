package com.lcsalvess.dovaryn.service.transaction.reconciliation;

import com.lcsalvess.dovaryn.service.transaction.reconciliation.metrics.BalanceReconciliationMetrics;
import com.lcsalvess.dovaryn.util.time.AppTimeZone;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Checks the consistency of account balances and the historical transaction balance chain.
 *
 * <p>Detects discrepancies between the current account balance and the latest
 * {@code balance_after} value, as well as breaks in the historical balance sequence.
 * This job reports detected inconsistencies only and never corrects account balances
 * automatically.
 */
@Component
public class BalanceReconciliationJob {

  private static final Logger log =
      LoggerFactory.getLogger(BalanceReconciliationJob.class);

  private final BalanceReconciliationService balanceReconciliationService;
  private final BalanceReconciliationMetrics balanceReconciliationMetrics;

  public BalanceReconciliationJob(
      BalanceReconciliationService balanceReconciliationService,
      BalanceReconciliationMetrics balanceReconciliationMetrics
  ) {
    this.balanceReconciliationService = balanceReconciliationService;
    this.balanceReconciliationMetrics = balanceReconciliationMetrics;
  }

  /**
   * Executes the scheduled balance reconciliation and logs unexpected failures.
   *
   * <p>Runtime exceptions are caught to prevent an execution failure from propagating
   * beyond the scheduled task.
   */
  @Scheduled(cron = "${core.balance.reconciliation.cron}", zone = AppTimeZone.ID)
  public void run() {
    try {
      reconcile();
    } catch (RuntimeException ex) {
      log.error(
          "Scheduled balance reconciliation failed. exceptionType={}",
          ex.getClass().getSimpleName()
      );
    }
  }

  /**
   * Checks account balances against their transaction history and reports discrepancies.
   *
   * @return the number of distinct accounts with balance or transaction history discrepancies
   */
  public int reconcile() {
    return balanceReconciliationMetrics.recordExecution(
        this::performReconciliation
    );
  }

  private int performReconciliation() {
    BalanceReconciliationResult result =
        balanceReconciliationService.reconcile();

    if (!result.hasDiscrepancies()) {
      log.info("Balance reconciliation completed: no mismatches found.");

      balanceReconciliationMetrics.recordSuccess(result);

      return 0;
    }

    result.findings().forEach((accountId, finding) -> {
      if (finding.hasBalanceMismatch()) {
        log.error(
            "Balance mismatch: accountId={}, firstChainBreakTransactionId={}",
            accountId,
            finding.firstChainBreakTransactionId()
        );
      } else {
        log.error(
            "Balance chain break: accountId={}, firstChainBreakTransactionId={}",
            accountId,
            finding.firstChainBreakTransactionId()
        );
      }
    });

    log.error(
        "Balance reconciliation completed with {} affected account(s).",
        result.affectedAccountCount()
    );

    balanceReconciliationMetrics.recordSuccess(result);

    return result.affectedAccountCount();
  }
}
