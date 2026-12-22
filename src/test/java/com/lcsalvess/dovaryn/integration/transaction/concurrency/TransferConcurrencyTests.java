package com.lcsalvess.dovaryn.integration.transaction.concurrency;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lcsalvess.dovaryn.dto.request.transaction.TransferRequestDto;
import com.lcsalvess.dovaryn.entity.account.Account;
import com.lcsalvess.dovaryn.entity.account.CheckingAccount;
import com.lcsalvess.dovaryn.entity.transaction.TransactionType;
import com.lcsalvess.dovaryn.exception.transaction.InsufficientBalanceException;
import com.lcsalvess.dovaryn.integration.transaction.concurrency.support.AbstractTransactionConcurrencyTest;
import com.lcsalvess.dovaryn.service.transaction.TransactionService;
import com.lcsalvess.dovaryn.support.concurrency.ConcurrentTestSupport;
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@DisplayName("Transfer concurrency")
class TransferConcurrencyTests
    extends AbstractTransactionConcurrencyTest {

  @Autowired
  private TransactionService transactionService;

  @Test
  @DisplayName("Should complete concurrent opposite transfers without deadlock")
  void shouldCompleteConcurrentOppositeTransfersWithoutDeadlock()
      throws Exception {

    CheckingAccount first = createCheckingAccount("1000.00");
    CheckingAccount second = createCheckingAccount("1000.00");

    List<Boolean> results = ConcurrentTestSupport.runConcurrently(
        List.of(
            transfer(first, second, "100.00"),
            transfer(second, first, "100.00")
        ),
        CONCURRENCY_TIMEOUT
    );

    assertEquals(2, countSucceeded(results));

    assertBalance("1000.00", first);
    assertBalance("1000.00", second);

    assertEquals(1, countTransactions(first, TransactionType.TRANSFER_SENT));
    assertEquals(1, countTransactions(first, TransactionType.TRANSFER_RECEIVED));
    assertEquals(1, countTransactions(second, TransactionType.TRANSFER_SENT));
    assertEquals(1, countTransactions(second, TransactionType.TRANSFER_RECEIVED));
  }

  @Test
  @DisplayName("Should not lose credits when multiple transfers target the same account")
  void shouldNotLoseCreditsWhenMultipleTransfersTargetSameAccount()
      throws Exception {

    CheckingAccount firstSource = createCheckingAccount("100.00");
    CheckingAccount secondSource = createCheckingAccount("100.00");
    CheckingAccount thirdSource = createCheckingAccount("100.00");
    CheckingAccount destination = createCheckingAccount("0.00");

    List<Boolean> results = ConcurrentTestSupport.runConcurrently(
        List.of(
            transfer(firstSource, destination, "50.00"),
            transfer(secondSource, destination, "50.00"),
            transfer(thirdSource, destination, "50.00")
        ),
        CONCURRENCY_TIMEOUT
    );

    assertEquals(3, countSucceeded(results));

    assertBalance("50.00", firstSource);
    assertBalance("50.00", secondSource);
    assertBalance("50.00", thirdSource);
    assertBalance("150.00", destination);

    assertEquals(
        3,
        countTransactions(destination, TransactionType.TRANSFER_RECEIVED)
    );
  }

  @Test
  @DisplayName("Should allow only as many concurrent transfers as the balance supports")
  void shouldAllowOnlyAsManyConcurrentTransfersAsBalanceSupports()
      throws Exception {

    CheckingAccount source = createCheckingAccount("100.00");
    CheckingAccount destination = createCheckingAccount("0.00");

    List<Callable<Boolean>> tasks = IntStream.range(0, THREADS)
        .mapToObj(i -> transfer(source, destination, "20.00"))
        .toList();

    List<Boolean> results = ConcurrentTestSupport.runConcurrently(
        tasks,
        CONCURRENCY_TIMEOUT
    );

    assertEquals(5, countSucceeded(results));

    assertBalance("0.00", source);
    assertBalance("100.00", destination);

    assertEquals(5, countTransactions(source, TransactionType.TRANSFER_SENT));
    assertEquals(
        5,
        countTransactions(destination, TransactionType.TRANSFER_RECEIVED)
    );
  }

  // ---------------------------------------------------------------------
  // Concurrent transfers
  // ---------------------------------------------------------------------

  private Callable<Boolean> transfer(
      Account source,
      Account destination,
      String amount
  ) {
    return () -> {
      try {
        transactionService.transfer(
            new TransferRequestDto(
                source.getAccountNumber(),
                source.getDigit(),
                destination.getAccountNumber(),
                destination.getDigit(),
                new BigDecimal(amount)
            )
        );

        return true;
      } catch (InsufficientBalanceException ex) {
        return false;
      }
    };
  }
}
