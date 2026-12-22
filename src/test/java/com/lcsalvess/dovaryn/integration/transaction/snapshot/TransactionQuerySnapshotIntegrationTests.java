package com.lcsalvess.dovaryn.integration.transaction.snapshot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.dto.request.transaction.AccountOperationRequestDto;
import com.lcsalvess.dovaryn.dto.response.transaction.TransactionResponseDto;
import com.lcsalvess.dovaryn.entity.account.Account;
import com.lcsalvess.dovaryn.entity.account.CheckingAccount;
import com.lcsalvess.dovaryn.entity.transaction.Transaction;
import com.lcsalvess.dovaryn.integration.transaction.support.AbstractTransactionIntegrationTest;
import com.lcsalvess.dovaryn.repository.specification.TransactionSpecifications;
import com.lcsalvess.dovaryn.service.transaction.TransactionService;
import com.lcsalvess.dovaryn.service.transaction.query.TransactionPageResult;
import com.lcsalvess.dovaryn.service.transaction.query.TransactionQueryService;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

@DisplayName("Transaction query snapshot integration")
class TransactionQuerySnapshotIntegrationTests
    extends AbstractTransactionIntegrationTest {

  @Autowired
  private TransactionService transactionService;

  @Autowired
  private TransactionQueryService transactionQueryService;

  @Test
  @DisplayName(
      "Should keep the original snapshot when transactions are inserted "
          + "between page requests"
  )
  void shouldKeepSnapshotStableWhenTransactionsAreInsertedBetweenPageRequests() {

    CheckingAccount account = createCheckingAccount("0.00");

    transactionService.deposit(operation(account, "10.00"));
    transactionService.deposit(operation(account, "20.00"));

    List<Transaction> initialTransactions = transactionRepository.findAll(
        TransactionSpecifications.byAccountAndFilters(
            account.getId(),
            null,
            null,
            null
        ),
        Sort.by(Sort.Direction.DESC, "id")
    );

    assertEquals(2, initialTransactions.size());

    UUID boundaryTransactionCode =
        initialTransactions.getFirst().getTransactionCode();

    final UUID olderTransactionCode =
        initialTransactions.get(1).getTransactionCode();

    Pageable firstPageable = PageRequest.of(
        0,
        1,
        Sort.by(Sort.Direction.DESC, "id")
    );

    final Pageable secondPageable = PageRequest.of(
        1,
        1,
        firstPageable.getSort()
    );

    TransactionPageResult firstResult =
        findPage(account, firstPageable, null);

    assertEquals(
        boundaryTransactionCode,
        firstResult.page().getContent().getFirst().transactionCode()
    );

    assertEquals(2, firstResult.page().getTotalElements());

    transactionService.deposit(operation(account, "30.00"));

    Transaction newestTransaction =
        transactionRepository.findFirstByAccountIdOrderByIdDesc(
            account.getId()
        ).orElseThrow();

    assertNotEquals(
        boundaryTransactionCode,
        newestTransaction.getTransactionCode()
    );

    TransactionPageResult secondResult =
        findPage(account, secondPageable, firstResult.snapshotToken());

    assertEquals(
        firstResult.snapshotToken(),
        secondResult.snapshotToken()
    );

    assertEquals(
        List.of(olderTransactionCode),
        secondResult.page().getContent()
            .stream()
            .map(TransactionResponseDto::transactionCode)
            .toList()
    );

    assertEquals(2, secondResult.page().getTotalElements());
  }

  @Test
  @DisplayName(
      "Should keep an empty snapshot when a transaction is inserted "
          + "after the first request"
  )
  void shouldKeepEmptySnapshotWhenTransactionIsInsertedAfterFirstRequest() {

    CheckingAccount account = createCheckingAccount("0.00");

    Pageable firstPageable = PageRequest.of(
        0,
        1,
        Sort.by(Sort.Direction.DESC, "id")
    );

    final Pageable secondPageable = PageRequest.of(
        1,
        1,
        firstPageable.getSort()
    );

    TransactionPageResult firstResult =
        findPage(account, firstPageable, null);

    assertEquals(
        "v1:empty:" + account.getAccountNumber() + ":" + account.getDigit(),
        firstResult.snapshotToken()
    );
    assertTrue(firstResult.page().isEmpty());
    assertEquals(0, firstResult.page().getTotalElements());

    transactionService.deposit(operation(account, "10.00"));

    TransactionPageResult secondResult =
        findPage(account, secondPageable, firstResult.snapshotToken());

    assertEquals(
        firstResult.snapshotToken(),
        secondResult.snapshotToken()
    );

    assertTrue(secondResult.page().isEmpty());
    assertEquals(0, secondResult.page().getTotalElements());
  }

  // ---------------------------------------------------------------------
  // Fixtures
  // ---------------------------------------------------------------------

  private TransactionPageResult findPage(
      Account account,
      Pageable pageable,
      String snapshotToken
  ) {
    return transactionQueryService.findByAccountNumber(
        account.getAccountNumber(),
        account.getDigit(),
        null,
        null,
        null,
        pageable,
        snapshotToken
    );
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
}
