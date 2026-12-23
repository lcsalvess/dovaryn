package com.lcsalvess.dovaryn.unit.service.security.ratelimit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lcsalvess.dovaryn.exception.security.RateLimitOperation;
import com.lcsalvess.dovaryn.exception.security.RateLimitScope;
import com.lcsalvess.dovaryn.properties.security.LoginRateLimitProperties;
import com.lcsalvess.dovaryn.unit.service.security.ratelimit.support.ProtectionServiceTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Rate limit metrics")
class MetricsTests extends ProtectionServiceTestSupport {

  private static final String REJECTION_METRIC =
      "security.rate_limit.rejected";

  @Test
  @DisplayName("Should initialize all rejection counters to zero")
  void shouldStartCountersAtZero() {
    assertEquals(
        0.0,
        rejectionCount(RateLimitOperation.LOGIN, RateLimitScope.CLIENT_IP)
    );

    assertEquals(
        0.0,
        rejectionCount(
            RateLimitOperation.LOGIN,
            RateLimitScope.USERNAME_AND_IP
        )
    );

    assertEquals(
        0.0,
        rejectionCount(RateLimitOperation.LOGIN, RateLimitScope.USERNAME)
    );

    assertEquals(
        0.0,
        rejectionCount(
            RateLimitOperation.PASSWORD_CHANGE,
            RateLimitScope.USER_ID
        )
    );
  }

  @Test
  @DisplayName("Should count rejections due to the IP limit")
  void shouldCountClientIpRejections() {
    configureService(new LoginRateLimitProperties(
        1,
        IP_REFILL_PERIOD,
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

    assertEquals(
        1.0,
        rejectionCount(RateLimitOperation.LOGIN, RateLimitScope.CLIENT_IP)
    );

    assertEquals(
        0.0,
        rejectionCount(
            RateLimitOperation.LOGIN,
            RateLimitScope.USERNAME_AND_IP
        )
    );

    assertEquals(
        0.0,
        rejectionCount(RateLimitOperation.LOGIN, RateLimitScope.USERNAME)
    );
  }

  @Test
  @DisplayName("Should count rejections due to the username/IP limit")
  void shouldCountUsernameAndIpRejections() {
    beginAttempts(
        TEST_IP,
        TEST_USERNAME,
        MAX_FAILED_ATTEMPTS
    );

    assertRateLimited(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );

    assertRateLimited(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );

    assertEquals(
        2.0,
        rejectionCount(
            RateLimitOperation.LOGIN,
            RateLimitScope.USERNAME_AND_IP
        )
    );

    assertEquals(
        0.0,
        rejectionCount(RateLimitOperation.LOGIN, RateLimitScope.CLIENT_IP)
    );

    assertEquals(
        0.0,
        rejectionCount(RateLimitOperation.LOGIN, RateLimitScope.USERNAME)
    );
  }

  @Test
  @DisplayName("Should count rejections due to the username limit")
  void shouldCountUsernameRejections() {
    beginAttemptsFromDistinctIps(
        1,
        TEST_USERNAME,
        MAX_FAILED_ATTEMPTS_PER_USERNAME
    );

    assertRateLimited(
        () -> service.beginAttempt(ipNumber(100), TEST_USERNAME)
    );

    assertEquals(
        1.0,
        rejectionCount(RateLimitOperation.LOGIN, RateLimitScope.USERNAME)
    );

    assertEquals(
        0.0,
        rejectionCount(
            RateLimitOperation.LOGIN,
            RateLimitScope.USERNAME_AND_IP
        )
    );

    assertEquals(
        0.0,
        rejectionCount(RateLimitOperation.LOGIN, RateLimitScope.CLIENT_IP)
    );
  }

  @Test
  @DisplayName("Should count password change rejections")
  void shouldCountPasswordChangeRejections() {
    beginMaximumPasswordChangeAttempts(1L);

    assertRateLimited(
        () -> service.beginPasswordChangeAttempt(1L)
    );

    assertEquals(
        1.0,
        rejectionCount(
            RateLimitOperation.PASSWORD_CHANGE,
            RateLimitScope.USER_ID
        )
    );

    assertEquals(
        0.0,
        rejectionCount(RateLimitOperation.LOGIN, RateLimitScope.CLIENT_IP)
    );

    assertEquals(
        0.0,
        rejectionCount(
            RateLimitOperation.LOGIN,
            RateLimitScope.USERNAME_AND_IP
        )
    );

    assertEquals(
        0.0,
        rejectionCount(RateLimitOperation.LOGIN, RateLimitScope.USERNAME)
    );
  }

  private double rejectionCount(
      RateLimitOperation operation,
      RateLimitScope scope
  ) {
    return meterRegistry.get(REJECTION_METRIC)
        .tag("operation", operation.metricTag())
        .tag("scope", scope.metricTag())
        .counter()
        .count();
  }
}
