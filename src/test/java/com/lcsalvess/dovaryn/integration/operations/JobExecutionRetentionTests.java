package com.lcsalvess.dovaryn.integration.operations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lcsalvess.dovaryn.entity.account.CheckingAccount;
import com.lcsalvess.dovaryn.integration.operations.support.AbstractJobExecutionIntegrationTest;
import com.lcsalvess.dovaryn.repository.operations.ReconciliationFindingRow;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@DisplayName("Job execution retention integration")
class JobExecutionRetentionTests extends AbstractJobExecutionIntegrationTest {

  private static final String DISABLE_GUARD_TRIGGER_SQL =
      """
      DO $$
      DECLARE
          guard_trigger_name name;
      BEGIN
          SELECT t.tgname
          INTO STRICT guard_trigger_name
          FROM pg_catalog.pg_trigger t
          WHERE t.tgrelid = 'operations.job_executions'::regclass
            AND t.tgfoid =
                'operations.job_executions_guard_update()'::regprocedure
            AND NOT t.tgisinternal;

          EXECUTE format(
              'ALTER TABLE operations.job_executions DISABLE TRIGGER %I',
              guard_trigger_name
          );
      END;
      $$;
      """;

  private static final String ENABLE_GUARD_TRIGGER_SQL =
      """
      DO $$
      DECLARE
          guard_trigger_name name;
      BEGIN
          SELECT t.tgname
          INTO STRICT guard_trigger_name
          FROM pg_catalog.pg_trigger t
          WHERE t.tgrelid = 'operations.job_executions'::regclass
            AND t.tgfoid =
                'operations.job_executions_guard_update()'::regprocedure
            AND NOT t.tgisinternal;

          EXECUTE format(
              'ALTER TABLE operations.job_executions ENABLE TRIGGER %I',
              guard_trigger_name
          );
      END;
      $$;
      """;

  @Autowired
  private PlatformTransactionManager transactionManager;

  @Test
  @DisplayName("Should delete expired history but keep the last successful execution")
  void shouldDeleteExpiredHistory() {

    CheckingAccount account = createCheckingAccount("0.00");

    // Create the execution through its normal lifecycle so the finding guard
    // validates that the finding belongs to a running reconciliation.
    long olderSuccess = startExecution();

    jobExecutionOperation.succeedReconciliation(
        olderSuccess,
        1,
        List.of(new ReconciliationFindingRow(account.getId(), true, null))
    );

    // Age the historical fixture without changing the production lifecycle
    // trigger. The trigger is disabled only for this test-data adjustment.
    backdateFinishedAt(olderSuccess);

    long lastSuccess = insertFinished("SUCCEEDED", 30);
    long recent = insertFinished("ABANDONED", 1);

    int deleted = jobExecutionOperation.deleteExpired(Duration.ofDays(14));

    assertEquals(1, deleted);

    assertEquals(
        List.of(lastSuccess, recent),
        jdbcTemplate.queryForList(
            "SELECT id FROM operations.job_executions ORDER BY id",
            Long.class
        )
    );

    assertEquals(
        0,
        jdbcTemplate.queryForObject(
            """
            SELECT COUNT(*)
            FROM operations.reconciliation_findings
            WHERE execution_id = ?
            """,
            Integer.class,
            olderSuccess
        )
    );
  }

  @Test
  @DisplayName("Database should reject a retention period shorter than 14 days")
  void shouldRejectRetentionBelowMinimum() {

    assertThrows(
        DataAccessException.class,
        () -> jobExecutionOperation.deleteExpired(Duration.ofDays(13))
    );
  }

  @Test
  @DisplayName("Database should reject deletion of a recent execution")
  void shouldRejectDeletionOfRecentExecution() {

    long executionId = insertFinished("ABANDONED", 13);

    assertThrows(
        DataAccessException.class,
        () -> jdbcTemplate.update(
            "DELETE FROM operations.job_executions WHERE id = ?",
            executionId
        )
    );

    assertEquals("ABANDONED", statusOf(executionId));
  }

  private void backdateFinishedAt(long executionId) {

    new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
      jdbcTemplate.execute(DISABLE_GUARD_TRIGGER_SQL);

      try {
        int updated = jdbcTemplate.update(
            """
            UPDATE operations.job_executions
            SET finished_at = CURRENT_TIMESTAMP - make_interval(days => ?)
            WHERE id = ?
              AND status <> 'RUNNING'
            """,
            40,
            executionId
        );

        assertEquals(
            1,
            updated,
            "The historical execution must exist and already be finished."
        );
      } finally {
        jdbcTemplate.execute(ENABLE_GUARD_TRIGGER_SQL);
      }
    });
  }
}
