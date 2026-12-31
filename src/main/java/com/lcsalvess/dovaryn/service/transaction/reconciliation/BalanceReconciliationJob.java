package com.lcsalvess.dovaryn.service.transaction.reconciliation;

import com.lcsalvess.dovaryn.entity.operations.ExecutionTrigger;
import com.lcsalvess.dovaryn.entity.operations.JobName;
import com.lcsalvess.dovaryn.service.operations.JobExecutionRecorder;
import com.lcsalvess.dovaryn.service.transaction.reconciliation.metrics.BalanceReconciliationMetrics;
import com.lcsalvess.dovaryn.util.time.AppTimeZone;
import java.util.OptionalLong;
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
  private final JobExecutionRecorder jobExecutionRecorder;

  public BalanceReconciliationJob(
      BalanceReconciliationService balanceReconciliationService,
      BalanceReconciliationMetrics balanceReconciliationMetrics,
      JobExecutionRecorder jobExecutionRecorder
  ) {
    this.balanceReconciliationService = balanceReconciliationService;
    this.balanceReconciliationMetrics = balanceReconciliationMetrics;
    this.jobExecutionRecorder = jobExecutionRecorder;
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
      reconcile(ExecutionTrigger.SCHEDULED);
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
  public int reconcile(ExecutionTrigger trigger) {
    return balanceReconciliationMetrics.recordExecution(
        () -> performReconciliation(trigger)
    );
  }

  private int performReconciliation(ExecutionTrigger trigger) {
    OptionalLong executionId = jobExecutionRecorder.start(
        JobName.BALANCE_RECONCILIATION,
        trigger
    );

    BalanceReconciliationResult result;

    try {
      result = balanceReconciliationService.reconcile();
    } catch (RuntimeException ex) {
      jobExecutionRecorder.fail(executionId, ex);
      throw ex;
    }

    if (!result.hasDiscrepancies()) {
      log.info("Balance reconciliation completed: no mismatches found.");

      jobExecutionRecorder.succeedReconciliation(executionId, result);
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

    jobExecutionRecorder.succeedReconciliation(executionId, result);
    balanceReconciliationMetrics.recordSuccess(result);

    return result.affectedAccountCount();
  }
}
