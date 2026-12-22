package com.lcsalvess.dovaryn.integration.transaction.concurrency;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lcsalvess.dovaryn.dto.request.transaction.AccountOperationRequestDto;
import com.lcsalvess.dovaryn.entity.account.Account;
import com.lcsalvess.dovaryn.entity.account.CheckingAccount;
import com.lcsalvess.dovaryn.entity.transaction.TransactionType;
import com.lcsalvess.dovaryn.exception.account.AccountIsNotActiveException;
import com.lcsalvess.dovaryn.exception.transaction.InsufficientBalanceException;
import com.lcsalvess.dovaryn.integration.transaction.concurrency.support.AbstractTransactionConcurrencyTest;
import com.lcsalvess.dovaryn.service.transaction.TransactionService;
import com.lcsalvess.dovaryn.support.concurrency.ConcurrentTestSupport;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@DisplayName("Transaction balance concurrency")
class TransactionBalanceConcurrencyTests
    extends AbstractTransactionConcurrencyTest {

  @Autowired
  private TransactionService transactionService;

  @Test
  @DisplayName("Should prevent two withdrawals from overdrawing the account")
  void shouldPreventConcurrentWithdrawalsFromOverdrawingAccount()
      throws Exception {

    CheckingAccount account = createCheckingAccount("1000.00");

    List<Boolean> results = ConcurrentTestSupport.runConcurrently(
        List.of(
            withdrawal(account, "700.00"),
            withdrawal(account, "700.00")
        ),
        CONCURRENCY_TIMEOUT
    );

    assertEquals(1, countSucceeded(results));
    assertBalance("300.00", account);
    assertEquals(1, countTransactions(account, TransactionType.WITHDRAWAL));
  }

  @Test
  @DisplayName("Should allow only as many withdrawals as the balance supports")
  void shouldAllowOnlyAsManyWithdrawalsAsBalanceSupports()
      throws Exception {

    CheckingAccount account = createCheckingAccount("1000.00");

    List<Boolean> results = ConcurrentTestSupport.runConcurrently(
        repeat(THREADS, () -> withdrawal(account, "200.00")),
        CONCURRENCY_TIMEOUT
    );

    assertEquals(5, countSucceeded(results));
    assertBalance("0.00", account);
    assertEquals(5, countTransactions(account, TransactionType.WITHDRAWAL));
  }

  @Test
  @DisplayName("Should not lose any deposit")
  void shouldNotLoseAnyDeposit() throws Exception {

    CheckingAccount account = createCheckingAccount("0.00");

    List<Boolean> results = ConcurrentTestSupport.runConcurrently(
        repeat(THREADS, () -> deposit(account, "50.00")),
        CONCURRENCY_TIMEOUT
    );

    assertEquals(THREADS, countSucceeded(results));
    assertBalance("500.00", account);
    assertEquals(THREADS, countTransactions(account, TransactionType.DEPOSIT));
  }

  @Test
  @DisplayName("Should keep balance consistent with mixed deposits and withdrawals")
  void shouldKeepBalanceConsistentWithMixedOperations() throws Exception {

    CheckingAccount account = createCheckingAccount("1000.00");

    List<Callable<Boolean>> tasks = new ArrayList<>();
    tasks.addAll(repeat(THREADS / 2, () -> deposit(account, "200.00")));
    tasks.addAll(repeat(THREADS / 2, () -> withdrawal(account, "200.00")));

    List<Boolean> results = ConcurrentTestSupport.runConcurrently(
        tasks,
        CONCURRENCY_TIMEOUT
    );

    assertEquals(THREADS, countSucceeded(results));
    assertBalance("1000.00", account);
    assertEquals(
        THREADS / 2,
        countTransactions(account, TransactionType.DEPOSIT)
    );
    assertEquals(
        THREADS / 2,
        countTransactions(account, TransactionType.WITHDRAWAL)
    );
  }

  // ---------------------------------------------------------------------
  // Concurrent operations
  // ---------------------------------------------------------------------

  private Callable<Boolean> deposit(Account account, String amount) {
    return () -> {
      try {
        transactionService.deposit(operation(account, amount));
        return true;
      } catch (AccountIsNotActiveException ex) {
        return false;
      }
    };
  }

  private Callable<Boolean> withdrawal(Account account, String amount) {
    return () -> {
      try {
        transactionService.withdraw(operation(account, amount));
        return true;
      } catch (InsufficientBalanceException ex) {
        return false;
      }
    };
  }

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

  // ---------------------------------------------------------------------
  // Task creation
  // ---------------------------------------------------------------------

  private List<Callable<Boolean>> repeat(
      int times,
      Supplier<Callable<Boolean>> factory
  ) {
    return IntStream.range(0, times)
        .mapToObj(i -> factory.get())
        .toList();
  }
}
