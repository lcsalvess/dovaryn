package com.lcsalvess.dovaryn.unit.service.audit.recording.pseudonymization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.lcsalvess.dovaryn.service.audit.recording.event.DetachedAuditRecord;
import com.lcsalvess.dovaryn.service.audit.recording.pseudonymization.AuditUsernamePseudonymizer;
import com.lcsalvess.dovaryn.service.audit.recording.pseudonymization.BestEffortAuditUsernamePseudonymizer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

@DisplayName("Best-effort audit username pseudonymizer")
class BestEffortUsernamePseudonymizerTests {

  private static final String PSEUDONYMIZATION_FAILURES_METRIC =
      "audit.detached.pseudonymization.failures";

  private static final String ATTEMPTED_USERNAME = "john.doe";
  private static final String USERNAME_PSEUDONYM = "username-pseudonym";
  private static final String SENSITIVE_EXCEPTION_MESSAGE =
      "Sensitive cryptographic implementation details";

  private AuditUsernamePseudonymizer delegate;
  private SimpleMeterRegistry meterRegistry;
  private BestEffortAuditUsernamePseudonymizer pseudonymizer;

  private Logger logger;
  private ListAppender<ILoggingEvent> logAppender;

  @BeforeEach
  void setUp() {
    delegate = mock(AuditUsernamePseudonymizer.class);
    meterRegistry = new SimpleMeterRegistry();

    pseudonymizer = new BestEffortAuditUsernamePseudonymizer(
        delegate,
        meterRegistry
    );

    logger = (Logger) LoggerFactory.getLogger(
        BestEffortAuditUsernamePseudonymizer.class
    );

    logAppender = new ListAppender<>();
    logAppender.start();
    logger.addAppender(logAppender);
  }

  @AfterEach
  void tearDown() {
    logger.detachAppender(logAppender);
    logAppender.stop();
    meterRegistry.close();
  }

  @Nested
  @DisplayName("Successful pseudonymization")
  class SuccessfulPseudonymizationTests {

    @Test
    @DisplayName("Should return the pseudonym produced by the delegate")
    void shouldReturnPseudonymProducedByDelegate() {
      when(delegate.pseudonymize(ATTEMPTED_USERNAME))
          .thenReturn(USERNAME_PSEUDONYM);

      String result = pseudonymizer.pseudonymize(ATTEMPTED_USERNAME);

      assertEquals(USERNAME_PSEUDONYM, result);
      assertEquals(0.0, failureCount());
      assertTrueNoErrorLogs();

      verify(delegate).pseudonymize(ATTEMPTED_USERNAME);
    }
  }

  @Nested
  @DisplayName("Failure handling")
  class FailureHandlingTests {

    @Test
    @DisplayName("Should return unknown entity ID when pseudonymization fails")
    void shouldReturnUnknownEntityIdWhenPseudonymizationFails() {
      doThrow(new IllegalStateException(SENSITIVE_EXCEPTION_MESSAGE))
          .when(delegate).pseudonymize(ATTEMPTED_USERNAME);

      String result = pseudonymizer.pseudonymize(ATTEMPTED_USERNAME);

      assertEquals(DetachedAuditRecord.UNKNOWN_ENTITY_ID, result);

      verify(delegate).pseudonymize(ATTEMPTED_USERNAME);
    }

    @Test
    @DisplayName("Should increment failure metric when pseudonymization fails")
    void shouldIncrementFailureMetricWhenPseudonymizationFails() {
      doThrow(new IllegalStateException(SENSITIVE_EXCEPTION_MESSAGE))
          .when(delegate).pseudonymize(ATTEMPTED_USERNAME);

      pseudonymizer.pseudonymize(ATTEMPTED_USERNAME);

      assertEquals(1.0, failureCount());
    }

    @Test
    @DisplayName("Should sanitize failure logs without exposing the original exception")
    void shouldSanitizeFailureLogs() {
      doThrow(new IllegalStateException(SENSITIVE_EXCEPTION_MESSAGE))
          .when(delegate).pseudonymize(ATTEMPTED_USERNAME);

      pseudonymizer.pseudonymize(ATTEMPTED_USERNAME);

      List<ILoggingEvent> errorEvents = logAppender.list.stream()
          .filter(event -> event.getLevel().equals(Level.ERROR))
          .toList();

      assertEquals(1, errorEvents.size());

      ILoggingEvent errorEvent = errorEvents.getFirst();
      String formattedMessage = errorEvent.getFormattedMessage();

      assertEquals(
          "Could not pseudonymize the attempted username for audit",
          formattedMessage
      );

      assertFalse(formattedMessage.contains(SENSITIVE_EXCEPTION_MESSAGE));

      assertNull(
          errorEvent.getThrowableProxy(),
          "The log event should not contain the original exception."
      );

      assertEquals(1.0, failureCount());
    }
  }

  private double failureCount() {
    return meterRegistry.get(PSEUDONYMIZATION_FAILURES_METRIC)
        .counter()
        .count();
  }

  private void assertTrueNoErrorLogs() {
    List<ILoggingEvent> errorEvents = logAppender.list.stream()
        .filter(event -> event.getLevel().equals(Level.ERROR))
        .toList();

    assertEquals(0, errorEvents.size());
  }
}
