package com.lcsalvess.dovaryn.integration.audit.snapshot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.integration.audit.snapshot.support.SnapshotTestSupport;
import com.lcsalvess.dovaryn.service.audit.contract.AuditEventPageResult;
import com.lcsalvess.dovaryn.service.audit.query.snapshot.AuditEventQuerySnapshotService;
import com.lcsalvess.dovaryn.service.audit.query.snapshot.SnapshotCleanupService;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

@DisplayName("Audit event query snapshot cleanup integration")
class SnapshotCleanupTests extends SnapshotTestSupport {

  private static final int PAGE_SIZE = 20;

  private static final Sort SNAPSHOT_SORT = Sort.by(
      Sort.Order.asc("createdAt")
  );

  @Autowired
  private SnapshotCleanupService cleanupService;

  @Autowired
  private AuditEventQuerySnapshotService snapshotService;

  @Test
  @DisplayName("Should remove expired snapshots and cascade their items")
  void shouldRemoveExpiredSnapshotsAndCascadeItems() {
    User auditor = createAuditor();
    authenticateAs(auditor);

    persistEvents(
        auditor,
        "snapshot-cleanup-" + UUID.randomUUID(),
        Instant.now().minusSeconds(30),
        1
    );

    AuditEventPageResult expiredSnapshot = createSnapshot(auditor);
    AuditEventPageResult activeSnapshot = createSnapshot(auditor);

    UUID expiredSnapshotId = UUID.fromString(expiredSnapshot.snapshotToken());
    UUID activeSnapshotId = UUID.fromString(activeSnapshot.snapshotToken());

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

    persistEvents(
        auditor,
        "snapshot-cleanup-" + UUID.randomUUID(),
        Instant.now().minusSeconds(30),
        1
    );

    AuditEventPageResult activeSnapshot = createSnapshot(auditor);

    UUID snapshotId = UUID.fromString(activeSnapshot.snapshotToken());

    assertEquals(1, countSnapshot(snapshotId));
    assertEquals(1, countSnapshotItems(snapshotId));

    cleanupService.cleanUp();

    assertEquals(1, countSnapshot(snapshotId));
    assertEquals(1, countSnapshotItems(snapshotId));
  }

  private AuditEventPageResult createSnapshot(User auditor) {
    return snapshotService.createSnapshot(
        filterFor(auditor),
        PageRequest.of(
            0,
            PAGE_SIZE,
            SNAPSHOT_SORT
        )
    );
  }
}
