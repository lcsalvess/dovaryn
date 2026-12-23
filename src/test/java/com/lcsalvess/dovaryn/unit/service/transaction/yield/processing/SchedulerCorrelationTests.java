package com.lcsalvess.dovaryn.unit.service.transaction.yield.processing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.doAnswer;

import com.lcsalvess.dovaryn.context.correlation.CorrelationIdContext;
import com.lcsalvess.dovaryn.entity.audit.AuditOutcome;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldProcessingResult;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldRunStatus;
import com.lcsalvess.dovaryn.unit.service.transaction.yield.processing.support.YieldSchedulerTestSupport;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

@DisplayName("Daily yield scheduler correlation ID")
class SchedulerCorrelationTests
    extends YieldSchedulerTestSupport {

  @Test
  @DisplayName("Should use the same correlation ID for yield processing and run audit")
  void shouldUseSameCorrelationIdForYieldProcessingAndRunAudit() {
    var account = savingsAccount(
        1L, "00001", "1"
    );

    givenAccounts(account);

    UUID previousCorrelationId = UUID.randomUUID();
    CorrelationIdContext.set(previousCorrelationId);

    AtomicReference<UUID> processingCorrelationId =
        new AtomicReference<>();

    AtomicReference<UUID> runAuditCorrelationId =
        new AtomicReference<>();

    Mockito.when(dailyYieldService.processDailyYieldForDate(
        account.getAccountNumber(),
        account.getDigit(),
        TODAY
    )).thenAnswer(invocation -> {
      processingCorrelationId.set(
          CorrelationIdContext.current()
      );

      return DailyYieldProcessingResult.APPLIED;
    });

    doAnswer(invocation -> {
      runAuditCorrelationId.set(
          CorrelationIdContext.current()
      );

      return null;
    }).when(auditTrailRecorder).recordYieldRun(
        TODAY,
        AuditOutcome.SUCCESS,
        DailyYieldRunStatus.COMPLETED.name()
    );

    scheduler.processDailyYields();

    UUID correlationId = processingCorrelationId.get();

    assertNotNull(
        correlationId,
        "The scheduler should set a correlation ID before processing yields."
    );

    assertNotEquals(
        previousCorrelationId,
        correlationId,
        "The scheduler should generate its own correlation ID."
    );

    assertEquals(
        correlationId,
        runAuditCorrelationId.get(),
        "The run audit event should use the same correlation ID."
    );

    assertEquals(
        previousCorrelationId,
        CorrelationIdContext.current(),
        "The scheduler should restore the previous correlation ID."
    );
  }
}
