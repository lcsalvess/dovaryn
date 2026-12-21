package com.lcsalvess.dovaryn.unit.service.audit.recording;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.benmanes.caffeine.cache.Ticker;
import com.lcsalvess.dovaryn.entity.audit.AuditActorType;
import com.lcsalvess.dovaryn.entity.audit.AuditEntityType;
import com.lcsalvess.dovaryn.entity.audit.AuditEventType;
import com.lcsalvess.dovaryn.entity.audit.AuditOutcome;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.exception.security.RateLimitScope;
import com.lcsalvess.dovaryn.properties.audit.AuditPseudonymizationProperties;
import com.lcsalvess.dovaryn.service.audit.AuditService;
import com.lcsalvess.dovaryn.service.audit.recording.AuditTrailRecorder;
import com.lcsalvess.dovaryn.service.audit.recording.deduplication.AuditEventDeduplicator;
import com.lcsalvess.dovaryn.service.audit.recording.event.AuditEventFactory;
import com.lcsalvess.dovaryn.service.audit.recording.event.DetachedAuditRecord;
import com.lcsalvess.dovaryn.service.audit.recording.pseudonymization.AuditUsernamePseudonymizer;
import com.lcsalvess.dovaryn.service.audit.recording.pseudonymization.BestEffortAuditUsernamePseudonymizer;
import com.lcsalvess.dovaryn.service.audit.recording.writing.AuditEventWriter;
import com.lcsalvess.dovaryn.support.factory.UserTestFactory;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("AuditTrailRecorder")
class AuditTrailRecorderTests {

  private static final String IP = "192.0.2.10";

  private static final String TEST_KEY =
      "MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE=";

  @Mock
  private AuditService auditService;

  private SimpleMeterRegistry meterRegistry;
  private AtomicLong tickerNanos;
  private AuditUsernamePseudonymizer pseudonymizer;
  private AuditTrailRecorder recorder;
  private User actor;

  @BeforeEach
  void setUp() {
    meterRegistry = new SimpleMeterRegistry();
    tickerNanos = new AtomicLong();

    pseudonymizer = new AuditUsernamePseudonymizer(
        new AuditPseudonymizationProperties(TEST_KEY)
    );

    recorder = createRecorder(pseudonymizer);

    actor = UserTestFactory.userBuilder()
        .withId(7L)
        .build();
  }

  private AuditTrailRecorder createRecorder(
      AuditUsernamePseudonymizer delegate
  ) {
    Ticker ticker = tickerNanos::get;

    return new AuditTrailRecorder(
        new AuditEventFactory(),
        new BestEffortAuditUsernamePseudonymizer(
            delegate,
            meterRegistry
        ),
        new AuditEventDeduplicator(
            meterRegistry,
            ticker
        ),
        new AuditEventWriter(
            auditService,
            meterRegistry,
            ticker
        )
    );
  }

  @AfterEach
  void tearDown() {
    meterRegistry.close();
  }

  private DetachedAuditRecord lastRecord() {
    ArgumentCaptor<DetachedAuditRecord> captor =
        ArgumentCaptor.forClass(DetachedAuditRecord.class);

    verify(auditService).recordDetached(captor.capture());

    return captor.getValue();
  }

  private double counter(String name) {
    return meterRegistry.get(name).counter().count();
  }

  private void advanceTime(Duration duration) {
    tickerNanos.addAndGet(duration.toNanos());
  }

  @Nested
  @DisplayName("Login recording")
  class LoginRecordingTests {

    @Test
    @DisplayName("Should record a successful login for the authenticated user")
    void shouldRecordLoginSuccess() {
      recorder.recordLoginSuccess(actor, IP);

      DetachedAuditRecord record = lastRecord();

      assertEquals(AuditEventType.LOGIN_SUCCESS, record.eventType());
      assertEquals(AuditOutcome.SUCCESS, record.outcome());
      assertEquals(AuditActorType.USER, record.actorType());
      assertEquals(7L, record.actorUserId());
      assertEquals(actor.getUsername(), record.actorUsername());
      assertEquals(AuditEntityType.AUTHENTICATION, record.entityType());
      assertEquals(actor.getUsername(), record.entityId());
      assertEquals(IP, record.ipAddress().getHostAddress());
      assertNull(record.reason());

      verify(auditService).recordDetached(any());
    }

    @Test
    @DisplayName("Should record a failed login with a pseudonymized username")
    void shouldRecordLoginFailure() {
      recorder.recordLoginFailure(
          "ghost",
          IP,
          "INVALID_CREDENTIALS"
      );

      DetachedAuditRecord record = lastRecord();

      assertEquals(AuditEventType.LOGIN_FAILURE, record.eventType());
      assertEquals(AuditOutcome.FAILURE, record.outcome());
      assertEquals(AuditActorType.ANONYMOUS, record.actorType());
      assertNull(record.actorUserId());
      assertNull(record.actorUsername());
      assertEquals(AuditEntityType.AUTHENTICATION, record.entityType());
      assertEquals(
          pseudonymizer.pseudonymize("ghost"),
          record.entityId()
      );
      assertEquals("INVALID_CREDENTIALS", record.reason());
      assertEquals(IP, record.ipAddress().getHostAddress());
    }

    @Test
    @DisplayName("Should record a blocked login with a pseudonymized username")
    void shouldRecordLoginBlocked() {
      recorder.recordLoginBlocked(
          "ghost",
          IP,
          RateLimitScope.USERNAME_AND_IP
      );

      DetachedAuditRecord record = lastRecord();

      assertEquals(AuditEventType.LOGIN_BLOCKED, record.eventType());
      assertEquals(AuditOutcome.DENIED, record.outcome());
      assertEquals(AuditActorType.ANONYMOUS, record.actorType());
      assertNull(record.actorUserId());
      assertNull(record.actorUsername());
      assertEquals(AuditEntityType.AUTHENTICATION, record.entityType());
      assertEquals(
          pseudonymizer.pseudonymize("ghost"),
          record.entityId()
      );
      assertEquals("RATE_LIMIT_USERNAME_AND_IP", record.reason());
      assertEquals(429, record.httpStatus());
      assertEquals(IP, record.ipAddress().getHostAddress());
    }

    @Test
    @DisplayName("Should not persist the attempted username in plaintext")
    void shouldNotPersistAttemptedUsernameInPlaintext() {
      recorder.recordLoginFailure(
          "ghost",
          IP,
          "INVALID_CREDENTIALS"
      );

      DetachedAuditRecord record = lastRecord();

      assertFalse(record.entityId().contains("ghost"));
      assertNull(record.actorUsername());
    }

    @Test
    @DisplayName("Should record a failed login when pseudonymization fails")
    void shouldRecordLoginFailureWhenPseudonymizationFails() {
      AuditUsernamePseudonymizer failingPseudonymizer =
          mock(AuditUsernamePseudonymizer.class);

      when(failingPseudonymizer.pseudonymize("ghost"))
          .thenThrow(new IllegalStateException("sensitive failure"));

      AuditTrailRecorder failingRecorder =
          createRecorder(failingPseudonymizer);

      failingRecorder.recordLoginFailure(
          "ghost",
          IP,
          "INVALID_CREDENTIALS"
      );

      DetachedAuditRecord record = lastRecord();

      assertEquals(AuditEventType.LOGIN_FAILURE, record.eventType());
      assertEquals(AuditActorType.ANONYMOUS, record.actorType());
      assertEquals("UNKNOWN", record.entityId());
      assertEquals("INVALID_CREDENTIALS", record.reason());

      assertEquals(
          1.0,
          counter("audit.detached.pseudonymization.failures")
      );

      assertEquals(0.0, counter("audit.detached.write.failures"));
    }
  }

  @Nested
  @DisplayName("Login block deduplication")
  class LoginBlockDeduplicationTests {

    @Test
    @DisplayName("Should record repeated blocks only once within the window")
    void shouldDeduplicateRepeatedBlocks() {
      for (int i = 0; i < 3; i++) {
        recorder.recordLoginBlocked(
            "ghost",
            IP,
            RateLimitScope.USERNAME_AND_IP
        );
      }

      verify(auditService, times(1)).recordDetached(any());

      assertEquals(
          2.0,
          counter("audit.detached.deduplicated")
      );
    }

    @Test
    @DisplayName("Should record the block again after the window expires")
    void shouldRecordBlockAgainAfterWindowExpires() {
      recorder.recordLoginBlocked(
          "ghost",
          IP,
          RateLimitScope.USERNAME
      );

      advanceTime(Duration.ofMinutes(1).plusNanos(1));

      recorder.recordLoginBlocked(
          "ghost",
          IP,
          RateLimitScope.USERNAME
      );

      verify(auditService, times(2)).recordDetached(any());
    }

    @Test
    @DisplayName("Should deduplicate client IP blocks regardless of username")
    void shouldDeduplicateClientIpBlocksAcrossUsernames() {
      recorder.recordLoginBlocked(
          "first-user",
          IP,
          RateLimitScope.CLIENT_IP
      );

      recorder.recordLoginBlocked(
          "second-user",
          IP,
          RateLimitScope.CLIENT_IP
      );

      recorder.recordLoginBlocked(
          "third-user",
          IP,
          RateLimitScope.CLIENT_IP
      );

      verify(auditService, times(1)).recordDetached(any());
      assertEquals(2.0, counter("audit.detached.deduplicated"));
    }

    @Test
    @DisplayName("Should keep blocks from different scopes and subjects apart")
    void shouldNotDeduplicateDifferentSubjects() {
      recorder.recordLoginBlocked(
          "a",
          IP,
          RateLimitScope.USERNAME
      );

      recorder.recordLoginBlocked(
          "b",
          IP,
          RateLimitScope.USERNAME
      );

      recorder.recordLoginBlocked(
          "a",
          "192.0.2.11",
          RateLimitScope.USERNAME_AND_IP
      );

      recorder.recordLoginBlocked(
          "a",
          "192.0.2.12",
          RateLimitScope.USERNAME_AND_IP
      );

      recorder.recordLoginBlocked(
          "a",
          IP,
          RateLimitScope.USER_ID
      );

      verify(auditService, times(5)).recordDetached(any());
    }

    @Test
    @DisplayName("Should deduplicate blocks regardless of username case")
    void shouldDeduplicateBlocksIgnoringUsernameCase() {
      recorder.recordLoginBlocked(
          "Ghost",
          IP,
          RateLimitScope.USERNAME
      );

      recorder.recordLoginBlocked(
          "GHOST",
          IP,
          RateLimitScope.USERNAME
      );

      recorder.recordLoginBlocked(
          "ghost",
          IP,
          RateLimitScope.USERNAME
      );

      verify(auditService, times(1)).recordDetached(any());
      assertEquals(2.0, counter("audit.detached.deduplicated"));
    }

    @Test
    @DisplayName("Should retry a blocked event after a failed write")
    void shouldRetryBlockedEventAfterWriteFailure() {
      doThrow(new IllegalStateException("audit write failed"))
          .doNothing()
          .when(auditService).recordDetached(any());

      recorder.recordLoginBlocked(
          "ghost",
          IP,
          RateLimitScope.USERNAME
      );

      recorder.recordLoginBlocked(
          "ghost",
          IP,
          RateLimitScope.USERNAME
      );

      recorder.recordLoginBlocked(
          "ghost",
          IP,
          RateLimitScope.USERNAME
      );

      verify(auditService, times(2)).recordDetached(any());

      assertEquals(1.0, counter("audit.detached.write.failures"));
      assertEquals(1.0, counter("audit.detached.deduplicated"));
    }

    @Test
    @DisplayName("Should preserve the original IP in deduplication when parsing fails")
    void shouldUseOriginalIpWhenParsingBlockedLoginIpFails() {
      recorder.recordLoginBlocked(
          "ghost",
          "invalid-host",
          RateLimitScope.USERNAME
      );

      recorder.recordLoginBlocked(
          "ghost",
          "invalid-host",
          RateLimitScope.USERNAME
      );

      verify(auditService, times(1)).recordDetached(any());

      assertEquals(1.0, counter("audit.detached.deduplicated"));

      DetachedAuditRecord record = lastRecord();

      assertNull(record.ipAddress());
      assertEquals("RATE_LIMIT_USERNAME", record.reason());
    }
  }

  @Nested
  @DisplayName("HTTP request recording")
  class HttpRequestRecordingTests {

    @Test
    @DisplayName("Should record a successful HTTP response for an authenticated user")
    void shouldRecordSuccessfulHttpResponse() {
      UUID correlationId = UUID.randomUUID();

      recorder.recordHttpRequestCompleted(
          actor,
          "POST",
          "/api/v1/clients",
          IP,
          201,
          null,
          correlationId
      );

      DetachedAuditRecord record = lastRecord();

      assertEquals(
          AuditEventType.HTTP_REQUEST_COMPLETED,
          record.eventType()
      );
      assertEquals(AuditOutcome.SUCCESS, record.outcome());
      assertEquals(AuditActorType.USER, record.actorType());
      assertEquals(7L, record.actorUserId());
      assertEquals(actor.getUsername(), record.actorUsername());
      assertEquals(AuditEntityType.ENDPOINT, record.entityType());
      assertEquals("POST /api/v1/clients", record.entityId());
      assertEquals(201, record.httpStatus());
      assertNull(record.reason());
      assertEquals(IP, record.ipAddress().getHostAddress());
      assertEquals(correlationId, record.correlationId());
    }

    @Test
    @DisplayName("Should record an unauthorized response for an anonymous request")
    void shouldRecordUnauthorizedHttpResponse() {
      UUID correlationId = UUID.randomUUID();

      recorder.recordHttpRequestCompleted(
          null,
          "POST",
          "/api/v1/auth/login",
          IP,
          401,
          null,
          correlationId
      );

      DetachedAuditRecord record = lastRecord();

      assertEquals(
          AuditEventType.HTTP_REQUEST_COMPLETED,
          record.eventType()
      );
      assertEquals(AuditOutcome.DENIED, record.outcome());
      assertEquals(AuditActorType.ANONYMOUS, record.actorType());
      assertNull(record.actorUserId());
      assertNull(record.actorUsername());
      assertEquals("UNAUTHORIZED", record.reason());
      assertEquals(401, record.httpStatus());
      assertEquals(correlationId, record.correlationId());
    }

    @Test
    @DisplayName("Should preserve the supplied business failure reason")
    void shouldPreserveBusinessFailureReason() {
      UUID correlationId = UUID.randomUUID();

      recorder.recordHttpRequestCompleted(
          actor,
          "POST",
          "/api/v1/transactions/withdrawals",
          IP,
          409,
          "INSUFFICIENT_BALANCE",
          correlationId
      );

      DetachedAuditRecord record = lastRecord();

      assertEquals(
          AuditEventType.HTTP_REQUEST_COMPLETED,
          record.eventType()
      );
      assertEquals(AuditOutcome.FAILURE, record.outcome());
      assertEquals("INSUFFICIENT_BALANCE", record.reason());
      assertEquals(409, record.httpStatus());
      assertEquals(correlationId, record.correlationId());
    }

    @Test
    @DisplayName("Should record a server error with its generic reason")
    void shouldRecordHttpServerError() {
      recorder.recordHttpRequestCompleted(
          actor,
          "GET",
          "/api/v1/clients",
          IP,
          503,
          null,
          null
      );

      DetachedAuditRecord record = lastRecord();

      assertEquals(AuditOutcome.FAILURE, record.outcome());
      assertEquals("HTTP_SERVER_ERROR", record.reason());
      assertEquals(503, record.httpStatus());
    }
  }

  @Nested
  @DisplayName("HTTP failure deduplication")
  class HttpFailureDeduplicationTests {

    @Test
    @DisplayName("Should record repeated client errors only once within the window")
    void shouldDeduplicateRepeatedHttpClientErrors() {
      for (int i = 0; i < 3; i++) {
        recorder.recordHttpRequestCompleted(
            null,
            "POST",
            "/api/v1/auth/login",
            IP,
            400,
            null,
            null
        );
      }

      verify(auditService, times(1)).recordDetached(any());

      assertEquals(
          2.0,
          counter("audit.detached.deduplicated")
      );

      advanceTime(Duration.ofMinutes(1).plusNanos(1));

      recorder.recordHttpRequestCompleted(
          null,
          "POST",
          "/api/v1/auth/login",
          IP,
          400,
          null,
          null
      );

      verify(auditService, times(2)).recordDetached(any());
    }

    @Test
    @DisplayName("Should keep HTTP failures with different keys apart")
    void shouldNotDeduplicateDifferentHttpFailures() {
      recorder.recordHttpRequestCompleted(
          actor,
          "GET",
          "/api/v1/users/{id}",
          IP,
          403,
          null,
          null
      );

      recorder.recordHttpRequestCompleted(
          actor,
          "GET",
          "/api/v1/users/{id}",
          "192.0.2.11",
          403,
          null,
          null
      );

      recorder.recordHttpRequestCompleted(
          actor,
          "GET",
          "/api/v1/users/{id}",
          IP,
          404,
          null,
          null
      );

      verify(auditService, times(3)).recordDetached(any());
    }

    @Test
    @DisplayName("Should deduplicate HTTP failures separately for each authenticated user")
    void shouldDeduplicateHttpFailuresPerAuthenticatedUser() {
      User anotherActor = UserTestFactory.userBuilder()
          .withId(8L)
          .build();

      recorder.recordHttpRequestCompleted(
          actor,
          "GET",
          "/api/v1/users",
          IP,
          403,
          null,
          null
      );

      recorder.recordHttpRequestCompleted(
          actor,
          "GET",
          "/api/v1/users",
          IP,
          403,
          null,
          null
      );

      recorder.recordHttpRequestCompleted(
          anotherActor,
          "GET",
          "/api/v1/users",
          IP,
          403,
          null,
          null
      );

      verify(auditService, times(2)).recordDetached(any());

      assertEquals(
          1.0,
          counter("audit.detached.deduplicated")
      );
    }

    @Test
    @DisplayName("Should deduplicate HTTP failures when the actor has no ID")
    void shouldDeduplicateHttpFailuresWhenActorHasNoId() {
      User actorWithoutId = UserTestFactory.userBuilder().build();

      recorder.recordHttpRequestCompleted(
          actorWithoutId,
          "GET",
          "/api/v1/users",
          IP,
          403,
          null,
          null
      );

      recorder.recordHttpRequestCompleted(
          actorWithoutId,
          "GET",
          "/api/v1/users",
          IP,
          403,
          null,
          null
      );

      verify(auditService).recordDetached(any());

      assertEquals(
          1.0,
          counter("audit.detached.deduplicated")
      );
    }

    @ParameterizedTest
    @ValueSource(longs = {0L, -1L})
    @DisplayName("Should deduplicate HTTP failures when actor ID is non-positive")
    void shouldDeduplicateHttpFailuresWhenActorIdIsNonPositive(long actorId) {
      User actorWithoutValidId = UserTestFactory.userBuilder()
          .withId(actorId)
          .build();

      recorder.recordHttpRequestCompleted(
          actorWithoutValidId,
          "GET",
          "/api/v1/users",
          IP,
          403,
          null,
          null
      );

      recorder.recordHttpRequestCompleted(
          actorWithoutValidId,
          "GET",
          "/api/v1/users",
          IP,
          403,
          null,
          null
      );

      verify(auditService).recordDetached(any());

      assertEquals(
          1.0,
          counter("audit.detached.deduplicated")
      );
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 401, 500})
    @DisplayName("Should never deduplicate successes, unauthorized responses or server errors")
    void shouldNotDeduplicateOtherHttpOutcomes(int status) {
      recorder.recordHttpRequestCompleted(
          actor,
          "POST",
          "/api/v1/auth/login",
          IP,
          status,
          null,
          null
      );

      recorder.recordHttpRequestCompleted(
          actor,
          "POST",
          "/api/v1/auth/login",
          IP,
          status,
          null,
          null
      );

      verify(auditService, times(2)).recordDetached(any());
      assertEquals(0.0, counter("audit.detached.deduplicated"));
    }

    @Test
    @DisplayName("Should preserve the original IP in HTTP failure deduplication when parsing fails")
    void shouldUseOriginalIpWhenParsingHttpFailureIpFails() {
      recorder.recordHttpRequestCompleted(
          null,
          "POST",
          "/api/v1/clients",
          "invalid-host",
          400,
          null,
          null
      );

      recorder.recordHttpRequestCompleted(
          null,
          "POST",
          "/api/v1/clients",
          "invalid-host",
          400,
          null,
          null
      );

      verify(auditService).recordDetached(any());

      assertEquals(
          1.0,
          counter("audit.detached.deduplicated")
      );

      assertNull(lastRecord().ipAddress());
    }

    @Test
    @DisplayName("Should retry an HTTP failure after a failed write")
    void shouldRetryHttpFailureAfterWriteFailure() {
      doThrow(new IllegalStateException("audit write failed"))
          .doNothing()
          .when(auditService).recordDetached(any());

      recorder.recordHttpRequestCompleted(
          null,
          "POST",
          "/api/v1/clients",
          IP,
          400,
          null,
          null
      );

      recorder.recordHttpRequestCompleted(
          null,
          "POST",
          "/api/v1/clients",
          IP,
          400,
          null,
          null
      );

      verify(auditService, times(2)).recordDetached(any());

      assertEquals(
          1.0,
          counter("audit.detached.write.failures")
      );

      assertEquals(
          0.0,
          counter("audit.detached.deduplicated")
      );
    }
  }

  @Nested
  @DisplayName("Daily yield run recording")
  class YieldRunRecordingTests {

    @Test
    @DisplayName("Should record a daily yield run as a system event")
    void shouldRecordYieldRun() {
      LocalDate referenceDate = LocalDate.of(2026, 11, 13);

      recorder.recordYieldRun(
          referenceDate,
          AuditOutcome.FAILURE,
          "COMPLETED_WITH_FAILURES"
      );

      DetachedAuditRecord record = lastRecord();

      assertEquals(AuditEventType.YIELD_RUN, record.eventType());
      assertEquals(AuditOutcome.FAILURE, record.outcome());
      assertEquals(AuditActorType.SYSTEM, record.actorType());
      assertNull(record.actorUserId());
      assertNull(record.actorUsername());
      assertEquals(AuditEntityType.YIELD_RUN, record.entityType());
      assertEquals(referenceDate.toString(), record.entityId());
      assertEquals("COMPLETED_WITH_FAILURES", record.reason());
      assertNull(record.ipAddress());
      assertNull(record.httpStatus());
      assertNull(record.correlationId());
    }
  }
}
