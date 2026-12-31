package com.lcsalvess.dovaryn.integration.transaction.reconciliation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.dto.request.transaction.AccountOperationRequestDto;
import com.lcsalvess.dovaryn.dto.request.transaction.TransferRequestDto;
import com.lcsalvess.dovaryn.entity.account.Account;
import com.lcsalvess.dovaryn.entity.account.CheckingAccount;
import com.lcsalvess.dovaryn.entity.operations.ExecutionTrigger;
import com.lcsalvess.dovaryn.entity.operations.JobName;
import com.lcsalvess.dovaryn.integration.transaction.support.AbstractTransactionIntegrationTest;
import com.lcsalvess.dovaryn.repository.operations.ReconciliationFindingRow;
import com.lcsalvess.dovaryn.repository.transaction.reconciliation.BalanceReconciliationRepository;
import com.lcsalvess.dovaryn.service.operations.JobExecutionOperation;
import com.lcsalvess.dovaryn.service.transaction.TransactionService;
import com.lcsalvess.dovaryn.service.transaction.reconciliation.BalanceReconciliationJob;
import com.lcsalvess.dovaryn.support.cleanup.LedgerTestCleaner;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@DisplayName("Balance reconciliation integration")
class BalanceReconciliationTests
    extends AbstractTransactionIntegrationTest {

  @Autowired
  private BalanceReconciliationRepository balanceReconciliationRepository;

  @Autowired
  private LedgerTestCleaner ledgerTestCleaner;

  @Autowired
  private TransactionService transactionService;

  @Autowired
  private BalanceReconciliationJob balanceReconciliationJob;

  @Autowired
  private JdbcTemplate jdbcTemplate;

  @Autowired
  private JobExecutionOperation jobExecutionOperation;

  @Autowired
  private PlatformTransactionManager transactionManager;

  @Test
  @DisplayName("Should record the balance after each operation and reconcile")
  void shouldRecordBalanceAfterEachOperation() {

    CheckingAccount source = createCheckingAccount("0.00");
    CheckingAccount destination = createCheckingAccount("0.00");

    transactionService.deposit(operation(source, "100.00"));
    transactionService.withdraw(operation(source, "30.00"));
    transactionService.transfer(
        new TransferRequestDto(
            source.getAccountNumber(),
            source.getDigit(),
            destination.getAccountNumber(),
            destination.getDigit(),
            new BigDecimal("20.00")
        )
    );

    assertSnapshots(source, "100.00", "70.00", "50.00");
    assertSnapshots(destination, "20.00");

    assertEquals(
        0,
        balanceReconciliationJob.reconcile(ExecutionTrigger.SCHEDULED),
        "A consistent ledger must not produce mismatches."
    );

    assertTrue(
        balanceReconciliationRepository.findBalanceChainBreaks().isEmpty(),
        "A consistent ledger must not contain balance chain breaks."
    );
  }

  @Test
  @DisplayName("Should report an account whose balance diverges from the ledger")
  void shouldReportDivergingAccount() {

    CheckingAccount account = createCheckingAccount("0.00");

    transactionService.deposit(operation(account, "100.00"));

    jdbcTemplate.update(
        "UPDATE accounts SET balance = balance + 1 WHERE id = ?",
        account.getId()
    );

    assertEquals(1, balanceReconciliationJob.reconcile(ExecutionTrigger.SCHEDULED));
  }

  @Test
  @DisplayName(
      "Should detect a broken historical chain when the final balance "
          + "matches the last snapshot"
  )
  void shouldDetectBrokenHistoricalChainWhenFinalBalanceMatchesLastSnapshot() {

    CheckingAccount account = createCheckingAccount("0.00");

    transactionService.deposit(operation(account, "100.00"));
    transactionService.withdraw(operation(account, "30.00"));
    transactionService.deposit(operation(account, "10.00"));

    // Corrupt the intermediate snapshot without changing the account balance
    // or the final transaction snapshot.
    ledgerTestCleaner.updateTransactions(
        """
        UPDATE transactions
        SET balance_after = 69.00
        WHERE id = (
            SELECT id
            FROM transactions
            WHERE account_id = ?
            ORDER BY id
            OFFSET 1 LIMIT 1
        )
        """,
        account.getId()
    );

    assertBalance("80.00", account);

    assertTrue(
        balanceReconciliationRepository.findBalanceMismatches().isEmpty(),
        "The current balance must still match the last transaction snapshot."
    );

    assertEquals(
        1,
        balanceReconciliationJob.reconcile(ExecutionTrigger.SCHEDULED),
        "Reconciliation must detect a broken intermediate snapshot "
            + "even when the current balance matches the last snapshot."
    );
  }

  @Test
  @DisplayName("Should detect a corrupted first transaction snapshot against zero")
  void shouldDetectCorruptedFirstTransactionSnapshot() {

    CheckingAccount account = createCheckingAccount("0.00");

    transactionService.deposit(operation(account, "100.00"));
    transactionService.withdraw(operation(account, "30.00"));

    Long firstTransactionId = jdbcTemplate.queryForObject(
        """
        SELECT id
        FROM transactions
        WHERE account_id = ?
        ORDER BY id
        LIMIT 1
        """,
        Long.class,
        account.getId()
    );

    ledgerTestCleaner.updateTransactions(
        "UPDATE transactions SET balance_after = 99.00 WHERE id = ?",
        firstTransactionId
    );

    assertBalance("70.00", account);

    assertTrue(
        balanceReconciliationRepository.findBalanceMismatches().isEmpty(),
        "The current balance must still match the last snapshot."
    );

    var firstBreak = balanceReconciliationRepository.findBalanceChainBreaks()
        .stream()
        .filter(chainBreak ->
            chainBreak.getAccountId().equals(account.getId()))
        .findFirst()
        .orElseThrow(() ->
            new AssertionError("The broken chain should be detected."));

    assertEquals(
        firstTransactionId,
        firstBreak.getTransactionId(),
        "The first transaction must be validated against an opening balance "
            + "of zero."
    );

    assertEquals(1, balanceReconciliationJob.reconcile(ExecutionTrigger.SCHEDULED));
  }

  @Test
  @DisplayName("Should persist the execution and its findings")
  void shouldPersistExecutionAndFindings() {

    CheckingAccount account = createCheckingAccount("0.00");

    transactionService.deposit(operation(account, "100.00"));

    jdbcTemplate.update(
        "UPDATE accounts SET balance = balance + 1 WHERE id = ?",
        account.getId()
    );

    balanceReconciliationJob.reconcile(ExecutionTrigger.STARTUP);

    Map<String, Object> execution = jdbcTemplate.queryForMap(
        """
        SELECT id, execution_trigger, status, processed_count, affected_count
        FROM operations.job_executions
        WHERE job_name = 'BALANCE_RECONCILIATION'
        ORDER BY id DESC
        LIMIT 1
        """
    );

    assertEquals("STARTUP", execution.get("execution_trigger"));
    assertEquals("SUCCEEDED", execution.get("status"));
    assertEquals(1, execution.get("processed_count"));
    assertEquals(1, execution.get("affected_count"));

    assertEquals(
        account.getId(),
        jdbcTemplate.queryForObject(
            """
            SELECT account_id
            FROM operations.reconciliation_findings
            WHERE execution_id = ?
            """,
            Long.class,
            execution.get("id")
        )
    );
  }

  @Test
  @DisplayName("Database should assign finished_at using its own clock")
  void shouldAssignFinishedAtUsingDatabaseClock() {

    long executionId = startExecution();

    OffsetDateTime before = Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT clock_timestamp()",
            OffsetDateTime.class
        )
    );

    jdbcTemplate.update(
        """
        UPDATE operations.job_executions
        SET status = 'SUCCEEDED',
            finished_at = TIMESTAMPTZ '2000-01-01 00:00:00+00'
        WHERE id = ?
        """,
        executionId
    );

    OffsetDateTime finishedAt = Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT finished_at FROM operations.job_executions WHERE id = ?",
            OffsetDateTime.class,
            executionId
        )
    );

    OffsetDateTime after = Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT clock_timestamp()",
            OffsetDateTime.class
        )
    );

    assertTrue(
        !finishedAt.isBefore(before) && !finishedAt.isAfter(after),
        "finished_at must be generated by the database clock, ignoring "
            + "the timestamp supplied by the caller."
    );
  }

  @Test
  @DisplayName("Database should reject updates to a finished execution")
  void shouldRejectUpdateOfFinishedExecution() {

    long executionId = startExecution();

    jobExecutionOperation.succeedReconciliation(executionId, 0, List.of());

    assertThrows(
        DataAccessException.class,
        () -> jdbcTemplate.update(
            """
            UPDATE operations.job_executions
            SET affected_count = 99
            WHERE id = ?
            """,
            executionId
        )
    );

    assertEquals("SUCCEEDED", statusOf(executionId));
  }

  @Test
  @DisplayName("Should record a successful execution without findings")
  void shouldRecordExecutionWithoutFindings() {

    createCheckingAccount("0.00");

    balanceReconciliationJob.reconcile(ExecutionTrigger.SCHEDULED);

    Map<String, Object> execution = jdbcTemplate.queryForMap(
        """
        SELECT status, processed_count, affected_count
        FROM operations.job_executions
        WHERE job_name = 'BALANCE_RECONCILIATION'
        ORDER BY id DESC
        LIMIT 1
        """
    );

    assertEquals("SUCCEEDED", execution.get("status"));
    assertEquals(1, execution.get("processed_count"));
    assertEquals(0, execution.get("affected_count"));
    assertEquals(0, countFindings());
  }

  @Test
  @DisplayName("Should roll back all findings when one of them cannot be stored")
  void shouldRollBackFindingsOnFailure() {

    CheckingAccount account = createCheckingAccount("0.00");
    long executionId = startExecution();

    List<ReconciliationFindingRow> findings = List.of(
        new ReconciliationFindingRow(account.getId(), true, null),
        new ReconciliationFindingRow(-1L, true, null)
    );

    assertThrows(
        DataAccessException.class,
        () -> jobExecutionOperation.succeedReconciliation(executionId, 1, findings)
    );

    assertEquals("RUNNING", statusOf(executionId));
    assertEquals(0, countFindings());
  }

  @Test
  @DisplayName("Should mark a running execution as failed")
  void shouldFailRunningExecution() {

    long executionId = startExecution();

    jobExecutionOperation.fail(executionId, "IllegalStateException");

    Map<String, Object> execution = jdbcTemplate.queryForMap(
        """
        SELECT status, error_type
        FROM operations.job_executions
        WHERE id = ?
        """,
        executionId
    );

    assertEquals("FAILED", execution.get("status"));
    assertEquals("IllegalStateException", execution.get("error_type"));
  }

  @Test
  @DisplayName("Should reject a second completion of the same execution")
  void shouldRejectSecondCompletion() {

    long executionId = startExecution();

    jobExecutionOperation.succeedReconciliation(executionId, 0, List.of());

    assertThrows(
        IllegalStateException.class,
        () -> jobExecutionOperation.fail(executionId, "IllegalStateException")
    );

    assertEquals("SUCCEEDED", statusOf(executionId));
  }

  @Test
  @DisplayName("Should mark a running execution as abandoned")
  void shouldAbandonRunningExecution() {

    long executionId = startExecution();

    jobExecutionOperation.abandonRunning();

    assertEquals("ABANDONED", statusOf(executionId));
  }

  @Test
  @DisplayName("Should find the most recent successful execution")
  void shouldFindLastSuccessfulExecution() {

    insertFinished("SUCCEEDED", 10);
    long latestSuccess = insertFinished("SUCCEEDED", 2);
    insertFinished("ABANDONED", 1);

    OffsetDateTime expectedFinishedAt = Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT finished_at FROM operations.job_executions WHERE id = ?",
            OffsetDateTime.class,
            latestSuccess
        )
    );

    var lastSuccessful = jobExecutionOperation.findLastSuccessful(
        JobName.BALANCE_RECONCILIATION
    );

    assertTrue(lastSuccessful.isPresent());
    assertEquals(expectedFinishedAt.toInstant(), lastSuccessful.get().finishedAt());
    assertEquals(0, lastSuccessful.get().affectedCount());
  }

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

  private long insertFinished(String status, int daysAgo) {

    // Historical fixtures are inserted directly because normal completion
    // timestamps are intentionally generated by the database trigger.
    return jdbcTemplate.queryForObject(
        """
        INSERT INTO operations.job_executions (job_name, status, finished_at)
        VALUES (
            'BALANCE_RECONCILIATION',
            ?,
            CURRENT_TIMESTAMP - make_interval(days => ?)
        )
        RETURNING id
        """,
        Long.class,
        status,
        daysAgo
    );
  }

  private void backdateFinishedAt(long executionId) {

    String disableGuardTrigger = Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            """
            SELECT format(
                'ALTER TABLE operations.job_executions DISABLE TRIGGER %I',
                t.tgname
            )
            FROM pg_catalog.pg_trigger t
            WHERE t.tgrelid = 'operations.job_executions'::regclass
              AND t.tgfoid =
                  'operations.job_executions_guard_update()'::regprocedure
              AND NOT t.tgisinternal
            """,
            String.class
        ),
        "The job execution update guard trigger must exist."
    );

    String enableGuardTrigger = disableGuardTrigger.replace(
        " DISABLE TRIGGER ",
        " ENABLE TRIGGER "
    );

    new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
      jdbcTemplate.execute(disableGuardTrigger);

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
        jdbcTemplate.execute(enableGuardTrigger);
      }
    });
  }

  private long startExecution() {

    return jobExecutionOperation.start(
        JobName.BALANCE_RECONCILIATION,
        ExecutionTrigger.SCHEDULED
    );
  }

  private String statusOf(long executionId) {

    return jdbcTemplate.queryForObject(
        "SELECT status FROM operations.job_executions WHERE id = ?",
        String.class,
        executionId
    );
  }

  private int countFindings() {

    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM operations.reconciliation_findings",
        Integer.class
    );
  }

  // ---------------------------------------------------------------------
  // Fixtures and assertions
  // ---------------------------------------------------------------------

  private AccountOperationRequestDto operation(
      Account account,
      String amount
  ) {

    return new AccountOperationRequestDto(
        account.getAccountNumber(),
        account.getDigit(),
        new BigDecimal(amount)
    );
  }

  private void assertSnapshots(Account account, String... expected) {

    List<BigDecimal> actual = jdbcTemplate.queryForList(
        """
        SELECT balance_after
        FROM transactions
        WHERE account_id = ?
        ORDER BY id
        """,
        BigDecimal.class,
        account.getId()
    );

    assertEquals(expected.length, actual.size());

    for (int i = 0; i < expected.length; i++) {
      assertEquals(
          0,
          new BigDecimal(expected[i]).compareTo(actual.get(i)),
          "Unexpected balance_after at position " + i
              + ": " + actual.get(i)
      );
    }
  }
}
