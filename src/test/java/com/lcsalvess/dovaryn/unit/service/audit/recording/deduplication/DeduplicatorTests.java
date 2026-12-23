package com.lcsalvess.dovaryn.unit.service.audit.recording.deduplication;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.benmanes.caffeine.cache.Ticker;
import com.lcsalvess.dovaryn.service.audit.recording.deduplication.AuditEventDeduplicator;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayName("Audit event deduplicator")
class DeduplicatorTests {

  private static final String DEDUPLICATED_METRIC =
      "audit.detached.deduplicated";

  private static final String KEY = "test-key";

  private SimpleMeterRegistry meterRegistry;
  private AtomicLong tickerNanos;
  private AuditEventDeduplicator deduplicator;

  @BeforeEach
  void setUp() {
    meterRegistry = new SimpleMeterRegistry();
    tickerNanos = new AtomicLong();

    Ticker ticker = tickerNanos::get;

    deduplicator = new AuditEventDeduplicator(
        meterRegistry,
        ticker
    );
  }

  @AfterEach
  void tearDown() {
    meterRegistry.close();
  }

  @Nested
  @DisplayName("Login block reservations")
  class LoginBlockReservationTests {

    @Test
    @DisplayName("Should reserve a new login block key")
    void shouldReserveNewLoginBlockKey() {
      Optional<AuditEventDeduplicator.Reservation> reservation =
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.LOGIN_BLOCK,
              KEY
          );

      assertTrue(reservation.isPresent());
      assertEquals(0.0, deduplicatedCount());
    }

    @Test
    @DisplayName("Should reject an already reserved login block key")
    void shouldRejectAlreadyReservedLoginBlockKey() {
      deduplicator.tryReserve(
          AuditEventDeduplicator.Category.LOGIN_BLOCK,
          KEY
      );

      Optional<AuditEventDeduplicator.Reservation> reservation =
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.LOGIN_BLOCK,
              KEY
          );

      assertTrue(reservation.isEmpty());
      assertEquals(1.0, deduplicatedCount());
    }

    @Test
    @DisplayName("Should count each repeated login block attempt")
    void shouldCountEachRepeatedLoginBlockAttempt() {
      deduplicator.tryReserve(
          AuditEventDeduplicator.Category.LOGIN_BLOCK,
          KEY
      );

      deduplicator.tryReserve(
          AuditEventDeduplicator.Category.LOGIN_BLOCK,
          KEY
      );

      deduplicator.tryReserve(
          AuditEventDeduplicator.Category.LOGIN_BLOCK,
          KEY
      );

      assertEquals(2.0, deduplicatedCount());
    }

    @Test
    @DisplayName("Should allow login block key again after expiration")
    void shouldAllowLoginBlockKeyAfterExpiration() {
      deduplicator.tryReserve(
          AuditEventDeduplicator.Category.LOGIN_BLOCK,
          KEY
      );

      advanceTime(Duration.ofMinutes(1).plusNanos(1));

      Optional<AuditEventDeduplicator.Reservation> reservation =
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.LOGIN_BLOCK,
              KEY
          );

      assertTrue(reservation.isPresent());
      assertEquals(0.0, deduplicatedCount());
    }
  }

  @Nested
  @DisplayName("HTTP failure reservations")
  class HttpFailureReservationTests {

    @Test
    @DisplayName("Should reserve a new HTTP failure key")
    void shouldReserveNewHttpFailureKey() {
      Optional<AuditEventDeduplicator.Reservation> reservation =
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.HTTP_FAILURE,
              KEY
          );

      assertTrue(reservation.isPresent());
      assertEquals(0.0, deduplicatedCount());
    }

    @Test
    @DisplayName("Should reject an already reserved HTTP failure key")
    void shouldRejectAlreadyReservedHttpFailureKey() {
      deduplicator.tryReserve(
          AuditEventDeduplicator.Category.HTTP_FAILURE,
          KEY
      );

      Optional<AuditEventDeduplicator.Reservation> reservation =
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.HTTP_FAILURE,
              KEY
          );

      assertTrue(reservation.isEmpty());
      assertEquals(1.0, deduplicatedCount());
    }

    @Test
    @DisplayName("Should allow HTTP failure key again after expiration")
    void shouldAllowHttpFailureKeyAfterExpiration() {
      deduplicator.tryReserve(
          AuditEventDeduplicator.Category.HTTP_FAILURE,
          KEY
      );

      advanceTime(Duration.ofMinutes(1).plusNanos(1));

      Optional<AuditEventDeduplicator.Reservation> reservation =
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.HTTP_FAILURE,
              KEY
          );

      assertTrue(reservation.isPresent());
      assertEquals(0.0, deduplicatedCount());
    }
  }

  @Nested
  @DisplayName("Reservation management")
  class ReservationManagementTests {

    @Test
    @DisplayName("Should allow a key again after releasing its reservation")
    void shouldAllowKeyAgainAfterReservationRelease() {
      AuditEventDeduplicator.Reservation reservation =
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.LOGIN_BLOCK,
              KEY
          ).orElseThrow();

      reservation.release();

      Optional<AuditEventDeduplicator.Reservation> nextReservation =
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.LOGIN_BLOCK,
              KEY
          );

      assertTrue(nextReservation.isPresent());
      assertEquals(0.0, deduplicatedCount());
    }

    @Test
    @DisplayName("Should not remove a newer reservation when releasing an expired one")
    void shouldNotRemoveNewerReservationWhenReleasingExpiredOne() {
      AuditEventDeduplicator.Reservation originalReservation =
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.LOGIN_BLOCK,
              KEY
          ).orElseThrow();

      advanceTime(Duration.ofMinutes(1).plusNanos(1));

      final AuditEventDeduplicator.Reservation newerReservation =
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.LOGIN_BLOCK,
              KEY
          ).orElseThrow();

      originalReservation.release();

      Optional<AuditEventDeduplicator.Reservation> duplicateReservation =
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.LOGIN_BLOCK,
              KEY
          );

      assertTrue(duplicateReservation.isEmpty());
      assertEquals(1.0, deduplicatedCount());

      newerReservation.release();
    }

    @Test
    @DisplayName("Should release only the reservation belonging to its category")
    void shouldReleaseOnlyReservationBelongingToItsCategory() {
      AuditEventDeduplicator.Reservation blockReservation =
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.LOGIN_BLOCK,
              KEY
          ).orElseThrow();

      deduplicator.tryReserve(
          AuditEventDeduplicator.Category.HTTP_FAILURE,
          KEY
      );

      blockReservation.release();

      assertTrue(
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.LOGIN_BLOCK,
              KEY
          ).isPresent()
      );

      assertTrue(
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.HTTP_FAILURE,
              KEY
          ).isEmpty()
      );

      assertEquals(1.0, deduplicatedCount());
    }
  }

  @Nested
  @DisplayName("Cache isolation")
  class CacheIsolationTests {

    @Test
    @DisplayName("Should maintain independent caches for each category")
    void shouldMaintainIndependentCachesForEachCategory() {
      Optional<AuditEventDeduplicator.Reservation> blockReservation =
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.LOGIN_BLOCK,
              KEY
          );

      Optional<AuditEventDeduplicator.Reservation> httpReservation =
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.HTTP_FAILURE,
              KEY
          );

      assertTrue(blockReservation.isPresent());
      assertTrue(httpReservation.isPresent());
      assertEquals(0.0, deduplicatedCount());
    }

    @Test
    @DisplayName("Should not affect HTTP failure reservations when a login block is released")
    void shouldNotAffectHttpFailureReservationWhenLoginBlockIsReleased() {
      AuditEventDeduplicator.Reservation blockReservation =
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.LOGIN_BLOCK,
              KEY
          ).orElseThrow();

      deduplicator.tryReserve(
          AuditEventDeduplicator.Category.HTTP_FAILURE,
          KEY
      );

      blockReservation.release();

      assertTrue(
          deduplicator.tryReserve(
              AuditEventDeduplicator.Category.HTTP_FAILURE,
              KEY
          ).isEmpty()
      );

      assertEquals(1.0, deduplicatedCount());
    }
  }

  private double deduplicatedCount() {
    return meterRegistry.get(DEDUPLICATED_METRIC)
        .counter()
        .count();
  }

  private void advanceTime(Duration duration) {
    tickerNanos.addAndGet(duration.toNanos());
  }
}
