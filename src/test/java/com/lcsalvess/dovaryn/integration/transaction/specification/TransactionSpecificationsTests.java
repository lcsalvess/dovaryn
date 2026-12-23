package com.lcsalvess.dovaryn.integration.transaction.specification;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lcsalvess.dovaryn.entity.account.CheckingAccount;
import com.lcsalvess.dovaryn.entity.transaction.Transaction;
import com.lcsalvess.dovaryn.entity.transaction.TransactionType;
import com.lcsalvess.dovaryn.integration.transaction.support.AbstractTransactionIntegrationTest;
import com.lcsalvess.dovaryn.repository.specification.TransactionSpecifications;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

@DisplayName("Transaction Specifications integration")
class TransactionSpecificationsTests
    extends AbstractTransactionIntegrationTest {

  private static final Instant START_DATE =
      Instant.parse("2026-02-01T00:00:00Z");

  private static final Instant END_EXCLUSIVE =
      Instant.parse("2026-02-03T00:00:00Z");

  @Test
  @DisplayName(
      "Should return all transactions for the account when optional filters are null"
  )
  void shouldReturnAllAccountTransactionsWhenFiltersAreNull() {
    Fixture fixture = persistFixture();

    List<Long> result = findIds(
        TransactionSpecifications.byAccountAndFilters(
            fixture.account().getId(),
            null,
            null,
            null
        )
    );

    assertEquals(
        List.of(
            fixture.beforeStart().getId(),
            fixture.atStart().getId(),
            fixture.insideRange().getId(),
            fixture.atEnd().getId(),
            fixture.afterEnd().getId()
        ),
        result
    );
  }

  @Test
  @DisplayName("Should filter transactions by type")
  void shouldFilterTransactionsByType() {
    Fixture fixture = persistFixture();

    List<Long> result = findIds(
        TransactionSpecifications.byAccountAndFilters(
            fixture.account().getId(),
            TransactionType.DEPOSIT,
            null,
            null,
            null
        )
    );

    assertEquals(
        List.of(
            fixture.beforeStart().getId(),
            fixture.atStart().getId(),
            fixture.atEnd().getId(),
            fixture.afterEnd().getId()
        ),
        result
    );
  }

  @Test
  @DisplayName("Should include transactions on the start date")
  void shouldIncludeTransactionsOnStartDate() {
    Fixture fixture = persistFixture();

    List<Long> result = findIds(
        TransactionSpecifications.byAccountAndFilters(
            fixture.account().getId(),
            null,
            START_DATE,
            null,
            null
        )
    );

    assertEquals(
        List.of(
            fixture.atStart().getId(),
            fixture.insideRange().getId(),
            fixture.atEnd().getId(),
            fixture.afterEnd().getId()
        ),
        result
    );
  }

  @Test
  @DisplayName("Should exclude transactions on the exclusive end date")
  void shouldExcludeTransactionsOnEndExclusive() {
    Fixture fixture = persistFixture();

    List<Long> result = findIds(
        TransactionSpecifications.byAccountAndFilters(
            fixture.account().getId(),
            null,
            null,
            END_EXCLUSIVE,
            null
        )
    );

    assertEquals(
        List.of(
            fixture.beforeStart().getId(),
            fixture.atStart().getId(),
            fixture.insideRange().getId()
        ),
        result
    );
  }

  @Test
  @DisplayName("Should exclude transactions above the snapshot ID boundary")
  void shouldExcludeTransactionsAboveSnapshotBoundary() {
    Fixture fixture = persistFixture();

    List<Long> result = findIds(
        TransactionSpecifications.byAccountAndFilters(
            fixture.account().getId(),
            null,
            null,
            null,
            fixture.insideRange().getId()
        )
    );

    assertEquals(
        List.of(
            fixture.beforeStart().getId(),
            fixture.atStart().getId(),
            fixture.insideRange().getId()
        ),
        result
    );
  }

  @Test
  @DisplayName("Should combine account, type, date and snapshot filters")
  void shouldCombineAllFilters() {
    Fixture fixture = persistFixture();

    List<Long> result = findIds(
        TransactionSpecifications.byAccountAndFilters(
            fixture.account().getId(),
            TransactionType.DEPOSIT,
            START_DATE,
            END_EXCLUSIVE,
            fixture.afterEnd().getId()
        )
    );

    assertEquals(
        List.of(fixture.atStart().getId()),
        result
    );
  }

  private List<Long> findIds(
      Specification<Transaction> specification
  ) {
    return transactionRepository.findAll(
            specification,
            Sort.by(Sort.Direction.ASC, "id")
        ).stream()
        .map(Transaction::getId)
        .toList();
  }

  private Fixture persistFixture() {
    CheckingAccount account = createCheckingAccount("0.00");

    CheckingAccount otherAccount = createCheckingAccount("0.00");

    Transaction beforeStart = persistTransaction(
        account,
        TransactionType.DEPOSIT,
        Instant.parse("2026-01-31T23:59:59Z")
    );

    Transaction atStart = persistTransaction(
        account,
        TransactionType.DEPOSIT,
        START_DATE
    );

    Transaction insideRange = persistTransaction(
        account,
        TransactionType.WITHDRAWAL,
        Instant.parse("2026-02-02T12:00:00Z")
    );

    Transaction atEnd = persistTransaction(
        account,
        TransactionType.DEPOSIT,
        END_EXCLUSIVE
    );

    Transaction afterEnd = persistTransaction(
        account,
        TransactionType.DEPOSIT,
        Instant.parse("2026-02-04T12:00:00Z")
    );

    // Ensures that transactions belonging to another account
    // are never included in the query results.
    persistTransaction(
        otherAccount,
        TransactionType.DEPOSIT,
        Instant.parse("2026-02-02T12:00:00Z")
    );

    return new Fixture(
        account,
        beforeStart,
        atStart,
        insideRange,
        atEnd,
        afterEnd
    );
  }

  private Transaction persistTransaction(
      CheckingAccount account,
      TransactionType type,
      Instant createdAt
  ) {
    Transaction transaction = Transaction.create(
        type,
        new BigDecimal("10.00"),
        createdAt,
        account,
        testUser,
        new BigDecimal("10.00")
    );

    return transactionRepository.saveAndFlush(transaction);
  }

  private record Fixture(
      CheckingAccount account,
      Transaction beforeStart,
      Transaction atStart,
      Transaction insideRange,
      Transaction atEnd,
      Transaction afterEnd
  ) {
  }
}
