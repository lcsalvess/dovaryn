package com.lcsalvess.dovaryn.repository.transaction.reconciliation;

/**
 * Represents an account whose balance does not match the {@code balance_after}
 * value of its most recent transaction.
 */
public interface BalanceMismatch {

  /**
   * Returns the identifier of the account with the balance mismatch.
   *
   * @return the account identifier
   */
  Long getAccountId();
}
