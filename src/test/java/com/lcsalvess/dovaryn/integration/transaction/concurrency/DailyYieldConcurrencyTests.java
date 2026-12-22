package com.lcsalvess.dovaryn.integration.transaction.concurrency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.entity.account.SavingsAccount;
import com.lcsalvess.dovaryn.entity.transaction.Transaction;
import com.lcsalvess.dovaryn.entity.transaction.TransactionType;
import com.lcsalvess.dovaryn.integration.transaction.concurrency.support.AbstractTransactionConcurrencyTest;
import com.lcsalvess.dovaryn.repository.specification.TransactionSpecifications;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldProcessingResult;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldService;
import com.lcsalvess.dovaryn.support.concurrency.ConcurrentTestSupport;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@DisplayName("Daily yield concurrency")
class DailyYieldConcurrencyTests
    extends AbstractTransactionConcurrencyTest {

  @Autowired
  private DailyYieldService dailyYieldService;

  @Test
  @DisplayName("Should apply daily yield only once when requests are concurrent")
  void shouldApplyDailyYieldOnlyOnceWhenRequestsAreConcurrent()
      throws Exception {

    LocalDate referenceDate = LocalDate.now(clock);
    SavingsAccount account = createSavingsAccount("1000.00");

    transactionRepository.saveAndFlush(
        Transaction.create(
            TransactionType.DEPOSIT,
            new BigDecimal("1000.00"),
            atSaoPaulo(referenceDate.minusDays(1), 12, 0),
            account,
            testUser,
            new BigDecimal("1000.00")
        )
    );

    List<Boolean> results = ConcurrentTestSupport.runConcurrently(
        List.of(
            processDailyYield(account, referenceDate),
            processDailyYield(account, referenceDate)
        ),
        CONCURRENCY_TIMEOUT
    );

    assertEquals(1, countSucceeded(results));
    assertBalance("1000.17", account);
    assertEquals(1, countTransactions(account, TransactionType.YIELD));

    SavingsAccount persisted = (SavingsAccount)
        accountRepository.findById(account.getId())
            .orElseThrow();

    assertEquals(referenceDate, persisted.getLastYieldDate());
    assertEquals(referenceDate, persisted.getLastYieldProcessedDate());

    List<Transaction> yieldTransactions = transactionRepository.findAll(
        TransactionSpecifications.byAccountAndFilters(
            account.getId(),
            TransactionType.YIELD,
            null,
            null
        )
    );

    assertEquals(1, yieldTransactions.size());

    Transaction yieldTransaction = yieldTransactions.getFirst();

    assertEquals(referenceDate, yieldTransaction.getYieldDate());
    assertNull(yieldTransaction.getPerformedBy());
    assertTrue(yieldTransaction.isPerformedBySystem());
  }

  private Callable<Boolean> processDailyYield(
      SavingsAccount account,
      LocalDate referenceDate
  ) {
    return () -> dailyYieldService.processDailyYieldForDate(
        account.getAccountNumber(),
        account.getDigit(),
        referenceDate
    ) == DailyYieldProcessingResult.APPLIED;
  }
}
