package com.lcsalvess.dovaryn.integration.transaction.balance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.entity.account.SavingsAccount;
import com.lcsalvess.dovaryn.entity.transaction.Transaction;
import com.lcsalvess.dovaryn.entity.transaction.TransactionType;
import com.lcsalvess.dovaryn.integration.transaction.support.AbstractTransactionIntegrationTest;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Historical balance reconstruction integration")
class HistoricalBalanceReconstructionIntegrationTests
    extends AbstractTransactionIntegrationTest {

  @Test
  @DisplayName("Should reconstruct the balance at the start of a day")
  void shouldCalculateBalanceAtStartOfDay() {

    SavingsAccount account = createSavingsAccount("0.00");

    LocalDate referenceDate = LocalDate.of(2026, 1, 16);

    UUID outgoingTransferCode = UUID.randomUUID();
    UUID incomingTransferCode = UUID.randomUUID();

    transactionRepository.saveAllAndFlush(List.of(
        Transaction.create(
            TransactionType.DEPOSIT,
            new BigDecimal("100.00"),
            atSaoPaulo(LocalDate.of(2026, 1, 10), 10, 0),
            account,
            testUser,
            new BigDecimal("100.00")
        ),
        Transaction.create(
            TransactionType.WITHDRAWAL,
            new BigDecimal("10.00"),
            atSaoPaulo(LocalDate.of(2026, 1, 11), 10, 0),
            account,
            testUser,
            new BigDecimal("90.00")
        ),
        Transaction.createTransfer(
            TransactionType.TRANSFER_SENT,
            new BigDecimal("20.00"),
            atSaoPaulo(LocalDate.of(2026, 1, 12), 10, 0),
            account,
            outgoingTransferCode,
            testUser,
            new BigDecimal("70.00")
        ),
        Transaction.createTransfer(
            TransactionType.TRANSFER_RECEIVED,
            new BigDecimal("30.00"),
            atSaoPaulo(LocalDate.of(2026, 1, 13), 10, 0),
            account,
            incomingTransferCode,
            testUser,
            new BigDecimal("100.00")
        ),
        Transaction.createSystemYield(
            new BigDecimal("2.50"),
            atSaoPaulo(LocalDate.of(2026, 1, 16), 0, 5),
            LocalDate.of(2026, 1, 15),
            account,
            new BigDecimal("102.50")
        ),
        Transaction.create(
            TransactionType.DEPOSIT,
            new BigDecimal("999.00"),
            atSaoPaulo(LocalDate.of(2026, 1, 16), 10, 0),
            account,
            testUser,
            new BigDecimal("1101.50")
        )
    ));

    BigDecimal actual =
        transactionRepository.calculateBalanceAtStartOfDay(
            account.getId(),
            referenceDate,
            referenceDate.atStartOfDay(SAO_PAULO_ZONE).toInstant()
        );

    assertEquals(
        0,
        new BigDecimal("102.50").compareTo(actual),
        "The historical balance should include only transactions "
            + "effective before the reference day."
    );

    BigDecimal fromSnapshot =
        transactionRepository.findBalanceAtStartOfDayFromSnapshot(
            account.getId(),
            referenceDate,
            referenceDate.atStartOfDay(SAO_PAULO_ZONE).toInstant()
        ).orElseThrow();

    assertEquals(
        0,
        new BigDecimal("102.50").compareTo(fromSnapshot),
        "The snapshot read should match the reconstructed balance "
            + "when the ledger is in order."
    );
  }

  @Test
  @DisplayName(
      "Should not use the snapshot when a backdated yield was recorded "
          + "after newer transactions"
  )
  void shouldFallBackWhenBackdatedYieldWasRecordedLate() {

    SavingsAccount account = createSavingsAccount("0.00");

    LocalDate referenceDate = LocalDate.of(2026, 1, 16);

    // Inserted in this order: the yield for 2026-01-15 is recorded
    // after a deposit made on 2026-01-16, so the balance after the
    // yield (1100.17) includes a deposit that is not part of the
    // balance at the start of 2026-01-16 (1000.17).
    transactionRepository.saveAllAndFlush(List.of(
        Transaction.create(
            TransactionType.DEPOSIT,
            new BigDecimal("1000.00"),
            atSaoPaulo(LocalDate.of(2026, 1, 14), 9, 0),
            account,
            testUser,
            new BigDecimal("1000.00")
        ),
        Transaction.create(
            TransactionType.DEPOSIT,
            new BigDecimal("100.00"),
            atSaoPaulo(LocalDate.of(2026, 1, 16), 12, 0),
            account,
            testUser,
            new BigDecimal("1100.00")
        ),
        Transaction.createSystemYield(
            new BigDecimal("0.17"),
            atSaoPaulo(LocalDate.of(2026, 1, 16), 13, 0),
            LocalDate.of(2026, 1, 15),
            account,
            new BigDecimal("1100.17")
        )
    ));

    assertTrue(
        transactionRepository.findBalanceAtStartOfDayFromSnapshot(
            account.getId(),
            referenceDate,
            referenceDate.atStartOfDay(SAO_PAULO_ZONE).toInstant()
        ).isEmpty(),
        "The snapshot must not be used when the history is out of order."
    );

    BigDecimal reconstructed =
        transactionRepository.calculateBalanceAtStartOfDay(
            account.getId(),
            referenceDate,
            referenceDate.atStartOfDay(SAO_PAULO_ZONE).toInstant()
        );

    assertEquals(
        0,
        new BigDecimal("1000.17").compareTo(reconstructed),
        "The reconstruction must exclude the deposit made on the reference day."
    );
  }
}
