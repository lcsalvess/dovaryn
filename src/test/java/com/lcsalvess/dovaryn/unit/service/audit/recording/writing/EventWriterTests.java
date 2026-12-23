package com.lcsalvess.dovaryn.unit.service.audit.recording.writing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.benmanes.caffeine.cache.Ticker;
import com.lcsalvess.dovaryn.entity.audit.AuditActorType;
import com.lcsalvess.dovaryn.entity.audit.AuditEntityType;
import com.lcsalvess.dovaryn.entity.audit.AuditEventType;
import com.lcsalvess.dovaryn.entity.audit.AuditOutcome;
import com.lcsalvess.dovaryn.service.audit.AuditService;
import com.lcsalvess.dovaryn.service.audit.recording.event.DetachedAuditRecord;
import com.lcsalvess.dovaryn.service.audit.recording.writing.AuditEventWriter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.CannotCreateTransactionException;

@DisplayName("Audit event writer")
class EventWriterTests {

  private static final String WRITE_FAILURES_METRIC =
      "audit.detached.write.failures";

  private static final String SENSITIVE_EXCEPTION_MESSAGE =
      "Sensitive database connection details";

  private AuditService auditService;
  private SimpleMeterRegistry meterRegistry;
  private AtomicLong tickerNanos;
  private AuditEventWriter writer;

  private Logger logger;
  private ListAppender<ILoggingEvent> logAppender;
  private Level previousLoggerLevel;

  @BeforeEach
  void setUp() {
    auditService = org.mockito.Mockito.mock(AuditService.class);
    meterRegistry = new SimpleMeterRegistry();
    tickerNanos = new AtomicLong();

    Ticker ticker = tickerNanos::get;

    writer = new AuditEventWriter(
        auditService,
        meterRegistry,
        ticker
    );

    logger = (Logger) LoggerFactory.getLogger(AuditEventWriter.class);
    previousLoggerLevel = logger.getLevel();
    logger.setLevel(Level.DEBUG);

    logAppender = new ListAppender<>();
    logAppender.start();
    logger.addAppender(logAppender);
  }

  @AfterEach
  void tearDown() {
    logger.detachAppender(logAppender);
    logger.setLevel(previousLoggerLevel);
    logAppender.stop();
    meterRegistry.close();
  }

  @Nested
  @DisplayName("Successful writes")
  class SuccessfulWriteTests {

    @Test
    @DisplayName("Should write the audit record successfully")
    void shouldWriteAuditRecordSuccessfully() {
      boolean result = writer.write(auditRecord());

      assertTrue(result);
      assertEquals(0.0, writeFailureCount());

      verify(auditService, times(1)).recordDetached(any());
    }

    @Test
    @DisplayName("Should not log errors when the write succeeds")
    void shouldNotLogErrorsWhenWriteSucceeds() {
      writer.write(auditRecord());

      assertTrue(errorEvents().isEmpty());
      assertEquals(0.0, writeFailureCount());

      verify(auditService).recordDetached(any());
    }
  }

  @Nested
  @DisplayName("Write failure handling")
  class WriteFailureHandlingTests {

    @Test
    @DisplayName("Should return false when persistence fails")
    void shouldReturnFalseWhenPersistenceFails() {
      doThrow(new IllegalStateException("audit write failed"))
          .when(auditService).recordDetached(any());

      boolean result = writer.write(auditRecord());

      assertFalse(result);
      assertEquals(1.0, writeFailureCount());

      verify(auditService).recordDetached(any());
    }

    @Test
    @DisplayName(
        "Should sanitize write failure logs without exposing the original exception"
    )
    void shouldSanitizeWriteFailureLogs() {
      doThrow(new IllegalStateException(SENSITIVE_EXCEPTION_MESSAGE))
          .when(auditService).recordDetached(any());

      assertFalse(writer.write(auditRecord()));

      List<ILoggingEvent> errors = errorEvents();

      assertEquals(1, errors.size());

      ILoggingEvent errorEvent = errors.getFirst();
      String message = errorEvent.getFormattedMessage();

      assertTrue(message.contains("eventType=LOGIN_FAILURE"));
      assertTrue(message.contains("outcome=FAILURE"));
      assertTrue(
          message.contains("exceptionType=IllegalStateException")
      );

      assertFalse(message.contains(SENSITIVE_EXCEPTION_MESSAGE));

      assertNull(
          errorEvent.getThrowableProxy(),
          "The log event should not contain the original exception."
      );

      assertEquals(1.0, writeFailureCount());

      verify(auditService).recordDetached(any());
    }

    @Test
    @DisplayName("Should not count a failure when persistence succeeds")
    void shouldNotCountFailureWhenPersistenceSucceeds() {
      assertTrue(writer.write(auditRecord()));

      assertEquals(0.0, writeFailureCount());

      verify(auditService).recordDetached(any());
    }
  }

  @Nested
  @DisplayName("Infrastructure backoff")
  class InfrastructureBackoffTests {

    @Test
    @DisplayName(
        "Should start backoff after a transaction creation failure"
    )
    void shouldBackOffAfterTransactionCreationFailure() {
      assertBackoffAfterInfrastructureFailure(
          new CannotCreateTransactionException("database unavailable")
      );
    }

    @Test
    @DisplayName(
        "Should start backoff after a data access resource failure"
    )
    void shouldBackOffAfterDataAccessResourceFailure() {
      assertBackoffAfterInfrastructureFailure(
          new DataAccessResourceFailureException("database unavailable")
      );
    }

    @Test
    @DisplayName("Should start backoff after a query timeout")
    void shouldBackOffAfterQueryTimeout() {
      assertBackoffAfterInfrastructureFailure(
          new QueryTimeoutException("query timed out")
      );
    }

    @Test
    @DisplayName(
        "Should not start backoff after a failure caused by the audit record"
    )
    void shouldNotBackOffAfterRecordFailure() {
      doThrow(new IllegalStateException("constraint violation"))
          .doNothing()
          .when(auditService).recordDetached(any());

      assertFalse(writer.write(auditRecord()));
      assertTrue(writer.write(auditRecord()));

      verify(auditService, times(2)).recordDetached(any());

      assertEquals(1.0, writeFailureCount());
    }

    @Test
    @DisplayName(
        "Should skip writes during backoff and resume after expiration"
    )
    void shouldResumeWritesAfterBackoffExpiration() {
      doThrow(new CannotCreateTransactionException("database unavailable"))
          .doNothing()
          .when(auditService).recordDetached(any());

      assertFalse(writer.write(auditRecord()));
      assertFalse(writer.write(auditRecord()));

      verify(auditService, times(1)).recordDetached(any());
      assertEquals(2.0, writeFailureCount());

      advanceTime(Duration.ofSeconds(6));

      assertTrue(writer.write(auditRecord()));

      verify(auditService, times(2)).recordDetached(any());
      assertEquals(2.0, writeFailureCount());
    }
  }

  private void assertBackoffAfterInfrastructureFailure(
      RuntimeException exception
  ) {
    doThrow(exception)
        .doNothing()
        .when(auditService).recordDetached(any());

    assertFalse(writer.write(auditRecord()));
    assertFalse(writer.write(auditRecord()));

    verify(auditService, times(1)).recordDetached(any());

    assertEquals(2.0, writeFailureCount());

    advanceTime(Duration.ofSeconds(6));

    assertTrue(writer.write(auditRecord()));

    verify(auditService, times(2)).recordDetached(any());
    assertEquals(2.0, writeFailureCount());
  }

  private DetachedAuditRecord auditRecord() {
    return DetachedAuditRecord.builder()
        .eventType(AuditEventType.LOGIN_FAILURE)
        .outcome(AuditOutcome.FAILURE)
        .actorType(AuditActorType.ANONYMOUS)
        .entityType(AuditEntityType.AUTHENTICATION)
        .entityId("username-pseudonym")
        .reason("INVALID_CREDENTIALS")
        .build();
  }

  private double writeFailureCount() {
    return meterRegistry.get(WRITE_FAILURES_METRIC)
        .counter()
        .count();
  }

  private List<ILoggingEvent> errorEvents() {
    return logAppender.list.stream()
        .filter(event -> event.getLevel().equals(Level.ERROR))
        .toList();
  }

  private void advanceTime(Duration duration) {
    tickerNanos.addAndGet(duration.toNanos());
  }
}
