package com.lcsalvess.dovaryn.service.transaction.reconciliation;

import com.lcsalvess.dovaryn.repository.transaction.reconciliation.BalanceChainBreak;
import com.lcsalvess.dovaryn.repository.transaction.reconciliation.BalanceMismatch;
import com.lcsalvess.dovaryn.repository.transaction.reconciliation.BalanceReconciliationRepository;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Coordinates account balance reconciliation.
 */
@Service
public class BalanceReconciliationService {

  private final BalanceReconciliationRepository balanceReconciliationRepository;

  public BalanceReconciliationService(
      BalanceReconciliationRepository balanceReconciliationRepository
  ) {
    this.balanceReconciliationRepository = balanceReconciliationRepository;
  }

  /**
   * Executes balance and ledger integrity checks using a consistent
   * database snapshot.
   *
   * @return the consolidated reconciliation result
   */
  @Transactional(
      readOnly = true,
      isolation = Isolation.REPEATABLE_READ,
      propagation = Propagation.REQUIRES_NEW
  )
  public BalanceReconciliationResult reconcile() {
    var mismatches =
        balanceReconciliationRepository.findBalanceMismatches();

    var chainBreaks =
        balanceReconciliationRepository.findBalanceChainBreaks();

    Set<Long> mismatchedAccountIds = new TreeSet<>();

    for (BalanceMismatch mismatch : mismatches) {
      mismatchedAccountIds.add(mismatch.getAccountId());
    }

    Map<Long, Long> firstBreakByAccount = new TreeMap<>();

    for (BalanceChainBreak chainBreak : chainBreaks) {
      firstBreakByAccount.put(
          chainBreak.getAccountId(),
          chainBreak.getTransactionId()
      );
    }

    var affectedAccounts = new TreeSet<Long>();
    affectedAccounts.addAll(mismatchedAccountIds);
    affectedAccounts.addAll(firstBreakByAccount.keySet());

    NavigableMap<Long, BalanceReconciliationResult.Finding> findings =
        new TreeMap<>();

    for (Long accountId : affectedAccounts) {
      findings.put(
          accountId,
          new BalanceReconciliationResult.Finding(
              mismatchedAccountIds.contains(accountId),
              firstBreakByAccount.get(accountId)
          )
      );
    }

    return new BalanceReconciliationResult(
        findings,
        Math.toIntExact(balanceReconciliationRepository.countAccounts())
    );
  }
}
