package com.lcsalvess.dovaryn.integration.audit.snapshot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.dto.response.audit.AuditEventResponseDto;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.exception.audit.InvalidAuditEventQuerySnapshotException;
import com.lcsalvess.dovaryn.integration.audit.snapshot.support.SnapshotTestSupport;
import com.lcsalvess.dovaryn.service.audit.contract.AuditEventPageResult;
import com.lcsalvess.dovaryn.service.audit.policy.AuditEventQueryPolicy;
import com.lcsalvess.dovaryn.service.audit.query.snapshot.AuditEventQuerySnapshotService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

@DisplayName("Audit event query snapshot integration")
class SnapshotQueryTests extends SnapshotTestSupport {

  private static final int PAGE_SIZE = 2;

  private static final Sort SNAPSHOT_SORT = Sort.by(
      Sort.Order.asc("createdAt")
  );

  @Autowired
  private AuditEventQuerySnapshotService snapshotService;

  @Test
  @DisplayName("Should preserve snapshot membership after new audit events are inserted")
  void shouldPreserveSnapshotMembershipAfterNewEventsAreInserted() {
    User auditor = createAuditor();
    authenticateAs(auditor);

    Instant baseTime = Instant.now().minusSeconds(60);

    List<Long> originalEventIds = persistEvents(
        auditor,
        "snapshot-test-" + UUID.randomUUID(),
        baseTime,
        3
    );

    Pageable firstPageRequest = PageRequest.of(
        0,
        PAGE_SIZE,
        SNAPSHOT_SORT
    );

    AuditEventPageResult firstPage = snapshotService.createSnapshot(
        filterFor(auditor),
        firstPageRequest
    );

    final UUID snapshotId = UUID.fromString(firstPage.snapshotToken());

    assertEquals(
        originalEventIds.subList(0, 2),
        extractEventIds(firstPage)
    );

    assertEquals(3, firstPage.page().getTotalElements());
    assertEquals(2, firstPage.page().getTotalPages());

    /*
     * A new matching event is committed after the snapshot was created.
     * It must not become part of the existing materialized result.
     */
    List<Long> newEventIds = persistEvents(
        auditor,
        "snapshot-test-" + UUID.randomUUID(),
        baseTime.plusSeconds(10),
        1
    );

    assertEquals(1, newEventIds.size());

    Pageable secondPageRequest = PageRequest.of(
        1,
        PAGE_SIZE,
        SNAPSHOT_SORT
    );

    AuditEventPageResult secondPage = snapshotService.findPage(
        filterFor(auditor),
        secondPageRequest,
        firstPage.snapshotToken()
    );

    assertEquals(
        List.of(originalEventIds.get(2)),
        extractEventIds(secondPage)
    );

    assertEquals(3, secondPage.page().getTotalElements());
    assertEquals(firstPage.snapshotToken(), secondPage.snapshotToken());

    assertEquals(3, countSnapshotItems(snapshotId));

    List<Integer> positions = jdbcTemplate.queryForList(
        """
        SELECT position
        FROM audit.audit_event_query_snapshot_items
        WHERE snapshot_id = ?
        ORDER BY position
        """,
        Integer.class,
        snapshotId
    );

    assertEquals(List.of(0, 1, 2), positions);
  }

  @Test
  @DisplayName("Should prevent an auditor from accessing another user's snapshot")
  void shouldRejectSnapshotAccessFromAnotherUser() {
    User snapshotOwner = createAuditor();
    authenticateAs(snapshotOwner);

    persistEvents(
        snapshotOwner,
        "snapshot-test-" + UUID.randomUUID(),
        Instant.now().minusSeconds(30),
        1
    );

    Pageable pageable = PageRequest.of(
        0,
        PAGE_SIZE,
        SNAPSHOT_SORT
    );

    AuditEventPageResult result = snapshotService.createSnapshot(
        filterFor(snapshotOwner),
        pageable
    );

    User anotherAuditor = createAuditor();
    authenticateAs(anotherAuditor);

    InvalidAuditEventQuerySnapshotException exception =
        assertThrows(
            InvalidAuditEventQuerySnapshotException.class,
            () -> snapshotService.findPage(
                filterFor(snapshotOwner),
                pageable,
                result.snapshotToken()
            )
        );

    assertTrue(
        exception.getMessage() != null
            && !exception.getMessage().isBlank()
    );
  }

  @Test
  @DisplayName("Should reject an expired snapshot")
  void shouldRejectExpiredSnapshot() {
    User auditor = createAuditor();
    authenticateAs(auditor);

    persistEvents(
        auditor,
        "snapshot-test-" + UUID.randomUUID(),
        Instant.now().minusSeconds(30),
        1
    );

    Pageable pageable = PageRequest.of(
        0,
        PAGE_SIZE,
        SNAPSHOT_SORT
    );

    AuditEventPageResult result = snapshotService.createSnapshot(
        filterFor(auditor),
        pageable
    );

    UUID snapshotId = UUID.fromString(result.snapshotToken());

    expireSnapshot(snapshotId);

    InvalidAuditEventQuerySnapshotException exception =
        assertThrows(
            InvalidAuditEventQuerySnapshotException.class,
            () -> snapshotService.findPage(
                filterFor(auditor),
                pageable,
                result.snapshotToken()
            )
        );

    assertTrue(
        exception.getMessage() != null
            && !exception.getMessage().isBlank()
    );
  }

  @Test
  @DisplayName("Should allow another page size while keeping the same result set")
  void shouldAllowAnotherPageSize() {
    User auditor = createAuditor();
    authenticateAs(auditor);

    List<Long> eventIds = persistEvents(
        auditor,
        "snapshot-test-" + UUID.randomUUID(),
        Instant.now().minusSeconds(60),
        5
    );

    AuditEventPageResult firstPage = snapshotService.createSnapshot(
        filterFor(auditor),
        PageRequest.of(0, PAGE_SIZE, SNAPSHOT_SORT)
    );

    AuditEventPageResult otherPage = snapshotService.findPage(
        filterFor(auditor),
        PageRequest.of(1, 3, SNAPSHOT_SORT),
        firstPage.snapshotToken()
    );

    assertEquals(eventIds.subList(3, 5), extractEventIds(otherPage));
    assertEquals(5, otherPage.page().getTotalElements());
    assertEquals(2, otherPage.page().getTotalPages());
  }

  @Test
  @DisplayName("Should keep only the most recent active snapshots of an auditor")
  void shouldLimitActiveSnapshotsPerActor() {
    User auditor = createAuditor();
    authenticateAs(auditor);

    persistEvents(
        auditor,
        "snapshot-test-" + UUID.randomUUID(),
        Instant.now().minusSeconds(60),
        1
    );

    Pageable pageable = PageRequest.of(0, PAGE_SIZE, SNAPSHOT_SORT);

    int limit = AuditEventQueryPolicy.MAX_ACTIVE_SNAPSHOTS_PER_ACTOR;

    List<AuditEventPageResult> created = new ArrayList<>();

    for (int i = 0; i < limit + 2; i++) {
      AuditEventPageResult result = snapshotService.createSnapshot(
          filterFor(auditor),
          pageable
      );

      created.add(result);
    }

    assertEquals(limit, countSnapshotsByActor(auditor.getId()));

    // The two oldest snapshots were discarded together with their items.
    for (int i = 0; i < 2; i++) {
      String discarded = created.get(i).snapshotToken();

      assertThrows(
          InvalidAuditEventQuerySnapshotException.class,
          () -> snapshotService.findPage(
              filterFor(auditor),
              pageable,
              discarded
          )
      );

      assertEquals(0, countSnapshotItems(UUID.fromString(discarded)));
    }

    // The most recent ones remain usable.
    for (int i = 2; i < created.size(); i++) {
      AuditEventPageResult page = snapshotService.findPage(
          filterFor(auditor),
          pageable,
          created.get(i).snapshotToken()
      );

      assertEquals(1, page.page().getTotalElements());
    }
  }

  @Test
  @DisplayName("Should not discard the snapshots of another auditor")
  void shouldNotDiscardSnapshotsOfAnotherAuditor() {
    User other = createAuditor();
    authenticateAs(other);

    persistEvents(
        other,
        "snapshot-test-" + UUID.randomUUID(),
        Instant.now().minusSeconds(60),
        1
    );

    AuditEventPageResult otherSnapshot = snapshotService.createSnapshot(
        filterFor(other),
        PageRequest.of(0, PAGE_SIZE, SNAPSHOT_SORT)
    );

    User auditor = createAuditor();
    authenticateAs(auditor);

    for (int i = 0;
         i < AuditEventQueryPolicy.MAX_ACTIVE_SNAPSHOTS_PER_ACTOR + 1;
         i++) {
      snapshotService.createSnapshot(
          filterFor(auditor),
          PageRequest.of(0, PAGE_SIZE, SNAPSHOT_SORT)
      );
    }

    assertEquals(1, countSnapshot(UUID.fromString(otherSnapshot.snapshotToken())));
  }

  private static List<Long> extractEventIds(
      AuditEventPageResult result
  ) {
    return result.page()
        .getContent()
        .stream()
        .map(AuditEventResponseDto::id)
        .toList();
  }
}
