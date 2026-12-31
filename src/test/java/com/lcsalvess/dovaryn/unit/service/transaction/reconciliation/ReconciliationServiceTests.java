package com.lcsalvess.dovaryn.unit.service.transaction.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lcsalvess.dovaryn.repository.transaction.reconciliation.BalanceChainBreak;
import com.lcsalvess.dovaryn.repository.transaction.reconciliation.BalanceMismatch;
import com.lcsalvess.dovaryn.repository.transaction.reconciliation.BalanceReconciliationRepository;
import com.lcsalvess.dovaryn.service.transaction.reconciliation.BalanceReconciliationResult;
import com.lcsalvess.dovaryn.service.transaction.reconciliation.BalanceReconciliationService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("Balance Reconciliation Service")
class ReconciliationServiceTests {

  @Mock
  private BalanceReconciliationRepository balanceReconciliationRepository;

  private BalanceReconciliationService service;

  @BeforeEach
  void setUp() {
    service = new BalanceReconciliationService(
        balanceReconciliationRepository
    );
  }

  @Nested
  @DisplayName("reconcile() without findings")
  class ReconcileWithoutFindings {

    @Test
    @DisplayName("returns an empty result when no discrepancies are found")
    void returnsEmptyResult() {
      when(balanceReconciliationRepository.findBalanceMismatches())
          .thenReturn(List.of());
      when(balanceReconciliationRepository.findBalanceChainBreaks())
          .thenReturn(List.of());

      when(balanceReconciliationRepository.countAccounts())
          .thenReturn(3L);

      BalanceReconciliationResult result = service.reconcile();

      assertThat(result.checkedAccountCount()).isEqualTo(3);
      assertThat(result.findings()).isEmpty();
      assertThat(result.hasDiscrepancies()).isFalse();
      assertThat(result.affectedAccountCount()).isZero();
      assertThat(result.mismatchAccountCount()).isZero();
      assertThat(result.chainBreakAccountCount()).isZero();

      verify(balanceReconciliationRepository).findBalanceMismatches();
      verify(balanceReconciliationRepository).findBalanceChainBreaks();
    }
  }

  @Nested
  @DisplayName("reconcile() with balance mismatches")
  class ReconcileWithBalanceMismatches {

    @Test
    @DisplayName("includes accounts whose current balances differ from the ledger")
    void includesBalanceMismatches() {
      List<BalanceMismatch> mismatches =
          List.of(mismatch(2L), mismatch(1L));

      when(balanceReconciliationRepository.findBalanceMismatches())
          .thenReturn(mismatches);
      when(balanceReconciliationRepository.findBalanceChainBreaks())
          .thenReturn(List.of());

      BalanceReconciliationResult result = service.reconcile();

      assertThat(result.hasDiscrepancies()).isTrue();
      assertThat(result.affectedAccountCount()).isEqualTo(2);
      assertThat(result.mismatchAccountCount()).isEqualTo(2);
      assertThat(result.chainBreakAccountCount()).isZero();

      assertThat(result.findings().keySet())
          .containsExactly(1L, 2L);

      assertThat(result.findings().get(1L).hasBalanceMismatch()).isTrue();
      assertThat(result.findings().get(1L).firstChainBreakTransactionId())
          .isNull();

      assertThat(result.findings().get(2L).hasBalanceMismatch()).isTrue();
      assertThat(result.findings().get(2L).firstChainBreakTransactionId())
          .isNull();
    }
  }

  @Nested
  @DisplayName("reconcile() with transaction chain breaks")
  class ReconcileWithChainBreaks {

    @Test
    @DisplayName("includes accounts with inconsistent transaction balance histories")
    void includesChainBreaks() {
      List<BalanceChainBreak> chainBreaks =
          List.of(chainBreak(4L, 400L), chainBreak(3L, 300L));

      when(balanceReconciliationRepository.findBalanceMismatches())
          .thenReturn(List.of());
      when(balanceReconciliationRepository.findBalanceChainBreaks())
          .thenReturn(chainBreaks);

      BalanceReconciliationResult result = service.reconcile();

      assertThat(result.hasDiscrepancies()).isTrue();
      assertThat(result.affectedAccountCount()).isEqualTo(2);
      assertThat(result.mismatchAccountCount()).isZero();
      assertThat(result.chainBreakAccountCount()).isEqualTo(2);

      assertThat(result.findings().keySet())
          .containsExactly(3L, 4L);

      assertThat(result.findings().get(3L).hasBalanceMismatch()).isFalse();
      assertThat(result.findings().get(3L).firstChainBreakTransactionId())
          .isEqualTo(300L);

      assertThat(result.findings().get(4L).hasBalanceMismatch()).isFalse();
      assertThat(result.findings().get(4L).firstChainBreakTransactionId())
          .isEqualTo(400L);
    }
  }

  @Nested
  @DisplayName("reconcile() with overlapping findings")
  class ReconcileWithOverlappingFindings {

    @Test
    @DisplayName("deduplicates accounts with both balance mismatches and chain breaks")
    void deduplicatesOverlappingAccounts() {
      List<BalanceMismatch> mismatches =
          List.of(mismatch(2L), mismatch(1L));

      List<BalanceChainBreak> chainBreaks =
          List.of(chainBreak(3L, 300L), chainBreak(2L, 200L));

      when(balanceReconciliationRepository.findBalanceMismatches())
          .thenReturn(mismatches);
      when(balanceReconciliationRepository.findBalanceChainBreaks())
          .thenReturn(chainBreaks);

      BalanceReconciliationResult result = service.reconcile();

      // Accounts 1, 2 and 3; account 2 appears in both query results.
      assertThat(result.affectedAccountCount()).isEqualTo(3);
      assertThat(result.mismatchAccountCount()).isEqualTo(2);
      assertThat(result.chainBreakAccountCount()).isEqualTo(2);

      assertThat(result.findings().keySet())
          .containsExactly(1L, 2L, 3L);

      // Account 1: balance mismatch only.
      assertThat(result.findings().get(1L).hasBalanceMismatch()).isTrue();
      assertThat(result.findings().get(1L).firstChainBreakTransactionId())
          .isNull();

      // Account 2: both types of discrepancy.
      assertThat(result.findings().get(2L).hasBalanceMismatch()).isTrue();
      assertThat(result.findings().get(2L).firstChainBreakTransactionId())
          .isEqualTo(200L);

      // Account 3: chain break only.
      assertThat(result.findings().get(3L).hasBalanceMismatch()).isFalse();
      assertThat(result.findings().get(3L).firstChainBreakTransactionId())
          .isEqualTo(300L);
    }
  }

  @Nested
  @DisplayName("reconcile() result ordering")
  class ReconcileResultOrdering {

    @Test
    @DisplayName("orders affected accounts by identifier regardless of query order")
    void ordersFindingsByAccountId() {
      List<BalanceMismatch> mismatches =
          List.of(mismatch(30L), mismatch(10L));

      List<BalanceChainBreak> chainBreaks =
          List.of(chainBreak(20L, 200L), chainBreak(40L, 400L));

      when(balanceReconciliationRepository.findBalanceMismatches())
          .thenReturn(mismatches);
      when(balanceReconciliationRepository.findBalanceChainBreaks())
          .thenReturn(chainBreaks);

      BalanceReconciliationResult result = service.reconcile();

      assertThat(result.findings().keySet())
          .containsExactly(10L, 20L, 30L, 40L);
    }
  }

  @Nested
  @DisplayName("reconcile() result immutability")
  class ReconcileResultImmutability {

    @Test
    @DisplayName("does not allow modification of the returned findings")
    void preventsFindingsModification() {
      List<BalanceMismatch> mismatches = List.of(mismatch(1L));

      when(balanceReconciliationRepository.findBalanceMismatches())
          .thenReturn(mismatches);
      when(balanceReconciliationRepository.findBalanceChainBreaks())
          .thenReturn(List.of());

      BalanceReconciliationResult result = service.reconcile();

      assertThatThrownBy(() ->
          result.findings().put(
              2L,
              new BalanceReconciliationResult.Finding(true, null)
          )
      ).isInstanceOf(UnsupportedOperationException.class);
    }
  }

  @Nested
  @DisplayName("reconcile() failures")
  class ReconcileFailures {

    @Test
    @DisplayName("propagates the original exception when the balance mismatch query fails")
    void propagatesMismatchQueryFailure() {
      IllegalStateException failure =
          new IllegalStateException("balance mismatch query failed");

      when(balanceReconciliationRepository.findBalanceMismatches())
          .thenThrow(failure);

      assertThatThrownBy(() -> service.reconcile())
          .isSameAs(failure);

      verify(balanceReconciliationRepository).findBalanceMismatches();
      verify(balanceReconciliationRepository, never())
          .findBalanceChainBreaks();
    }

    @Test
    @DisplayName("propagates the original exception when the chain break query fails")
    void propagatesChainBreakQueryFailure() {
      // The second query fails before the service iterates over this result,
      // so the projection does not require any stubbing
      List<BalanceMismatch> mismatches = List.of(mock(BalanceMismatch.class));

      IllegalStateException failure =
          new IllegalStateException("chain break query failed");

      when(balanceReconciliationRepository.findBalanceMismatches())
          .thenReturn(mismatches);

      when(balanceReconciliationRepository.findBalanceChainBreaks())
          .thenThrow(failure);

      assertThatThrownBy(() -> service.reconcile())
          .isSameAs(failure);

      verify(balanceReconciliationRepository).findBalanceMismatches();
      verify(balanceReconciliationRepository).findBalanceChainBreaks();
    }
  }

  // ---------------------------------------------------------------------------
  // Helpers
  // ---------------------------------------------------------------------------

  private BalanceMismatch mismatch(long accountId) {
    BalanceMismatch mismatch = mock(BalanceMismatch.class);
    when(mismatch.getAccountId()).thenReturn(accountId);
    return mismatch;
  }

  private BalanceChainBreak chainBreak(
      long accountId,
      long transactionId
  ) {
    BalanceChainBreak chainBreak = mock(BalanceChainBreak.class);
    when(chainBreak.getAccountId()).thenReturn(accountId);
    when(chainBreak.getTransactionId()).thenReturn(transactionId);
    return chainBreak;
  }
}
