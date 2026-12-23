package com.lcsalvess.dovaryn.unit.service.audit.recording.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lcsalvess.dovaryn.entity.audit.AuditActorType;
import com.lcsalvess.dovaryn.entity.audit.AuditEntityType;
import com.lcsalvess.dovaryn.entity.audit.AuditEventType;
import com.lcsalvess.dovaryn.entity.audit.AuditOutcome;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.exception.security.RateLimitScope;
import com.lcsalvess.dovaryn.service.audit.recording.event.AuditEventFactory;
import com.lcsalvess.dovaryn.service.audit.recording.event.DetachedAuditRecord;
import com.lcsalvess.dovaryn.service.audit.recording.policy.AuditHttpOutcomePolicy;
import java.net.InetAddress;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;

@DisplayName("Audit event factory")
class EventFactoryTests {

  private static final InetAddress IP = InetAddress.getLoopbackAddress();

  private static final String USERNAME = "john.doe";
  private static final String USERNAME_PSEUDONYM = "username-pseudonym";
  private static final String CLIENT_METHOD = "GET";
  private static final String ENDPOINT = "/api/v1/accounts";
  private static final String FAILURE_REASON = "INVALID_CREDENTIALS";

  private static final LocalDate REFERENCE_DATE =
      LocalDate.of(2026, 12, 13);

  private final AuditEventFactory factory = new AuditEventFactory();

  @Nested
  @DisplayName("Login events")
  class LoginEventTests {

    @Test
    @DisplayName("Should build successful login event")
    void shouldBuildSuccessfulLoginEvent() {
      User user = mock(User.class);
      when(user.getId()).thenReturn(42L);
      when(user.getUsername()).thenReturn(USERNAME);

      DetachedAuditRecord expected = DetachedAuditRecord.builder()
          .eventType(AuditEventType.LOGIN_SUCCESS)
          .outcome(AuditOutcome.SUCCESS)
          .actorType(AuditActorType.USER)
          .actorUserId(42L)
          .actorUsername(USERNAME)
          .entityType(AuditEntityType.AUTHENTICATION)
          .entityId(USERNAME)
          .ipAddress(IP)
          .build();

      assertEquals(expected, factory.loginSuccess(user, IP));
    }

    @Test
    @DisplayName("Should build failed login event")
    void shouldBuildFailedLoginEvent() {
      DetachedAuditRecord expected = DetachedAuditRecord.builder()
          .eventType(AuditEventType.LOGIN_FAILURE)
          .outcome(AuditOutcome.FAILURE)
          .actorType(AuditActorType.ANONYMOUS)
          .entityType(AuditEntityType.AUTHENTICATION)
          .entityId(USERNAME_PSEUDONYM)
          .reason(FAILURE_REASON)
          .ipAddress(IP)
          .build();

      assertEquals(
          expected,
          factory.loginFailure(USERNAME_PSEUDONYM, IP, FAILURE_REASON)
      );
    }

    @Test
    @DisplayName("Should build blocked login event")
    void shouldBuildBlockedLoginEvent() {
      DetachedAuditRecord expected = DetachedAuditRecord.builder()
          .eventType(AuditEventType.LOGIN_BLOCKED)
          .outcome(AuditOutcome.DENIED)
          .actorType(AuditActorType.ANONYMOUS)
          .entityType(AuditEntityType.AUTHENTICATION)
          .entityId(USERNAME_PSEUDONYM)
          .reason("RATE_LIMIT_CLIENT_IP")
          .ipAddress(IP)
          .httpStatus(HttpStatus.TOO_MANY_REQUESTS.value())
          .build();

      assertEquals(
          expected,
          factory.loginBlocked(
              USERNAME_PSEUDONYM,
              IP,
              RateLimitScope.CLIENT_IP
          )
      );
    }
  }

  @Nested
  @DisplayName("Yield events")
  class YieldEventTests {

    @ParameterizedTest(name = "Should build yield event with outcome {0}")
    @CsvSource({
        "SUCCESS",
        "FAILURE",
        "DENIED"
    })
    @DisplayName("Should build yield event with the supplied outcome")
    void shouldBuildYieldEventWithSuppliedOutcome(AuditOutcome outcome) {
      DetachedAuditRecord expected = DetachedAuditRecord.builder()
          .eventType(AuditEventType.YIELD_RUN)
          .outcome(outcome)
          .actorType(AuditActorType.SYSTEM)
          .entityType(AuditEntityType.YIELD_RUN)
          .entityId(REFERENCE_DATE.toString())
          .reason(FAILURE_REASON)
          .build();

      assertEquals(
          expected,
          factory.yieldRun(REFERENCE_DATE, outcome, FAILURE_REASON)
      );
    }
  }

  @Nested
  @DisplayName("HTTP request events")
  class HttpRequestEventTests {

    @Test
    @DisplayName("Should build HTTP request event for authenticated user")
    void shouldBuildHttpRequestEventForAuthenticatedUser() {
      User actor = mock(User.class);
      when(actor.getId()).thenReturn(42L);
      when(actor.getUsername()).thenReturn(USERNAME);

      UUID correlationId = UUID.randomUUID();

      DetachedAuditRecord expected = DetachedAuditRecord.builder()
          .eventType(AuditEventType.HTTP_REQUEST_COMPLETED)
          .outcome(AuditOutcome.DENIED)
          .actorType(AuditActorType.USER)
          .actorUserId(42L)
          .actorUsername(USERNAME)
          .entityType(AuditEntityType.ENDPOINT)
          .entityId(CLIENT_METHOD + " " + ENDPOINT)
          .reason("FORBIDDEN")
          .ipAddress(IP)
          .httpStatus(403)
          .correlationId(correlationId)
          .build();

      assertEquals(
          expected,
          factory.httpRequestCompleted(
              actor,
              CLIENT_METHOD,
              ENDPOINT,
              IP,
              403,
              "FORBIDDEN",
              correlationId
          )
      );
    }

    @Test
    @DisplayName("Should build HTTP request event for anonymous actor")
    void shouldBuildHttpRequestEventForAnonymousActor() {
      UUID correlationId = UUID.randomUUID();

      DetachedAuditRecord expected = DetachedAuditRecord.builder()
          .eventType(AuditEventType.HTTP_REQUEST_COMPLETED)
          .outcome(AuditOutcome.FAILURE)
          .actorType(AuditActorType.ANONYMOUS)
          .entityType(AuditEntityType.ENDPOINT)
          .entityId(CLIENT_METHOD + " " + ENDPOINT)
          .reason("HTTP_CLIENT_ERROR")
          .ipAddress(IP)
          .httpStatus(400)
          .correlationId(correlationId)
          .build();

      assertEquals(
          expected,
          factory.httpRequestCompleted(
              null,
              CLIENT_METHOD,
              ENDPOINT,
              IP,
              400,
              "HTTP_CLIENT_ERROR",
              correlationId
          )
      );
    }

    @ParameterizedTest(name = "Should classify HTTP status {0} as {1}")
    @CsvSource({
        "200, SUCCESS",
        "302, SUCCESS",
        "400, FAILURE",
        "401, DENIED",
        "403, DENIED",
        "429, DENIED",
        "500, FAILURE"
    })
    @DisplayName("Should determine event outcome from HTTP status")
    void shouldDetermineOutcomeFromHttpStatus(
        int httpStatus,
        AuditOutcome expectedOutcome
    ) {
      String reason = AuditHttpOutcomePolicy.httpReasonOf(httpStatus, null);

      DetachedAuditRecord expected = DetachedAuditRecord.builder()
          .eventType(AuditEventType.HTTP_REQUEST_COMPLETED)
          .outcome(expectedOutcome)
          .actorType(AuditActorType.ANONYMOUS)
          .entityType(AuditEntityType.ENDPOINT)
          .entityId(CLIENT_METHOD + " " + ENDPOINT)
          .reason(reason)
          .ipAddress(IP)
          .httpStatus(httpStatus)
          .build();

      assertEquals(
          expected,
          factory.httpRequestCompleted(
              null,
              CLIENT_METHOD,
              ENDPOINT,
              IP,
              httpStatus,
              reason,
              null
          )
      );
    }
  }

  @Nested
  @DisplayName("HTTP reason resolution")
  class HttpReasonTests {

    @ParameterizedTest(name = "Should return null for successful HTTP status {0}")
    @CsvSource({
        "200",
        "201",
        "302",
        "399"
    })
    @DisplayName("Should not assign failure reason to successful responses")
    void shouldNotAssignFailureReasonToSuccessfulResponses(int httpStatus) {
      assertNull(
          AuditHttpOutcomePolicy.httpReasonOf(httpStatus, FAILURE_REASON)
      );
    }

    @ParameterizedTest(name = "Should resolve HTTP status {0} to {1}")
    @CsvSource({
        "401, UNAUTHORIZED",
        "403, FORBIDDEN",
        "429, RATE_LIMIT_EXCEEDED",
        "400, HTTP_CLIENT_ERROR",
        "500, HTTP_SERVER_ERROR",
        "100, HTTP_UNEXPECTED_STATUS"
    })
    @DisplayName("Should resolve default HTTP failure reasons")
    void shouldResolveDefaultHttpFailureReasons(
        int httpStatus,
        String expectedReason
    ) {
      assertEquals(
          expectedReason,
          AuditHttpOutcomePolicy.httpReasonOf(httpStatus, null)
      );
    }

    @Test
    @DisplayName("Should preserve supplied HTTP failure reason")
    void shouldPreserveSuppliedHttpFailureReason() {
      assertEquals(
          FAILURE_REASON,
          AuditHttpOutcomePolicy.httpReasonOf(400, FAILURE_REASON)
      );
    }

    @Test
    @DisplayName("Should use default reason when supplied reason is blank")
    void shouldUseDefaultReasonWhenSuppliedReasonIsBlank() {
      assertEquals(
          "FORBIDDEN",
          AuditHttpOutcomePolicy.httpReasonOf(403, " ")
      );
    }
  }
}
