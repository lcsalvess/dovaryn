package com.lcsalvess.dovaryn.integration.audit.snapshot.support;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lcsalvess.dovaryn.entity.audit.AuditActorType;
import com.lcsalvess.dovaryn.entity.audit.AuditEntityType;
import com.lcsalvess.dovaryn.entity.audit.AuditEvent;
import com.lcsalvess.dovaryn.entity.audit.AuditEventType;
import com.lcsalvess.dovaryn.entity.audit.AuditOutcome;
import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.repository.UserRepository;
import com.lcsalvess.dovaryn.repository.audit.AuditEventRepository;
import com.lcsalvess.dovaryn.service.audit.contract.AuditEventQueryFilter;
import com.lcsalvess.dovaryn.support.factory.UserTestFactory;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;

/**
 * Shared setup for the audit event query snapshot integration tests.
 *
 * <p>Every auditor saved through this class is tracked, and its snapshots are removed
 * after each test.
 */
@ActiveProfiles("test")
@SpringBootTest
public abstract class SnapshotTestSupport {

  private final List<Long> createdAuditorIds = new ArrayList<>();

  @Autowired
  protected UserRepository userRepository;

  @Autowired
  protected AuditEventRepository auditEventRepository;

  @Autowired
  protected JdbcTemplate jdbcTemplate;

  @BeforeEach
  void clearSecurityContext() {
    SecurityContextHolder.clearContext();
  }

  @AfterEach
  void removeSnapshots() {
    try {
      for (Long auditorId : createdAuditorIds) {
        jdbcTemplate.update(
            "DELETE FROM audit.audit_event_query_snapshots WHERE actor_user_id = ?",
            auditorId
        );
      }
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  protected User createAuditor() {
    return saveAuditor(
        UserTestFactory.userBuilder("aud")
            .withFullName("Snapshot Integration Auditor")
            .withRole(Role.AUDITOR)
            .build()
    );
  }

  protected User saveAuditor(User auditor) {
    User savedAuditor = userRepository.save(auditor);
    createdAuditorIds.add(savedAuditor.getId());
    return savedAuditor;
  }

  protected void authenticateAs(User user) {
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities())
        );
  }

  /** Persists events one second apart and returns their IDs in creation order. */
  protected List<Long> persistEvents(
      User actor,
      String entityId,
      Instant baseTime,
      int quantity
  ) {
    List<Long> ids = new ArrayList<>();

    for (int index = 0; index < quantity; index++) {
      AuditEvent event = AuditEvent.create(
          AuditEventType.USER_CREATED,
          AuditOutcome.SUCCESS,
          AuditActorType.USER,
          actor.getId(),
          actor.getUsername(),
          AuditEntityType.USER,
          entityId,
          UUID.randomUUID(),
          baseTime.plusSeconds(index)
      );

      ids.add(auditEventRepository.save(event).getId());
    }

    return List.copyOf(ids);
  }

  protected static AuditEventQueryFilter filterFor(User actor) {
    return new AuditEventQueryFilter(
        null, null, null, null, null, actor.getUsername(), null, null
    );
  }

  protected void expireSnapshot(UUID snapshotId) {
    // Both timestamps move back to respect the expires_at > created_at constraint.
    int updatedRows = jdbcTemplate.update(
        """
        UPDATE audit.audit_event_query_snapshots
        SET created_at = CURRENT_TIMESTAMP - INTERVAL '2 hours',
            expires_at = CURRENT_TIMESTAMP - INTERVAL '1 hour'
        WHERE snapshot_id = ?
        """,
        snapshotId
    );

    assertEquals(1, updatedRows);
  }

  protected int countSnapshot(UUID snapshotId) {
    return toInt(jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM audit.audit_event_query_snapshots WHERE snapshot_id = ?",
        Integer.class,
        snapshotId
    ));
  }

  protected int countSnapshotItems(UUID snapshotId) {
    return toInt(jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM audit.audit_event_query_snapshot_items WHERE snapshot_id = ?",
        Integer.class,
        snapshotId
    ));
  }

  protected int countSnapshotsByActor(Long actorId) {
    return toInt(jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM audit.audit_event_query_snapshots WHERE actor_user_id = ?",
        Integer.class,
        actorId
    ));
  }

  private static int toInt(Integer count) {
    return count == null ? 0 : count;
  }
}
