package com.lcsalvess.dovaryn.unit.service.security.ratelimit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lcsalvess.dovaryn.exception.security.RateLimitExceededException;
import com.lcsalvess.dovaryn.exception.security.RateLimitOperation;
import com.lcsalvess.dovaryn.exception.security.RateLimitScope;
import com.lcsalvess.dovaryn.service.security.ratelimit.PasswordChangeAttempt;
import com.lcsalvess.dovaryn.unit.service.security.ratelimit.support.ProtectionServiceTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Password change attempts")
class PasswordChangeTests extends ProtectionServiceTestSupport {

  private static final long USER_ID = 1L;
  private static final long OTHER_USER_ID = 2L;

  @Test
  @DisplayName(
      "Should reject the next attempt at the limit with PASSWORD_CHANGE as the reason"
  )
  void shouldRejectAttemptAfterLimit() {
    beginMaximumPasswordChangeAttempts(USER_ID);

    RateLimitExceededException exception =
        assertRateLimitedAndGetException(
            () -> service.beginPasswordChangeAttempt(USER_ID)
        );

    assertRejection(
        exception,
        RateLimitOperation.PASSWORD_CHANGE,
        RateLimitScope.USER_ID
    );

    assertEquals(
        LOCK_DURATION.toSeconds(),
        exception.getRetryAfterSeconds()
    );
  }

  @Test
  @DisplayName("Should keep counters independent per user")
  void shouldKeepIndependentCountersPerUser() {
    beginMaximumPasswordChangeAttempts(USER_ID);

    assertRateLimited(
        () -> service.beginPasswordChangeAttempt(USER_ID)
    );

    assertDoesNotThrow(
        () -> service.beginPasswordChangeAttempt(OTHER_USER_ID)
    );
  }

  @Test
  @DisplayName(
      "Should not block login attempts or be blocked by login limits"
  )
  void shouldBeIndependentFromLoginLimits() {
    beginMaximumPasswordChangeAttempts(USER_ID);

    assertRateLimited(
        () -> service.beginPasswordChangeAttempt(USER_ID)
    );

    assertDoesNotThrow(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );

    beginAttempts(
        OTHER_IP,
        "other.user",
        MAX_FAILED_ATTEMPTS
    );

    assertRateLimited(
        () -> service.beginAttempt(OTHER_IP, "other.user")
    );

    assertDoesNotThrow(
        () -> service.beginPasswordChangeAttempt(OTHER_USER_ID)
    );
  }

  @Test
  @DisplayName(
      "Should reset the counter after the current password is verified"
  )
  void shouldResetCounterAfterSuccessfulPasswordChange() {
    PasswordChangeAttempt lastAttempt =
        beginMaximumPasswordChangeAttempts(USER_ID);

    service.recordSuccessfulCurrentPasswordVerification(lastAttempt);

    beginMaximumPasswordChangeAttempts(USER_ID);

    assertRateLimited(
        () -> service.beginPasswordChangeAttempt(USER_ID)
    );
  }

  @Test
  @DisplayName("Should undo the count for a cancelled attempt")
  void shouldReleaseCancelledAttempt() {
    PasswordChangeAttempt cancelledAttempt =
        beginMaximumPasswordChangeAttempts(USER_ID);

    service.cancelPasswordChangeAttempt(cancelledAttempt);

    assertDoesNotThrow(
        () -> service.beginPasswordChangeAttempt(USER_ID)
    );

    assertRateLimited(
        () -> service.beginPasswordChangeAttempt(USER_ID)
    );
  }

  @Test
  @DisplayName("Should allow attempts after the lock expires")
  void shouldAllowAttemptsAfterLockDuration() {
    beginMaximumPasswordChangeAttempts(USER_ID);

    assertRateLimited(
        () -> service.beginPasswordChangeAttempt(USER_ID)
    );

    clock.advance(LOCK_DURATION);

    assertDoesNotThrow(
        () -> service.beginPasswordChangeAttempt(USER_ID)
    );
  }
}
