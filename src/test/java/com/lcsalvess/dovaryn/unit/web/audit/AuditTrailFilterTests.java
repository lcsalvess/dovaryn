package com.lcsalvess.dovaryn.unit.web.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.exception.transaction.InsufficientBalanceException;
import com.lcsalvess.dovaryn.service.audit.recording.AuditTrailRecorder;
import com.lcsalvess.dovaryn.support.factory.UserTestFactory;
import com.lcsalvess.dovaryn.web.audit.AuditTrailFilter;
import com.lcsalvess.dovaryn.web.audit.request.AuditRequestAttributes;
import com.lcsalvess.dovaryn.web.filter.CorrelationIdFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@ExtendWith(MockitoExtension.class)
@DisplayName("AuditTrailFilter")
class AuditTrailFilterTests {

  private static final String PATH =
      "/api/v1/transactions/withdrawals";

  private static final String IP = "192.0.2.10";

  @Mock
  private AuditTrailRecorder recorder;

  private AuditTrailFilter filter;
  private User actor;

  @BeforeEach
  void setUp() {
    filter = new AuditTrailFilter(recorder);

    actor = UserTestFactory.userBuilder()
        .withId(7L)
        .build();
  }

  private MockHttpServletRequest request(String method) {
    MockHttpServletRequest request =
        new MockHttpServletRequest(method, PATH);

    request.setRemoteAddr(IP);
    request.setAttribute(
        AuditRequestAttributes.AUTHENTICATED_USER,
        actor
    );

    return request;
  }

  private MockHttpServletResponse run(
      MockHttpServletRequest request,
      int status
  ) throws Exception {
    MockHttpServletResponse response =
        new MockHttpServletResponse();

    FilterChain chain = (req, res) ->
        ((HttpServletResponse) res).setStatus(status);

    filter.doFilter(request, response, chain);

    return response;
  }

  @Nested
  @DisplayName("Request delegation")
  class RequestDelegationTests {

    @Test
    @DisplayName("Should delegate the selected request with its authenticated actor")
    void shouldDelegateSelectedRequest() throws Exception {
      MockHttpServletResponse response = run(
          request("POST"),
          201
      );

      assertEquals(201, response.getStatus());

      verify(recorder).recordHttpRequestCompleted(
          eq(actor),
          eq("POST"),
          eq(PATH),
          eq(IP),
          eq(201),
          isNull(),
          isNull()
      );

      verifyNoMoreInteractions(recorder);
    }

    @Test
    @DisplayName("Should not delegate requests rejected by the selection policy")
    void shouldNotDelegateUnselectedRequest() throws Exception {
      run(request("GET"), 200);

      verifyNoInteractions(recorder);
    }

    @Test
    @DisplayName("Should normalize unknown HTTP methods before delegation")
    void shouldNormalizeUnknownMethods() throws Exception {
      run(request("FOO"), 403);

      verify(recorder).recordHttpRequestCompleted(
          eq(actor),
          eq("OTHER"),
          eq(PATH),
          eq(IP),
          eq(403),
          eq("FORBIDDEN"),
          isNull()
      );

      verifyNoMoreInteractions(recorder);
    }

    @Test
    @DisplayName("Should preserve the correlation ID from the response header")
    void shouldForwardCorrelationIdFromResponseHeader() throws Exception {
      UUID correlationId = UUID.randomUUID();

      MockHttpServletRequest request = request("GET");
      MockHttpServletResponse response =
          new MockHttpServletResponse();

      FilterChain chain = (req, res) -> {
        ((HttpServletResponse) res).setHeader(
            CorrelationIdFilter.CORRELATION_ID_HEADER,
            correlationId.toString()
        );

        ((HttpServletResponse) res).setStatus(403);
      };

      filter.doFilter(request, response, chain);

      verify(recorder).recordHttpRequestCompleted(
          eq(actor),
          eq("GET"),
          eq(PATH),
          eq(IP),
          eq(403),
          eq("FORBIDDEN"),
          eq(correlationId)
      );

      verifyNoMoreInteractions(recorder);
    }

    @Test
    @DisplayName("Should ignore a malformed correlation ID")
    void shouldIgnoreMalformedCorrelationId() throws Exception {
      MockHttpServletRequest request = request("GET");
      MockHttpServletResponse response =
          new MockHttpServletResponse();

      FilterChain chain = (req, res) -> {
        ((HttpServletResponse) res).setHeader(
            CorrelationIdFilter.CORRELATION_ID_HEADER,
            "not-a-uuid"
        );

        ((HttpServletResponse) res).setStatus(403);
      };

      filter.doFilter(request, response, chain);

      verify(recorder).recordHttpRequestCompleted(
          eq(actor),
          eq("GET"),
          eq(PATH),
          eq(IP),
          eq(403),
          eq("FORBIDDEN"),
          isNull()
      );

      verifyNoMoreInteractions(recorder);
    }
  }

  @Nested
  @DisplayName("Exception handling")
  class ExceptionHandlingTests {

    @Test
    @DisplayName("Should record the outcome when the filter chain throws")
    void shouldRecordOutcomeWhenChainThrows() {
      IllegalStateException originalFailure =
          new IllegalStateException("boom");

      FilterChain chain = (req, res) -> {
        throw originalFailure;
      };

      IllegalStateException thrown = assertThrows(
          IllegalStateException.class,
          () -> filter.doFilter(
              request("POST"),
              new MockHttpServletResponse(),
              chain
          )
      );

      assertSame(originalFailure, thrown);

      verify(recorder).recordHttpRequestCompleted(
          eq(actor),
          eq("POST"),
          eq(PATH),
          eq(IP),
          eq(500),
          eq("INTERNAL_ERROR"),
          isNull()
      );

      verifyNoMoreInteractions(recorder);
    }

    @Test
    @DisplayName(
        "Should prefer the exception captured by MVC over the escaped exception"
    )
    void shouldPreferCapturedExceptionOverEscapedException() {
      InsufficientBalanceException capturedFailure =
          new InsufficientBalanceException("insufficient");

      IllegalStateException escapedFailure =
          new IllegalStateException("escaped");

      FilterChain chain = (req, res) -> {
        req.setAttribute(
            AuditRequestAttributes.FAILURE_EXCEPTION,
            capturedFailure
        );

        throw escapedFailure;
      };

      IllegalStateException thrown = assertThrows(
          IllegalStateException.class,
          () -> filter.doFilter(
              request("POST"),
              new MockHttpServletResponse(),
              chain
          )
      );

      assertSame(escapedFailure, thrown);

      verify(recorder).recordHttpRequestCompleted(
          eq(actor),
          eq("POST"),
          eq(PATH),
          eq(IP),
          eq(500),
          eq("INSUFFICIENT_BALANCE"),
          isNull()
      );

      verifyNoMoreInteractions(recorder);
    }

    @Test
    @DisplayName("Should preserve the original exception when audit recording fails")
    void shouldPreserveOriginalExceptionWhenAuditRecordingFails() {
      IllegalStateException originalFailure =
          new IllegalStateException("original failure");

      doThrow(new IllegalStateException("sensitive audit failure"))
          .when(recorder)
          .recordHttpRequestCompleted(
              eq(actor),
              eq("POST"),
              eq(PATH),
              eq(IP),
              eq(500),
              eq("INTERNAL_ERROR"),
              isNull()
          );

      FilterChain chain = (req, res) -> {
        throw originalFailure;
      };

      IllegalStateException thrown = assertThrows(
          IllegalStateException.class,
          () -> filter.doFilter(
              request("POST"),
              new MockHttpServletResponse(),
              chain
          )
      );

      assertSame(originalFailure, thrown);

      verify(recorder).recordHttpRequestCompleted(
          eq(actor),
          eq("POST"),
          eq(PATH),
          eq(IP),
          eq(500),
          eq("INTERNAL_ERROR"),
          isNull()
      );

      verifyNoMoreInteractions(recorder);
    }
  }

  @Nested
  @DisplayName("Failure logging")
  class FailureLoggingTests {

    private static final String SENSITIVE_EXCEPTION_MESSAGE =
        "Sensitive audit storage detail";

    private Logger logger;
    private Level previousLogLevel;
    private ListAppender<ILoggingEvent> logAppender;

    @BeforeEach
    void setUpLogCapture() {
      logger = (Logger) LoggerFactory.getLogger(
          AuditTrailFilter.class
      );

      previousLogLevel = logger.getLevel();
      logger.setLevel(Level.WARN);

      logAppender = new ListAppender<>();
      logAppender.setContext(
          (LoggerContext) LoggerFactory.getILoggerFactory()
      );
      logAppender.start();

      logger.addAppender(logAppender);
    }

    @AfterEach
    void tearDownLogCapture() {
      logger.detachAppender(logAppender);
      logAppender.stop();
      logger.setLevel(previousLogLevel);
    }

    @Test
    @DisplayName("Should log audit failures without sensitive details")
    void shouldLogAuditFailureWithoutSensitiveDetails() throws Exception {
      doThrow(
          new IllegalStateException(SENSITIVE_EXCEPTION_MESSAGE)
      )
          .when(recorder)
          .recordHttpRequestCompleted(
              eq(actor),
              eq("POST"),
              eq(PATH),
              eq(IP),
              eq(201),
              isNull(),
              isNull()
          );

      MockHttpServletResponse response = run(
          request("POST"),
          201
      );

      assertEquals(201, response.getStatus());

      List<ILoggingEvent> warnEvents = logAppender.list.stream()
          .filter(event -> event.getLevel().equals(Level.WARN))
          .toList();

      assertEquals(1, warnEvents.size());
      assertEquals(1, logAppender.list.size());

      ILoggingEvent warnEvent = warnEvents.getFirst();
      String message = warnEvent.getFormattedMessage();

      assertEquals(
          "Could not record the HTTP outcome in the audit trail: "
              + "exceptionType=IllegalStateException",
          message
      );

      assertFalse(message.contains(SENSITIVE_EXCEPTION_MESSAGE));
      assertNull(warnEvent.getThrowableProxy());

      verify(recorder).recordHttpRequestCompleted(
          eq(actor),
          eq("POST"),
          eq(PATH),
          eq(IP),
          eq(201),
          isNull(),
          isNull()
      );

      verifyNoMoreInteractions(recorder);
    }
  }
}
