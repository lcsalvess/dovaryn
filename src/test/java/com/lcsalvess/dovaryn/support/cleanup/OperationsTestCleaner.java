package com.lcsalvess.dovaryn.support.cleanup;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Removes the job history, which references accounts and transactions.
 *
 * <p>Recent executions are protected by a retention trigger, so it is
 * disabled and re-enabled within the same transaction. Findings are removed
 * by the cascade. This component is only available on the test classpath.
 */
@Component
public class OperationsTestCleaner {

  private static final String RETENTION_TRIGGER =
      "trg_job_executions_retention_floor";

  private final JdbcTemplate jdbcTemplate;
  private final TransactionTemplate transactionTemplate;

  public OperationsTestCleaner(
      JdbcTemplate jdbcTemplate,
      PlatformTransactionManager transactionManager
  ) {
    this.jdbcTemplate = jdbcTemplate;
    this.transactionTemplate = new TransactionTemplate(transactionManager);
  }

  public void deleteJobHistory() {
    transactionTemplate.executeWithoutResult(status -> {
      jdbcTemplate.execute(
          "ALTER TABLE operations.job_executions DISABLE TRIGGER "
              + RETENTION_TRIGGER
      );
      jdbcTemplate.update("DELETE FROM operations.job_executions");
      jdbcTemplate.execute(
          "ALTER TABLE operations.job_executions ENABLE TRIGGER "
              + RETENTION_TRIGGER
      );
    });
  }
}
