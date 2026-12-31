package com.lcsalvess.dovaryn.repository.operations;

/**
 * One account discrepancy to be stored for a reconciliation execution.
 */
public record ReconciliationFindingRow(
    long accountId,
    boolean balanceMismatch,
    Long firstChainBreakTransactionId
) {
}
