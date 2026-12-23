package com.lcsalvess.dovaryn.unit.service.security.ratelimit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lcsalvess.dovaryn.exception.security.RateLimitExceededException;
import com.lcsalvess.dovaryn.exception.security.RateLimitOperation;
import com.lcsalvess.dovaryn.exception.security.RateLimitScope;
import com.lcsalvess.dovaryn.properties.security.LoginRateLimitProperties;
import com.lcsalvess.dovaryn.service.security.ratelimit.LoginAttempt;
import com.lcsalvess.dovaryn.unit.service.security.ratelimit.support.ProtectionServiceTestSupport;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Username and IP rate limiting")
class UsernameAndIpTests extends ProtectionServiceTestSupport {

  @Test
  @DisplayName("Should not block before reaching the maximum number of attempts")
  void shouldNotBlockBeforeMaximumAttempts() {
    beginAttempts(TEST_IP, TEST_USERNAME, MAX_FAILED_ATTEMPTS - 1);

    assertDoesNotThrow(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );
  }

  @Test
  @DisplayName("Should block the next attempt after reaching the limit")
  void shouldBlockAfterMaximumAttempts() {
    beginAttempts(TEST_IP, TEST_USERNAME, MAX_FAILED_ATTEMPTS);

    RateLimitExceededException exception =
        assertRateLimitedAndGetException(
            () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
        );

    assertRejection(
        exception,
        RateLimitOperation.LOGIN,
        RateLimitScope.USERNAME_AND_IP
    );

    assertEquals(300L, exception.getRetryAfterSeconds());
  }

  @Test
  @DisplayName(
      "Should block after the first attempt when the configured limit is one"
  )
  void shouldBlockAfterFirstAttemptWhenMaximumIsOne() {
    configureServiceWithLimits(1, 1, LOCK_DURATION);

    service.beginAttempt(TEST_IP, TEST_USERNAME);

    assertRateLimited(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );
  }

  @Test
  @DisplayName("Should normalize usernames without case sensitivity")
  void shouldNormalizeUsernameCase() {
    beginAttempts(TEST_IP, "TEST.USER", MAX_FAILED_ATTEMPTS);

    assertRateLimited(
        () -> service.beginAttempt(TEST_IP, "test.user")
    );
  }

  @Test
  @DisplayName("Should not block the same username from another IP address")
  void shouldNotBlockSameUsernameFromAnotherIp() {
    beginAttempts(TEST_IP, TEST_USERNAME, MAX_FAILED_ATTEMPTS);

    assertRateLimited(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );

    assertDoesNotThrow(
        () -> service.beginAttempt(OTHER_IP, TEST_USERNAME)
    );
  }

  @Test
  @DisplayName("Should not block another username from the same IP address")
  void shouldNotBlockAnotherUsernameFromSameIp() {
    beginAttempts(TEST_IP, TEST_USERNAME, MAX_FAILED_ATTEMPTS);

    assertDoesNotThrow(
        () -> service.beginAttempt(TEST_IP, "another.user")
    );
  }

  @Test
  @DisplayName("Should keep an active lock without extending its duration")
  void shouldNotExtendActiveLockWhenAnotherAttemptIsRejected() {
    beginAttempts(TEST_IP, TEST_USERNAME, MAX_FAILED_ATTEMPTS);

    clock.advance(Duration.ofMinutes(1));

    RateLimitExceededException exception =
        assertRateLimitedAndGetException(
            () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
        );

    assertEquals(240L, exception.getRetryAfterSeconds());

    clock.advance(Duration.ofMinutes(4));

    assertDoesNotThrow(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );
  }

  @Test
  @DisplayName("Should reset the count when the failure window expires")
  void shouldResetCountAfterFailureWindowExpires() {
    beginAttempts(TEST_IP, TEST_USERNAME, MAX_FAILED_ATTEMPTS - 1);

    clock.advance(FAILURE_WINDOW);

    beginAttempts(TEST_IP, TEST_USERNAME, MAX_FAILED_ATTEMPTS);

    assertRateLimited(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );
  }

  @Test
  @DisplayName("Should reset the count after the lock expires")
  void shouldStartNewSequenceAfterLockExpires() {
    beginAttempts(TEST_IP, TEST_USERNAME, MAX_FAILED_ATTEMPTS);

    assertRateLimited(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );

    clock.advance(LOCK_DURATION);

    beginAttempts(TEST_IP, TEST_USERNAME, MAX_FAILED_ATTEMPTS);

    assertRateLimited(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );
  }

  @Test
  @DisplayName("Should clear the count and lock after a successful login")
  void shouldClearStateAfterSuccessfulLogin() {
    LoginAttempt lastAttempt =
        beginAttempts(TEST_IP, TEST_USERNAME, MAX_FAILED_ATTEMPTS);

    assertRateLimited(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );

    service.recordSuccessfulLogin(lastAttempt);

    beginAttempts(TEST_IP, TEST_USERNAME, MAX_FAILED_ATTEMPTS);

    assertRateLimited(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );
  }

  @Test
  @DisplayName("Should undo the count for a cancelled attempt")
  void shouldReleaseCancelledAttempt() {
    service.beginAttempt(TEST_IP, TEST_USERNAME);

    LoginAttempt cancelledAttempt =
        service.beginAttempt(TEST_IP, TEST_USERNAME);

    service.cancelAttempt(cancelledAttempt);

    beginAttempts(
        TEST_IP,
        TEST_USERNAME,
        MAX_FAILED_ATTEMPTS - 1
    );

    assertRateLimited(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );
  }

  @Test
  @DisplayName("Should lift the lock started by a cancelled attempt")
  void shouldLiftLockStartedByCancelledAttempt() {
    LoginAttempt lastAttempt =
        beginAttempts(TEST_IP, TEST_USERNAME, MAX_FAILED_ATTEMPTS);

    service.cancelAttempt(lastAttempt);

    assertDoesNotThrow(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );

    assertRateLimited(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );
  }

  @Test
  @DisplayName(
      "Should not affect a newer sequence when an older attempt is cancelled"
  )
  void shouldNotAffectNewerSequenceWhenCancellingOldAttempt() {
    LoginAttempt oldAttempt =
        service.beginAttempt(TEST_IP, TEST_USERNAME);

    clock.advance(FAILURE_WINDOW);

    service.beginAttempt(TEST_IP, TEST_USERNAME);

    service.cancelAttempt(oldAttempt);

    beginAttempts(
        TEST_IP,
        TEST_USERNAME,
        MAX_FAILED_ATTEMPTS - 1
    );

    assertRateLimited(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );
  }

  @Test
  @DisplayName("Should round Retry-After up when the lock has a fractional second")
  void shouldRoundUpRetryAfterWhenLockHasFractionalSeconds() {
    configureServiceWithLimits(
        MAX_FAILED_ATTEMPTS,
        MAX_FAILED_ATTEMPTS_PER_USERNAME,
        Duration.ofMillis(1500)
    );

    beginAttempts(TEST_IP, TEST_USERNAME, MAX_FAILED_ATTEMPTS);

    RateLimitExceededException exception =
        assertRateLimitedAndGetException(
            () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
        );

    assertEquals(2L, exception.getRetryAfterSeconds());
  }

  @Test
  @DisplayName("Should return at least one second for a subsecond lock")
  void shouldReturnAtLeastOneSecondForSubsecondLock() {
    configureServiceWithLimits(
        MAX_FAILED_ATTEMPTS,
        MAX_FAILED_ATTEMPTS_PER_USERNAME,
        Duration.ofMillis(500)
    );

    beginAttempts(TEST_IP, TEST_USERNAME, MAX_FAILED_ATTEMPTS);

    RateLimitExceededException exception =
        assertRateLimitedAndGetException(
            () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
        );

    assertEquals(1L, exception.getRetryAfterSeconds());
  }

  @Test
  @DisplayName("Should preserve the exact Retry-After for whole seconds")
  void shouldKeepExactWholeSecondsInRetryAfter() {
    configureServiceWithLimits(
        MAX_FAILED_ATTEMPTS,
        MAX_FAILED_ATTEMPTS_PER_USERNAME,
        Duration.ofSeconds(15)
    );

    beginAttempts(TEST_IP, TEST_USERNAME, MAX_FAILED_ATTEMPTS);

    RateLimitExceededException exception =
        assertRateLimitedAndGetException(
            () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
        );

    assertEquals(15L, exception.getRetryAfterSeconds());
  }

  private void configureServiceWithLimits(
      int maxFailedAttempts,
      int maxFailedAttemptsPerUsername,
      Duration lockDuration
  ) {
    configureService(new LoginRateLimitProperties(
        DEFAULT_IP_CAPACITY,
        IP_REFILL_PERIOD,
        maxFailedAttempts,
        maxFailedAttemptsPerUsername,
        FAILURE_WINDOW,
        lockDuration,
        MAXIMUM_TRACKED_KEYS
    ));
  }
}
