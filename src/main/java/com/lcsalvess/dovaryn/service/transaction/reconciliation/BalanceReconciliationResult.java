package com.lcsalvess.dovaryn.service.transaction.reconciliation;

import java.util.Collections;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Immutable result of an account balance reconciliation.
 *
 * @param findings reconciliation findings indexed by account identifier
 */
public record BalanceReconciliationResult(
    NavigableMap<Long, Finding> findings,
    int checkedAccountCount
) {

  public BalanceReconciliationResult {
    findings = Collections.unmodifiableNavigableMap(
        new TreeMap<>(findings)
    );
  }

  /**
   * Indicates whether any reconciliation discrepancy was found.
   *
   * @return true if at least one account is affected
   */
  public boolean hasDiscrepancies() {
    return !findings.isEmpty();
  }

  /**
   * Returns the number of distinct affected accounts.
   *
   * @return number of affected accounts
   */
  public int affectedAccountCount() {
    return findings.size();
  }

  /**
   * Returns the number of accounts with balance mismatches.
   *
   * @return number of accounts with balance mismatches
   */
  public int mismatchAccountCount() {
    return Math.toIntExact(
        findings.values().stream()
            .filter(Finding::hasBalanceMismatch)
            .count()
    );
  }

  /**
   * Returns the number of accounts with transaction chain breaks.
   *
   * @return number of accounts with transaction chain breaks
   */
  public int chainBreakAccountCount() {
    return Math.toIntExact(
        findings.values().stream()
            .filter(finding ->
                finding.firstChainBreakTransactionId() != null)
            .count()
    );
  }

  /**
   * Represents reconciliation findings for one account.
   *
   * @param hasBalanceMismatch           whether the current balance differs from the ledger
   * @param firstChainBreakTransactionId first inconsistent transaction identifier, if any
   */
  public record Finding(
      boolean hasBalanceMismatch,
      Long firstChainBreakTransactionId
  ) {
  }
}
