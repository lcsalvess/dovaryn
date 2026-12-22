package com.lcsalvess.dovaryn.integration.transaction.yield;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lcsalvess.dovaryn.entity.account.SavingsAccount;
import com.lcsalvess.dovaryn.entity.transaction.Transaction;
import com.lcsalvess.dovaryn.entity.transaction.TransactionType;
import com.lcsalvess.dovaryn.integration.transaction.support.AbstractTransactionIntegrationTest;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldProcessingResult;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldService;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

@DisplayName("Daily yield processing integration")
class DailyYieldProcessingIntegrationTests
    extends AbstractTransactionIntegrationTest {

  @Autowired
  private DailyYieldService dailyYieldService;

  @Autowired
  private EntityManager entityManager;

  @Autowired
  private JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName("Should recover pending dates and compound daily yields correctly")
  void shouldRecoverPendingDatesAndCompoundYieldsCorrectly() {

    SavingsAccount account = createSavingsAccount("1000.00");

    LocalDate today = LocalDate.now(clock);
    LocalDate lastProcessedDate = today.minusDays(3);

    setYieldProcessingDates(
        account,
        lastProcessedDate,
        lastProcessedDate
    );

    SavingsAccount persistedAccount = (SavingsAccount)
        accountRepository.findById(account.getId())
            .orElseThrow();

    transactionRepository.saveAndFlush(
        Transaction.create(
            TransactionType.DEPOSIT,
            new BigDecimal("1000.00"),
            atSaoPaulo(lastProcessedDate.minusDays(1), 12, 0),
            persistedAccount,
            testUser,
            new BigDecimal("1000.00")
        )
    );

    // Process the first pending date.
    LocalDate firstDate = lastProcessedDate.plusDays(1);

    DailyYieldProcessingResult firstResult =
        dailyYieldService.processDailyYieldForDate(
            account.getAccountNumber(),
            account.getDigit(),
            firstDate
        );

    assertEquals(DailyYieldProcessingResult.APPLIED, firstResult);

    // Simulate a restart by clearing the persistence context.
    entityManager.clear();

    SavingsAccount checkpointedAccount = (SavingsAccount)
        accountRepository.findById(account.getId())
            .orElseThrow();

    assertEquals(
        firstDate,
        checkpointedAccount.getLastYieldProcessedDate(),
        "The first processed date must survive a persistence-context reset."
    );

    // Resume from the next pending date.
    for (LocalDate referenceDate = firstDate.plusDays(1);
         !referenceDate.isAfter(today);
         referenceDate = referenceDate.plusDays(1)
    ) {
      DailyYieldProcessingResult result =
          dailyYieldService.processDailyYieldForDate(
              account.getAccountNumber(),
              account.getDigit(),
              referenceDate
          );

      assertEquals(
          DailyYieldProcessingResult.APPLIED,
          result,
          "Expected recovery to resume successfully for " + referenceDate
      );
    }

    assertBalance("1000.51", account);
    assertEquals(3, countTransactions(account, TransactionType.YIELD));

    SavingsAccount recoveredAccount = (SavingsAccount)
        accountRepository.findById(account.getId())
            .orElseThrow();

    assertEquals(today, recoveredAccount.getLastYieldDate());
    assertEquals(today, recoveredAccount.getLastYieldProcessedDate());
  }

  // ---------------------------------------------------------------------
  // Fixtures
  // ---------------------------------------------------------------------

  private void setYieldProcessingDates(
      SavingsAccount account,
      LocalDate lastYieldDate,
      LocalDate lastProcessedDate
  ) {
    int updatedRows = jdbcTemplate.update(
        """
        UPDATE savings_accounts
        SET last_yield_date = ?,
            last_yield_processed_date = ?
        WHERE id = ?
        """,
        lastYieldDate,
        lastProcessedDate,
        account.getId()
    );

    assertEquals(
        1,
        updatedRows,
        "Exactly one savings account should be updated."
    );

    entityManager.clear();
  }
}
