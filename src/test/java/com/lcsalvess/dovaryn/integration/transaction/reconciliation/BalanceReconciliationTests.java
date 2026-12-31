package com.lcsalvess.dovaryn.integration.transaction.reconciliation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.dto.request.transaction.AccountOperationRequestDto;
import com.lcsalvess.dovaryn.dto.request.transaction.TransferRequestDto;
import com.lcsalvess.dovaryn.entity.account.Account;
import com.lcsalvess.dovaryn.entity.account.CheckingAccount;
import com.lcsalvess.dovaryn.entity.operations.ExecutionTrigger;
import com.lcsalvess.dovaryn.integration.transaction.support.AbstractTransactionIntegrationTest;
import com.lcsalvess.dovaryn.repository.transaction.reconciliation.BalanceReconciliationRepository;
import com.lcsalvess.dovaryn.service.transaction.TransactionService;
import com.lcsalvess.dovaryn.service.transaction.reconciliation.BalanceReconciliationJob;
import com.lcsalvess.dovaryn.support.cleanup.LedgerTestCleaner;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

@DisplayName("Balance reconciliation integration")
class BalanceReconciliationTests extends AbstractTransactionIntegrationTest {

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

  private int countFindings() {

    return Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM operations.reconciliation_findings",
            Integer.class
        )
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
