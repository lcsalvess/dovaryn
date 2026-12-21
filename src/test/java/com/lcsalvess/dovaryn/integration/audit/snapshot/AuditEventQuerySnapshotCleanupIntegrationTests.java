package com.lcsalvess.dovaryn.integration.audit.snapshot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.lcsalvess.dovaryn.entity.audit.AuditActorType;
import com.lcsalvess.dovaryn.entity.audit.AuditEntityType;
import com.lcsalvess.dovaryn.entity.audit.AuditEvent;
import com.lcsalvess.dovaryn.entity.audit.AuditEventType;
import com.lcsalvess.dovaryn.entity.audit.AuditOutcome;
import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.repository.UserRepository;
import com.lcsalvess.dovaryn.repository.audit.AuditEventRepository;
import com.lcsalvess.dovaryn.service.audit.contract.AuditEventPageResult;
import com.lcsalvess.dovaryn.service.audit.contract.AuditEventQueryFilter;
import com.lcsalvess.dovaryn.service.audit.query.snapshot.AuditEventQuerySnapshotService;
import com.lcsalvess.dovaryn.service.audit.query.snapshot.SnapshotCleanupService;
import com.lcsalvess.dovaryn.support.factory.UserTestFactory;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@ActiveProfiles("test")
@SpringBootTest
@DisplayName("Audit event query snapshot cleanup integration tests")
class AuditEventQuerySnapshotCleanupIntegrationTests {

  private static final int PAGE_SIZE = 20;

  private static final Sort SNAPSHOT_SORT = Sort.by(
      Sort.Order.asc("createdAt")
  );

  private final List<UUID> createdSnapshotIds = new ArrayList<>();

  @Autowired
  private SnapshotCleanupService cleanupService;

  @Autowired
  private AuditEventQuerySnapshotService snapshotService;

  @Autowired
  private AuditEventRepository auditEventRepository;

  @Autowired
  private UserRepository userRepository;

  @Autowired
  private JdbcTemplate jdbcTemplate;

  @Autowired
  private PlatformTransactionManager transactionManager;

  private TransactionTemplate transactionTemplate;

  @BeforeEach
  void setUp() {
    transactionTemplate = new TransactionTemplate(transactionManager);
    createdSnapshotIds.clear();
    SecurityContextHolder.clearContext();
  }

  @AfterEach
  void tearDown() {
    try {
      for (UUID snapshotId : createdSnapshotIds) {
        jdbcTemplate.update(
                """
                DELETE FROM audit_event_query_snapshots
                WHERE snapshot_id = ?
                """,
            snapshotId
        );
      }
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  @Test
  @DisplayName("Should remove expired snapshots and cascade their items")
  void shouldRemoveExpiredSnapshotsAndCascadeItems() {
    User auditor = createAuditor();
    authenticateAs(auditor);

    persistEvent(auditor);

    AuditEventPageResult expiredSnapshot = createSnapshot(auditor);
    AuditEventPageResult activeSnapshot = createSnapshot(auditor);

    UUID expiredSnapshotId =
        trackSnapshot(expiredSnapshot.snapshotToken());

    UUID activeSnapshotId =
        trackSnapshot(activeSnapshot.snapshotToken());

    assertEquals(1, countSnapshot(expiredSnapshotId));
    assertEquals(1, countSnapshotItems(expiredSnapshotId));

    assertEquals(1, countSnapshot(activeSnapshotId));
    assertEquals(1, countSnapshotItems(activeSnapshotId));

    expireSnapshot(expiredSnapshotId);

    /*
     * Invoke the Spring-managed cleanup service.
     * This exercises the transactional operation proxy and the
     * repository's Propagation.MANDATORY requirement.
     */
    cleanupService.cleanUp();

    assertEquals(0, countSnapshot(expiredSnapshotId));
    assertEquals(0, countSnapshotItems(expiredSnapshotId));

    /*
     * Active snapshots and their items must remain untouched.
     */
    assertEquals(1, countSnapshot(activeSnapshotId));
    assertEquals(1, countSnapshotItems(activeSnapshotId));
  }

  @Test
  @DisplayName("Should preserve active snapshots when no snapshots have expired")
  void shouldPreserveActiveSnapshots() {
    User auditor = createAuditor();
    authenticateAs(auditor);

    persistEvent(auditor);

    AuditEventPageResult activeSnapshot = createSnapshot(auditor);

    UUID snapshotId = trackSnapshot(activeSnapshot.snapshotToken());

    assertEquals(1, countSnapshot(snapshotId));
    assertEquals(1, countSnapshotItems(snapshotId));

    cleanupService.cleanUp();

    assertEquals(1, countSnapshot(snapshotId));
    assertEquals(1, countSnapshotItems(snapshotId));
  }

  private User createAuditor() {
    User savedUser = transactionTemplate.execute(status ->
        userRepository.save(
            UserTestFactory.userBuilder("aud")
                .withFullName("Snapshot Cleanup Auditor")
                .withRole(Role.AUDITOR)
                .build()
        )
    );

    assertNotNull(savedUser);
    assertNotNull(savedUser.getId());

    return savedUser;
  }

  private void authenticateAs(User user) {
    UsernamePasswordAuthenticationToken authentication =
        new UsernamePasswordAuthenticationToken(
            user,
            null,
            user.getAuthorities()
        );

    SecurityContextHolder.getContext()
        .setAuthentication(authentication);
  }

  private void persistEvent(User auditor) {
    transactionTemplate.executeWithoutResult(status -> {
      AuditEvent event = AuditEvent.create(
          AuditEventType.USER_CREATED,
          AuditOutcome.SUCCESS,
          AuditActorType.USER,
          auditor.getId(),
          auditor.getUsername(),
          AuditEntityType.USER,
          "snapshot-cleanup-" + UUID.randomUUID(),
          UUID.randomUUID(),
          Instant.now().minusSeconds(30)
      );

      auditEventRepository.save(event);
    });
  }

  private AuditEventPageResult createSnapshot(User auditor) {
    AuditEventQueryFilter filter = new AuditEventQueryFilter(
        null,
        null,
        null,
        null,
        null,
        auditor.getUsername(),
        null,
        null
    );

    return snapshotService.createSnapshot(
        filter,
        PageRequest.of(
            0,
            PAGE_SIZE,
            SNAPSHOT_SORT
        )
    );
  }

  private void expireSnapshot(UUID snapshotId) {
    int updatedRows = jdbcTemplate.update(
            """
            UPDATE audit_event_query_snapshots
            SET created_at = CURRENT_TIMESTAMP - INTERVAL '2 hours',
                expires_at = CURRENT_TIMESTAMP - INTERVAL '1 hour'
            WHERE snapshot_id = ?
            """,
        snapshotId
    );

    assertEquals(1, updatedRows);
  }

  private int countSnapshot(UUID snapshotId) {
    Integer count = jdbcTemplate.queryForObject(
            """
            SELECT COUNT(*)
            FROM audit_event_query_snapshots
            WHERE snapshot_id = ?
            """,
        Integer.class,
        snapshotId
    );

    return count == null ? 0 : count;
  }

  private int countSnapshotItems(UUID snapshotId) {
    Integer count = jdbcTemplate.queryForObject(
            """
            SELECT COUNT(*)
            FROM audit_event_query_snapshot_items
            WHERE snapshot_id = ?
            """,
        Integer.class,
        snapshotId
    );

    return count == null ? 0 : count;
  }

  private UUID trackSnapshot(String snapshotToken) {
    UUID snapshotId = UUID.fromString(snapshotToken);
    createdSnapshotIds.add(snapshotId);
    return snapshotId;
  }
}
