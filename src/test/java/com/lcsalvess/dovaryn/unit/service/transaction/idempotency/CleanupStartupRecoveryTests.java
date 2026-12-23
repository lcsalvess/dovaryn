package com.lcsalvess.dovaryn.unit.service.transaction.idempotency;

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
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.lcsalvess.dovaryn.service.transaction.idempotency.IdempotencyCleanupJob;
import com.lcsalvess.dovaryn.service.transaction.idempotency.IdempotencyCleanupStartupRecovery;
import com.lcsalvess.dovaryn.service.transaction.idempotency.metrics.IdempotencyCleanupMetrics.Trigger;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskExecutor;

@ExtendWith(MockitoExtension.class)
@DisplayName("Idempotency cleanup startup recovery")
class CleanupStartupRecoveryTests {

  private static final String SENSITIVE_EXCEPTION_MESSAGE =
      "Sensitive SQL value: 888888";

  @Mock
  private IdempotencyCleanupJob cleanupJob;

  @Mock
  private TaskExecutor taskExecutor;

  @Captor
  private ArgumentCaptor<Runnable> taskCaptor;

  private IdempotencyCleanupStartupRecovery startupRecovery;

  private ch.qos.logback.classic.Logger logger;
  private ListAppender<ILoggingEvent> logAppender;

  @BeforeEach
  void setUp() {
    startupRecovery = new IdempotencyCleanupStartupRecovery(
        cleanupJob,
        taskExecutor
    );

    logger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(
        IdempotencyCleanupStartupRecovery.class
    );

    logAppender = new ListAppender<>();
    logAppender.setContext((LoggerContext) LoggerFactory.getILoggerFactory());
    logAppender.start();

    logger.addAppender(logAppender);
  }

  @AfterEach
  void tearDown() {
    logger.detachAppender(logAppender);
    logAppender.stop();
  }

  @Nested
  @DisplayName("Task submission")
  class TaskSubmission {

    @Test
    @DisplayName(
        "Should submit cleanup to the executor without running it on the calling thread"
    )
    void shouldSubmitCleanupWithoutRunningItOnCallingThread() {
      startupRecovery.cleanUpExpiredRequestsOnStartup();

      verify(taskExecutor).execute(taskCaptor.capture());
      verifyNoInteractions(cleanupJob);
    }
  }

  @Nested
  @DisplayName("Cleanup execution")
  class CleanupExecution {

    @Test
    @DisplayName("Should trigger startup cleanup when the submitted task runs")
    void shouldTriggerCleanupWhenTaskRuns() {
      startupRecovery.cleanUpExpiredRequestsOnStartup();

      verify(taskExecutor).execute(taskCaptor.capture());

      taskCaptor.getValue().run();

      verify(cleanupJob).cleanUp(Trigger.STARTUP);
      verifyNoMoreInteractions(cleanupJob);
    }
  }

  @Nested
  @DisplayName("Failure handling")
  class FailureHandling {

    @Test
    @DisplayName(
        "Should not propagate or expose unexpected cleanup failures"
    )
    void shouldNotPropagateOrExposeUnexpectedFailure() {
      doThrow(new IllegalStateException(SENSITIVE_EXCEPTION_MESSAGE))
          .when(cleanupJob)
          .cleanUp(Trigger.STARTUP);

      startupRecovery.cleanUpExpiredRequestsOnStartup();

      verify(taskExecutor).execute(taskCaptor.capture());

      assertDoesNotThrow(() -> taskCaptor.getValue().run());

      verify(cleanupJob).cleanUp(Trigger.STARTUP);
      verifyNoMoreInteractions(cleanupJob);

      List<ILoggingEvent> errorEvents = logAppender.list.stream()
          .filter(event -> event.getLevel().equals(Level.ERROR))
          .toList();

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
