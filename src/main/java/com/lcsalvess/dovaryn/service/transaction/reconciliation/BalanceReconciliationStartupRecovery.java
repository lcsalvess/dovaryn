package com.lcsalvess.dovaryn.service.transaction.reconciliation;

import com.lcsalvess.dovaryn.entity.operations.ExecutionTrigger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

/**
 * Performs startup recovery for account balance reconciliation.
 *
 * <p>Runs an initial reconciliation after application startup and retries
 * failed executions before relying on the next scheduled run.
 */
@Component
@Profile("!test")
public class BalanceReconciliationStartupRecovery {

  private static final Logger log =
      LoggerFactory.getLogger(BalanceReconciliationStartupRecovery.class);

  private static final int MAX_ATTEMPTS = 3;

  private static final long[] RETRY_DELAYS_MILLIS = {
      1_000L,
      5_000L
  };

  private final BalanceReconciliationJob balanceReconciliationJob;
  private final TaskExecutor startupRecoveryExecutor;

  public BalanceReconciliationStartupRecovery(
      BalanceReconciliationJob balanceReconciliationJob,
      @Qualifier("startupRecoveryExecutor")
      TaskExecutor startupRecoveryExecutor
  ) {
    this.balanceReconciliationJob = balanceReconciliationJob;
    this.startupRecoveryExecutor = startupRecoveryExecutor;
  }

  /**
   * Submits the initial balance reconciliation task after the application is ready.
   *
   * <p>Scheduling failures are logged without interrupting application startup.
   */
  @EventListener(ApplicationReadyEvent.class)
  public void onApplicationReady() {
    try {
      startupRecoveryExecutor.execute(this::reconcileWithRetries);
    } catch (RuntimeException ex) {
      log.error(
          "Could not schedule startup balance reconciliation. exceptionType={}",
          ex.getClass().getSimpleName()
      );
    }
  }

  void reconcileWithRetries() {
    for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
      try {
        int affectedAccounts = balanceReconciliationJob.reconcile(
            ExecutionTrigger.STARTUP
        );

        log.info(
            "Startup balance reconciliation completed: "
                + "affectedAccounts={}",
            affectedAccounts
        );

        return;
      } catch (RuntimeException ex) {
        if (attempt == MAX_ATTEMPTS) {
          log.error(
              "Startup balance reconciliation failed after "
                  + "{} attempts. The next scheduled run "
                  + "may retry. exceptionType={}",
              MAX_ATTEMPTS,
              ex.getClass().getSimpleName()
          );
          // Execution ends naturally after the final attempt.
        } else {
          long delayMillis = RETRY_DELAYS_MILLIS[attempt - 1];

          log.warn(
              "Startup balance reconciliation attempt {} of {} "
                  + "failed. Retrying in {} ms. exceptionType={}",
              attempt,
              MAX_ATTEMPTS,
              delayMillis,
              ex.getClass().getSimpleName()
          );

          if (!waitBeforeRetry(delayMillis)) {
            return;
          }
        }
      }
    }
  }

  protected boolean waitBeforeRetry(long delayMillis) {
    try {
      Thread.sleep(delayMillis);
      return true;
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      log.warn(
          "Startup balance reconciliation retries were interrupted."
      );
      return false;
    }
  }
}
