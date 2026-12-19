package com.lcsalvess.dovaryn.unit.service.transaction.reconciliation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.lcsalvess.dovaryn.service.transaction.reconciliation.BalanceReconciliationJob;
import com.lcsalvess.dovaryn.service.transaction.reconciliation.BalanceReconciliationStartupRecovery;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.SyncTaskExecutor;

@ExtendWith(MockitoExtension.class)
class BalanceReconciliationStartupRecoveryTests {

  private static final String SENSITIVE_EXCEPTION_MESSAGE =
      "sensitive SQL value: 123456";

  @Mock
  private BalanceReconciliationJob balanceReconciliationJob;

  private BalanceReconciliationStartupRecovery startupRecovery;

  private Logger startupRecoveryLogger;
  private ListAppender<ILoggingEvent> logAppender;

  @BeforeEach
  void setUp() {
    startupRecovery = new BalanceReconciliationStartupRecovery(
        balanceReconciliationJob,
        new SyncTaskExecutor()
    ) {
      @Override
      protected boolean waitBeforeRetry(long delayMillis) {
        // Execute the real wait method without introducing test delays.
        return super.waitBeforeRetry(0L);
      }
    };

    startupRecoveryLogger =
        (Logger) LoggerFactory.getLogger(
            BalanceReconciliationStartupRecovery.class
        );

    logAppender = new ListAppender<>();
    logAppender.start();

    startupRecoveryLogger.addAppender(logAppender);
  }

  @AfterEach
  void tearDown() {
    startupRecoveryLogger.detachAppender(logAppender);
    logAppender.stop();
  }

  @Nested
  @DisplayName("Successful startup recovery")
  class SuccessfulStartupRecovery {

    @Test
    void shouldRunReconciliationOnceWhenStartupExecutionSucceeds() {
      when(balanceReconciliationJob.reconcile()).thenReturn(0);

      startupRecovery.onApplicationReady();

      verify(balanceReconciliationJob, times(1)).reconcile();
    }

    @Test
    void shouldNotRetryWhenReconciliationFindsAffectedAccounts() {
      when(balanceReconciliationJob.reconcile()).thenReturn(2);

      startupRecovery.onApplicationReady();

      verify(balanceReconciliationJob, times(1)).reconcile();
    }
  }

  @Nested
  @DisplayName("Retry behavior")
  class RetryBehavior {

    @Test
    void shouldRetryWhenFirstStartupAttemptFails() {
      when(balanceReconciliationJob.reconcile())
          .thenThrow(new IllegalStateException("Temporary database failure"))
          .thenReturn(0);

      startupRecovery.onApplicationReady();

      verify(balanceReconciliationJob, times(2)).reconcile();
    }

    @Test
    void shouldStopAfterMaximumAttemptsWhenEveryAttemptFails() {
      when(balanceReconciliationJob.reconcile())
          .thenThrow(new IllegalStateException("Database unavailable"));

      startupRecovery.onApplicationReady();

      verify(balanceReconciliationJob, times(3)).reconcile();
    }

    @Test
    void shouldStopRetryingWhenThreadIsInterrupted() {
      startupRecovery = new BalanceReconciliationStartupRecovery(
          balanceReconciliationJob,
          new SyncTaskExecutor()
      );

      when(balanceReconciliationJob.reconcile())
          .thenThrow(new IllegalStateException(SENSITIVE_EXCEPTION_MESSAGE));

      // Force Thread.sleep() to throw InterruptedException immediately.
      Thread.currentThread().interrupt();

      try {
        startupRecovery.onApplicationReady();

        assertTrue(
            Thread.currentThread().isInterrupted(),
            "The interrupted status must be restored."
        );

        verify(balanceReconciliationJob, times(1)).reconcile();

        List<ILoggingEvent> warnings =
            BalanceReconciliationStartupRecoveryTests.this.eventsAt(Level.WARN);

        assertEquals(
            2,
            warnings.size(),
            "The failed attempt and interrupted retry should generate warnings."
        );

        BalanceReconciliationStartupRecoveryTests.this.assertSanitizedLog(
            warnings.getFirst()
        );

        assertEquals(
            "Startup balance reconciliation retries were interrupted.",
            warnings.get(1).getFormattedMessage()
        );

        assertNull(
            warnings.get(1).getThrowableProxy(),
            "The interruption warning must not contain a stack trace."
        );
      } finally {
        assertTrue(
            Thread.interrupted(),
            "The interrupt status should be cleared after the test."
        );
      }
    }
  }

  @Nested
  @DisplayName("Log sanitization")
  class LogSanitization {

    @Test
    void shouldNotExposeExceptionDetailsWhenRetrying() {
      when(balanceReconciliationJob.reconcile())
          .thenThrow(new IllegalStateException(SENSITIVE_EXCEPTION_MESSAGE))
          .thenReturn(0);

      startupRecovery.onApplicationReady();

      List<ILoggingEvent> warnings =
          BalanceReconciliationStartupRecoveryTests.this.eventsAt(Level.WARN);

      assertEquals(
          1,
          warnings.size(),
          "The intermediate failure should generate one warning."
      );

      BalanceReconciliationStartupRecoveryTests.this.assertSanitizedLog(
          warnings.getFirst()
      );
    }

    @Test
    void shouldNotExposeExceptionDetailsAfterMaximumAttempts() {
      when(balanceReconciliationJob.reconcile())
          .thenThrow(new IllegalStateException(SENSITIVE_EXCEPTION_MESSAGE));

      startupRecovery.onApplicationReady();

      List<ILoggingEvent> warnings =
          BalanceReconciliationStartupRecoveryTests.this.eventsAt(Level.WARN);

      List<ILoggingEvent> errors =
          BalanceReconciliationStartupRecoveryTests.this.eventsAt(Level.ERROR);

      assertEquals(
          2,
          warnings.size(),
          "The first two failures should generate warnings."
      );

      assertEquals(
          1,
          errors.size(),
          "The final failure should generate one error."
      );

      warnings.forEach(
          BalanceReconciliationStartupRecoveryTests.this::assertSanitizedLog
      );

      BalanceReconciliationStartupRecoveryTests.this.assertSanitizedLog(
          errors.getFirst()
      );

      verify(balanceReconciliationJob, times(3)).reconcile();
    }

    @Test
    void shouldNotExposeExceptionDetailsWhenSchedulingStartupRecoveryFails() {
      startupRecovery = new BalanceReconciliationStartupRecovery(
          balanceReconciliationJob,
          task -> {
            throw new IllegalStateException(SENSITIVE_EXCEPTION_MESSAGE);
          }
      );

      startupRecovery.onApplicationReady();

      List<ILoggingEvent> errors =
          BalanceReconciliationStartupRecoveryTests.this.eventsAt(Level.ERROR);

      assertEquals(
          1,
          errors.size(),
          "The scheduling failure should generate one error."
      );

      BalanceReconciliationStartupRecoveryTests.this.assertSanitizedLog(
          errors.getFirst()
      );

      verifyNoInteractions(balanceReconciliationJob);
    }
  }

  private List<ILoggingEvent> eventsAt(Level level) {
    return logAppender.list.stream()
        .filter(event -> event.getLevel().equals(level))
        .toList();
  }

  private void assertSanitizedLog(ILoggingEvent event) {
    String message = event.getFormattedMessage();

    assertTrue(
        message.contains("exceptionType=IllegalStateException"),
        "The log should preserve the exception type."
    );

    assertFalse(
        message.contains(SENSITIVE_EXCEPTION_MESSAGE),
        "The log must not expose the exception message."
    );

    assertNull(
        event.getThrowableProxy(),
        "The log must not contain the exception stack trace."
    );
  }
}
