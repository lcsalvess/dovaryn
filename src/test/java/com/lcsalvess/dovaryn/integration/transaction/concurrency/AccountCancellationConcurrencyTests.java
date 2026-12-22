package com.lcsalvess.dovaryn.integration.transaction.concurrency;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lcsalvess.dovaryn.dto.request.transaction.AccountOperationRequestDto;
import com.lcsalvess.dovaryn.entity.account.Account;
import com.lcsalvess.dovaryn.entity.account.AccountStatus;
import com.lcsalvess.dovaryn.entity.account.CheckingAccount;
import com.lcsalvess.dovaryn.entity.transaction.TransactionType;
import com.lcsalvess.dovaryn.exception.account.AccountHasBalanceException;
import com.lcsalvess.dovaryn.exception.account.AccountIsNotActiveException;
import com.lcsalvess.dovaryn.integration.transaction.concurrency.support.AbstractTransactionConcurrencyTest;
import com.lcsalvess.dovaryn.service.account.AccountService;
import com.lcsalvess.dovaryn.service.transaction.TransactionService;
import com.lcsalvess.dovaryn.support.concurrency.ConcurrentTestSupport;
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@DisplayName("Account cancellation concurrency")
class AccountCancellationConcurrencyTests
    extends AbstractTransactionConcurrencyTest {

  @Autowired
  private TransactionService transactionService;

  @Autowired
  private AccountService accountService;

  @Test
  @DisplayName("Should preserve account state when cancellation races with deposit")
  void shouldPreserveAccountStateWhenCancellationRacesWithDeposit()
      throws Exception {

    CheckingAccount account = createCheckingAccount("0.00");

    List<Boolean> results = ConcurrentTestSupport.runConcurrently(
        List.of(
            deposit(account),
            cancel(account)
        ),
        CONCURRENCY_TIMEOUT
    );

    assertEquals(1, countSucceeded(results));

    Account persisted = accountRepository.findById(account.getId())
        .orElseThrow();

    if (persisted.getStatus() == AccountStatus.CANCELLED) {
      assertBalance("0.00", account);
      assertEquals(0, countTransactions(account, TransactionType.DEPOSIT));
    } else {
      assertBalance("100.00", account);
      assertEquals(1, countTransactions(account, TransactionType.DEPOSIT));
    }
  }

  // ---------------------------------------------------------------------
  // Concurrent operations
  // ---------------------------------------------------------------------

  private Callable<Boolean> deposit(Account account) {
    return () -> {
      try {
        transactionService.deposit(
            new AccountOperationRequestDto(
                account.getAccountNumber(),
                account.getDigit(),
                new BigDecimal("100.00")
            )
        );

        return true;
      } catch (AccountIsNotActiveException ex) {
        return false;
      }
    };
  }

  private Callable<Boolean> cancel(Account account) {
    return () -> {
      try {
        accountService.cancel(
            account.getAccountNumber(),
            account.getDigit()
        );

        return true;
      } catch (AccountHasBalanceException ex) {
        return false;
      }
    };
  }
}
