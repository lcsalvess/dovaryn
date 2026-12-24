package com.lcsalvess.dovaryn.unit.service.transaction.yield.processing;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.lcsalvess.dovaryn.service.transaction.yield.processing.DailyYieldScheduler;
import com.lcsalvess.dovaryn.service.transaction.yield.processing.DailyYieldStartupRecovery;
import com.lcsalvess.dovaryn.support.logging.LogCaptureExtension;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.TaskExecutor;

@ExtendWith(MockitoExtension.class)
@DisplayName("Yield startup recovery tests")
class StartupRecoveryTests {

  private static final String SENSITIVE_EXCEPTION_MESSAGE =
      "Sensitive SQL value: 888888";

  @Mock
  private DailyYieldScheduler dailyYieldScheduler;

  @Mock
  private TaskExecutor taskExecutor;

  @Captor
  private ArgumentCaptor<Runnable> taskCaptor;

  private DailyYieldStartupRecovery startupRecovery;

  @RegisterExtension
  private final LogCaptureExtension logs =
      LogCaptureExtension.forClasses(DailyYieldStartupRecovery.class);

  @BeforeEach
  void setUp() {
    startupRecovery = new DailyYieldStartupRecovery(
        dailyYieldScheduler,
        taskExecutor
    );
  }

  @Nested
  @DisplayName("Task submission")
  class TaskSubmission {

    @Test
    @DisplayName(
        "Should submit the recovery to the executor without running it "
            + "on the calling thread"
    )
    void shouldSubmitRecoveryWithoutRunningItOnCallingThread() {
      startupRecovery.recoverPendingYieldsOnStartup();

      verify(taskExecutor).execute(taskCaptor.capture());
      verifyNoInteractions(dailyYieldScheduler);
    }
  }

  @Nested
  @DisplayName("Recovery execution")
  class RecoveryExecution {

    @Test
    @DisplayName(
        "Should trigger daily yield recovery when the submitted task runs"
    )
    void shouldTriggerDailyYieldRecoveryWhenTaskRuns() {
      startupRecovery.recoverPendingYieldsOnStartup();

      verify(taskExecutor).execute(taskCaptor.capture());

      taskCaptor.getValue().run();

      verify(dailyYieldScheduler).processDailyYields();
      verifyNoMoreInteractions(dailyYieldScheduler);
    }
  }

  @Nested
  @DisplayName("Failure handling")
  class FailureHandling {

    @Test
    @DisplayName(
        "Should not propagate or expose unexpected recovery failures"
    )
    void shouldNotPropagateOrExposeUnexpectedFailure() {
      doThrow(new IllegalStateException(SENSITIVE_EXCEPTION_MESSAGE))
          .when(dailyYieldScheduler)
          .processDailyYields();

      startupRecovery.recoverPendingYieldsOnStartup();

      verify(taskExecutor).execute(taskCaptor.capture());

      assertDoesNotThrow(() -> taskCaptor.getValue().run());

      verify(dailyYieldScheduler).processDailyYields();
      verifyNoMoreInteractions(dailyYieldScheduler);

      List<ILoggingEvent> errorEvents = logs.events(Level.ERROR);

      assertEquals(1, errorEvents.size());

      ILoggingEvent errorEvent = errorEvents.getFirst();
      String formattedMessage = errorEvent.getFormattedMessage();

      assertTrue(
          formattedMessage.contains("exceptionType=IllegalStateException")
      );
      assertFalse(formattedMessage.contains(SENSITIVE_EXCEPTION_MESSAGE));
      assertNull(
          errorEvent.getThrowableProxy(),
          "The log event should not contain the original exception."
      );
    }
  }
}
