package com.lcsalvess.dovaryn.repository;

import com.lcsalvess.dovaryn.entity.transaction.Transaction;
import com.lcsalvess.dovaryn.entity.transaction.TransactionType;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Provides transaction persistence operations and balance calculations.
 */
public interface TransactionRepository extends
    JpaRepository<Transaction, Long>,
    JpaSpecificationExecutor<Transaction> {

  /**
   * Retrieves a transaction using its public transaction code.
   *
   * @param transactionCode public identifier of the transaction
   * @return the matching transaction, if found
   */
  Optional<Transaction> findByTransactionCode(UUID transactionCode);

  /**
   * Retrieves the most recent transaction for an account, ordered by its database identifier.
   *
   * @param accountId identifier of the account
   * @return the most recent transaction, if one exists
   */
  Optional<Transaction> findFirstByAccountIdOrderByIdDesc(
      Long accountId
  );

  /**
   * Retrieves a transaction by its public code and associated account.
   *
   * @param transactionCode public identifier of the transaction
   * @param accountId       identifier of the account
   * @return the matching transaction, if found
   */
  Optional<Transaction> findByTransactionCodeAndAccountId(
      UUID transactionCode,
      Long accountId
  );

  /**
   * Checks whether an account already has a transaction of the specified type
   * for the given yield date.
   *
   * @param accountId identifier of the account
   * @param type      transaction type to check
   * @param yieldDate reference date of the yield
   * @return {@code true} if a matching transaction exists
   */
  boolean existsByAccountIdAndTypeAndYieldDate(
      Long accountId,
      TransactionType type,
      LocalDate yieldDate
  );

  /**
   * Calculates an account's opening balance for a given day using its transaction history.
   *
   * @param accountId     identifier of the account
   * @param referenceDate date whose opening balance is being calculated
   * @param dayStart      starting instant of the reference date
   * @return calculated opening balance
   */
  @Query(
      value =
          """
          SELECT COALESCE(
              SUM(
                  CASE
                      WHEN transaction_type IN (
                          'DEPOSIT',
                          'TRANSFER_RECEIVED',
                          'YIELD'
                      )
                          THEN amount

                      WHEN transaction_type IN (
                          'WITHDRAWAL',
                          'TRANSFER_SENT'
                      )
                          THEN -amount

                      ELSE 0
                  END
              ),
              0
          )
          FROM transactions
          WHERE account_id = :accountId
            AND (
                (
                    transaction_type = 'YIELD'
                    AND yield_date < :referenceDate
                )
                OR
                (
                    transaction_type <> 'YIELD'
                    AND created_at < :dayStart
                )
            )
          """,
      nativeQuery = true
  )
  BigDecimal calculateBalanceAtStartOfDay(
      @Param("accountId") Long accountId,
      @Param("referenceDate") LocalDate referenceDate,
      @Param("dayStart") Instant dayStart
  );

  /**
   * Retrieves the opening balance for the day from {@code balance_after},
   * without summing the transaction history.
   *
   * <p>The candidate is the latest transaction (by ID) that contributes to
   * the opening balance for the day, meaning a non-yield transaction created
   * before the day or a yield transaction with a reference date before the day.
   *
   * <p>Its {@code balance_after} is valid only if no transaction that does
   * not contribute to the opening balance (effective as of the day) has a
   * lower ID. Otherwise, the physical balance after the candidate would
   * include transactions that must not be included in the opening balance.
   * This can happen when a retroactive yield is recorded after newer transactions.
   *
   * <p>In that case, or when no transaction history exists, the query returns
   * no row, and the caller must use {@link #calculateBalanceAtStartOfDay}.
   *
   * <p>Must be called while the account row is locked.
   *
   * @param accountId     identifier of the account
   * @param referenceDate date whose opening balance is being retrieved
   * @param dayStart      starting instant of the reference date
   * @return the opening balance snapshot, if a valid snapshot exists
   */
  @Query(
      value =
          """
          SELECT candidate.candidate_balance_after
          FROM (
              SELECT
                  t.id AS candidate_transaction_id,
                  t.balance_after AS candidate_balance_after
              FROM transactions t
              WHERE t.account_id = :accountId
                AND (
                    (t.transaction_type = 'YIELD'
                        AND t.yield_date < :referenceDate)
                    OR
                    (t.transaction_type <> 'YIELD'
                        AND t.created_at < :dayStart)
                )
              ORDER BY t.id DESC
              LIMIT 1
          ) candidate
          WHERE NOT EXISTS (
              SELECT 1
              FROM transactions o
              WHERE o.account_id = :accountId
                AND o.id < candidate.candidate_transaction_id
                AND (
                    (o.transaction_type = 'YIELD'
                        AND o.yield_date >= :referenceDate)
                    OR
                    (o.transaction_type <> 'YIELD'
                        AND o.created_at >= :dayStart)
                )
          )
          """,
      nativeQuery = true
  )
  Optional<BigDecimal> findBalanceAtStartOfDayFromSnapshot(
      @Param("accountId") Long accountId,
      @Param("referenceDate") LocalDate referenceDate,
      @Param("dayStart") Instant dayStart
  );
}
