package com.lcsalvess.dovaryn.repository.transaction.reconciliation;

import com.lcsalvess.dovaryn.entity.transaction.Transaction;
import java.util.List;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/**
 * Provides read-only queries for account balance reconciliation.
 */
public interface BalanceReconciliationRepository
    extends Repository<Transaction, Long> {

  /**
   * Identifies accounts whose current balance differs from the balance
   * recorded after their latest transaction, or from zero when no
   * transaction exists.
   *
   * <p>Since this is a single SQL statement, it evaluates accounts
   * and transactions using a consistent database snapshot.
   *
   * @return projections containing the identifiers of inconsistent accounts
   */
  @Query(
      value =
          """
          SELECT a.id AS "accountId"
          FROM accounts a
          WHERE a.balance <> COALESCE(
              (
                  SELECT t.balance_after
                  FROM transactions t
                  WHERE t.account_id = a.id
                  ORDER BY t.id DESC
                  LIMIT 1
              ),
              0
          )
          ORDER BY a.id
          """,
      nativeQuery = true
  )
  List<BalanceMismatch> findBalanceMismatches();

  /**
   * Identifies the first break in each account's historical balance chain.
   *
   * <p>The first transaction is validated against the initial zero balance.
   * Subsequent transactions are validated against the previous transaction's balance.
   *
   * @return the first inconsistent transaction for each affected account
   */
  @Query(
      value =
          """
          WITH transaction_chain AS (
              SELECT
                  t.account_id,
                  t.id,
                  t.balance_after,
                  t.amount,
                  t.transaction_type,
                  LAG(t.balance_after, 1, CAST(0 AS numeric)) OVER (
                      PARTITION BY t.account_id
                      ORDER BY t.id
                  ) AS previous_balance
              FROM transactions t
          )
          SELECT
              account_id AS "accountId",
              MIN(id) AS "transactionId"
          FROM transaction_chain
          WHERE balance_after <> previous_balance
              + CASE
                  WHEN transaction_type IN (
                      'DEPOSIT',
                      'TRANSFER_RECEIVED',
                      'YIELD'
                  ) THEN amount
                  ELSE -amount
              END
          GROUP BY account_id
          ORDER BY account_id
          """,
      nativeQuery = true
  )
  List<BalanceChainBreak> findBalanceChainBreaks();

  /**
   * Counts the accounts covered by the reconciliation.
   *
   * @return the total number of accounts
   */
  @Query(value = "SELECT COUNT(*) FROM accounts", nativeQuery = true)
  long countAccounts();
}
