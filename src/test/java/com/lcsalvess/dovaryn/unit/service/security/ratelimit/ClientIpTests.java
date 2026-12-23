package com.lcsalvess.dovaryn.unit.service.security.ratelimit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lcsalvess.dovaryn.exception.security.RateLimitExceededException;
import com.lcsalvess.dovaryn.exception.security.RateLimitOperation;
import com.lcsalvess.dovaryn.exception.security.RateLimitScope;
import com.lcsalvess.dovaryn.properties.security.LoginRateLimitProperties;
import com.lcsalvess.dovaryn.unit.service.security.ratelimit.support.ProtectionServiceTestSupport;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Client IP")
class ClientIpTests extends ProtectionServiceTestSupport {

  private static final int IP_CAPACITY = 2;

  private static final Duration REFILL_PERIOD =
      Duration.ofSeconds(10);

  @BeforeEach
  void configureClientIpBucket() {
    configureService(new LoginRateLimitProperties(
        IP_CAPACITY,
        REFILL_PERIOD,
        100,
        100,
        FAILURE_WINDOW,
        LOCK_DURATION,
        MAXIMUM_TRACKED_KEYS
    ));
  }

  @Test
  @DisplayName("Should allow requests within the configured IP capacity")
  void shouldAllowRequestsWithinIpCapacity() {
    assertDoesNotThrow(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );

    assertDoesNotThrow(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );
  }

  @Test
  @DisplayName("Should reject requests when the IP capacity is exhausted")
  void shouldRejectRequestsWhenIpCapacityIsExhausted() {
    service.beginAttempt(TEST_IP, TEST_USERNAME);
    service.beginAttempt(TEST_IP, TEST_USERNAME);

    RateLimitExceededException exception =
        assertRateLimitedAndGetException(
            () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
        );

    assertRejection(
        exception,
        RateLimitOperation.LOGIN,
        RateLimitScope.CLIENT_IP
    );

    assertEquals(5L, exception.getRetryAfterSeconds());
  }

  @Test
  @DisplayName("Should keep independent buckets for different IP addresses")
  void shouldKeepIndependentBucketsForDifferentIps() {
    service.beginAttempt(TEST_IP, TEST_USERNAME);
    service.beginAttempt(TEST_IP, TEST_USERNAME);

    assertDoesNotThrow(
        () -> service.beginAttempt(OTHER_IP, TEST_USERNAME)
    );
  }

  @Test
  @DisplayName("Should treat null and blank IP addresses as an unknown IP")
  void shouldTreatNullAndBlankIpsAsUnknown() {
    service.beginAttempt(null, TEST_USERNAME);
    service.beginAttempt("   ", TEST_USERNAME);

    RateLimitExceededException exception =
        assertRateLimitedAndGetException(
            () -> service.beginAttempt("unknown", TEST_USERNAME)
        );

    assertEquals(5L, exception.getRetryAfterSeconds());
  }

  @Test
  @DisplayName("Should trim whitespace around the IP address")
  void shouldTrimIpBeforeApplyingLimit() {
    service.beginAttempt("  " + TEST_IP + "  ", TEST_USERNAME);
    service.beginAttempt(TEST_IP, TEST_USERNAME);

    assertRateLimited(
        () -> service.beginAttempt("  " + TEST_IP, TEST_USERNAME)
    );
  }

  @Test
  @DisplayName("Should group malformed IP addresses into a single bucket")
  void shouldGroupMalformedIpsInSingleBucket() {
    service.beginAttempt("not an ip\nwith line break", TEST_USERNAME);
    service.beginAttempt("x".repeat(100), TEST_USERNAME);

    assertRateLimited(
        () -> service.beginAttempt("also invalid!", TEST_USERNAME)
    );
  }

  @Test
  @DisplayName("Should allow requests after the IP bucket refills")
  void shouldAllowRequestsAfterIpBucketRefills() {
    service.beginAttempt(TEST_IP, TEST_USERNAME);
    service.beginAttempt(TEST_IP, TEST_USERNAME);

    assertRateLimited(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );

    clock.advance(Duration.ofSeconds(5));

    assertDoesNotThrow(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );
  }

  @Test
  @DisplayName(
      "Should not count a user attempt when the IP limit rejects the request"
  )
  void shouldNotCountAttemptRejectedByClientIp() {
    configureService(new LoginRateLimitProperties(
        1,
        REFILL_PERIOD,
        MAX_FAILED_ATTEMPTS,
        MAX_FAILED_ATTEMPTS_PER_USERNAME,
        FAILURE_WINDOW,
        LOCK_DURATION,
        MAXIMUM_TRACKED_KEYS
    ));

    service.beginAttempt(TEST_IP, TEST_USERNAME);

    assertRateLimited(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );

    clock.advance(REFILL_PERIOD);
    service.beginAttempt(TEST_IP, TEST_USERNAME);

    clock.advance(REFILL_PERIOD);
    service.beginAttempt(TEST_IP, TEST_USERNAME);

    clock.advance(REFILL_PERIOD);

    RateLimitExceededException exception =
        assertRateLimitedAndGetException(
            () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
        );

    assertRejection(
        exception,
        RateLimitOperation.LOGIN,
        RateLimitScope.USERNAME_AND_IP
    );
  }
}
