package com.lcsalvess.dovaryn.unit.service.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.lcsalvess.dovaryn.context.correlation.CorrelationIdContext;
import com.lcsalvess.dovaryn.entity.audit.AuditActorType;
import com.lcsalvess.dovaryn.entity.audit.AuditEntityType;
import com.lcsalvess.dovaryn.entity.audit.AuditEvent;
import com.lcsalvess.dovaryn.entity.audit.AuditEventType;
import com.lcsalvess.dovaryn.entity.audit.AuditOutcome;
import com.lcsalvess.dovaryn.repository.audit.AuditEventRepository;
import com.lcsalvess.dovaryn.service.audit.AuditService;
import com.lcsalvess.dovaryn.service.audit.recording.event.DetachedAuditRecord;
import com.lcsalvess.dovaryn.service.security.CurrentUserService;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("AuditService.recordDetached")
class DetachedRecordingTests {

  private static final Instant NOW = Instant.parse("2026-11-01T13:30:00Z");

  private static final Clock CLOCK =
      Clock.fixed(NOW, ZoneId.of("America/Sao_Paulo"));

  private static final InetAddress IP = ipv4Address();

  @Mock
  private AuditEventRepository auditEventRepository;

  @Mock
  private CurrentUserService currentUserService;

  private AuditService auditService;

  @BeforeEach
  void setUp() {
    CorrelationIdContext.clear();

    auditService = new AuditService(
        auditEventRepository,
        currentUserService,
        CLOCK
    );
  }

  @AfterEach
  void tearDown() {
    CorrelationIdContext.clear();
  }

  private static InetAddress ipv4Address() {
    try {
      return InetAddress.getByAddress(
          new byte[] {
              (byte) 192,
              (byte) 0,
              (byte) 2,
              (byte) 10
          }
      );
    } catch (UnknownHostException exception) {
      throw new ExceptionInInitializerError(exception);
    }
  }

  private static DetachedAuditRecord record(UUID correlationId) {
    return DetachedAuditRecord.builder()
        .eventType(AuditEventType.OPERATION_FAILED)
        .outcome(AuditOutcome.FAILURE)
        .actorType(AuditActorType.USER)
        .actorUserId(7L)
        .actorUsername("jane.doe")
        .entityType(AuditEntityType.ENDPOINT)
        .entityId("POST /api/v1/transactions/withdrawals")
        .reason("INSUFFICIENT_BALANCE")
        .ipAddress(IP)
        .httpStatus(409)
        .correlationId(correlationId)
        .build();
  }

  private AuditEvent saved() {
    ArgumentCaptor<AuditEvent> captor =
        ArgumentCaptor.forClass(AuditEvent.class);

    verify(auditEventRepository).save(captor.capture());

    return captor.getValue();
  }

  @Test
  @DisplayName("Should persist every field of the record with the service clock")
  void shouldPersistAllFields() {
    UUID correlationId = UUID.randomUUID();

    auditService.recordDetached(record(correlationId));

    AuditEvent event = saved();

    assertEquals(AuditEventType.OPERATION_FAILED, event.getEventType());
    assertEquals(AuditOutcome.FAILURE, event.getOutcome());
    assertEquals(AuditActorType.USER, event.getActorType());
    assertEquals(7L, event.getActorUserId());
    assertEquals("jane.doe", event.getActorUsername());
    assertEquals(AuditEntityType.ENDPOINT, event.getEntityType());
    assertEquals(
        "POST /api/v1/transactions/withdrawals",
        event.getEntityId()
    );
    assertEquals("INSUFFICIENT_BALANCE", event.getReason());
    assertEquals(IP, event.getIpAddress());
    assertEquals(409, event.getHttpStatus());
    assertEquals(correlationId, event.getCorrelationId());
    assertEquals(NOW, event.getCreatedAt());
  }

  @Test
  @DisplayName("Should not read the actor from the security context")
  void shouldNotUseCurrentUser() {
    auditService.recordDetached(record(null));

    saved();

    verifyNoInteractions(currentUserService);
  }

  @Test
  @DisplayName("Should prefer the correlation ID of the record over the current context")
  void shouldPreferRecordCorrelationId() {
    UUID fromRecord = UUID.randomUUID();

    CorrelationIdContext.set(UUID.randomUUID());

    auditService.recordDetached(record(fromRecord));

    assertEquals(fromRecord, saved().getCorrelationId());
  }

  @Test
  @DisplayName("Should fall back to the current correlation context")
  void shouldFallBackToCorrelationContext() {
    UUID fromContext = UUID.randomUUID();

    CorrelationIdContext.set(fromContext);

    auditService.recordDetached(record(null));

    assertEquals(fromContext, saved().getCorrelationId());
  }

  @Test
  @DisplayName("Should store no correlation id when there is none")
  void shouldStoreNoCorrelationId() {
    auditService.recordDetached(record(null));

    assertNull(saved().getCorrelationId());
  }
}
