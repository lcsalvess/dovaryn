package com.lcsalvess.dovaryn.unit.service.security.ratelimit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lcsalvess.dovaryn.exception.security.RateLimitExceededException;
import com.lcsalvess.dovaryn.exception.security.RateLimitOperation;
import com.lcsalvess.dovaryn.exception.security.RateLimitScope;
import com.lcsalvess.dovaryn.service.security.ratelimit.LoginAttempt;
import com.lcsalvess.dovaryn.unit.service.security.ratelimit.support.ProtectionServiceTestSupport;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Username rate limiting")
class UsernameTests extends ProtectionServiceTestSupport {

  @Test
  @DisplayName("Should block the username after reaching the limit across different IPs")
  void shouldBlockUsernameAcrossDifferentIps() {
    beginAttemptsFromDistinctIps(
        1,
        TEST_USERNAME,
        MAX_FAILED_ATTEMPTS_PER_USERNAME
    );

    RateLimitExceededException exception =
        assertRateLimitedAndGetException(
            () -> service.beginAttempt(
                ipNumber(MAX_FAILED_ATTEMPTS_PER_USERNAME + 1),
                TEST_USERNAME
            )
        );

    assertRejection(
        exception,
        RateLimitOperation.LOGIN,
        RateLimitScope.USERNAME
    );

    assertEquals(300L, exception.getRetryAfterSeconds());
  }

  @Test
  @DisplayName("Should normalize the username for the global limit")
  void shouldNormalizeUsernameInGlobalLimit() {
    beginAttemptsFromDistinctIps(
        1,
        "TEST.USER",
        MAX_FAILED_ATTEMPTS_PER_USERNAME
    );

    assertRateLimited(
        () -> service.beginAttempt(ipNumber(100), "test.user")
    );
  }

  @Test
  @DisplayName(
      "Should treat a null username as an empty username for the global limit"
  )
  void shouldTreatNullUsernameAsEmptyForGlobalLimit() {
    beginAttemptsFromDistinctIps(
        1,
        null,
        MAX_FAILED_ATTEMPTS_PER_USERNAME
    );

    RateLimitExceededException exception =
        assertRateLimitedAndGetException(
            () -> service.beginAttempt(ipNumber(100), "")
        );

    assertRejection(
        exception,
        RateLimitOperation.LOGIN,
        RateLimitScope.USERNAME
    );
  }

  @Test
  @DisplayName("Should not affect another username")
  void shouldNotAffectAnotherUsername() {
    beginAttemptsFromDistinctIps(
        1,
        TEST_USERNAME,
        MAX_FAILED_ATTEMPTS_PER_USERNAME
    );

    assertDoesNotThrow(
        () -> service.beginAttempt(ipNumber(100), "another.user")
    );
  }

  @Test
  @DisplayName(
      "Should not count a username-rejected attempt against the username/IP pair"
  )
  void shouldReleaseUsernameAndIpWhenRejectedByUsername() {
    beginAttempts(
        TEST_IP,
        TEST_USERNAME,
        MAX_FAILED_ATTEMPTS - 1
    );

    beginAttemptsFromDistinctIps(
        1,
        TEST_USERNAME,
        MAX_FAILED_ATTEMPTS_PER_USERNAME
            - (MAX_FAILED_ATTEMPTS - 1)
    );

    clock.advance(Duration.ofMinutes(1));

    RateLimitExceededException exception =
        assertRateLimitedAndGetException(
            () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
        );

    assertRejection(
        exception,
        RateLimitOperation.LOGIN,
        RateLimitScope.USERNAME
    );

    clock.advance(Duration.ofMinutes(4));

    assertDoesNotThrow(
        () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
    );
  }

  @Test
  @DisplayName("Should reset the username counter after a successful login")
  void shouldClearUsernameCounterAfterSuccessfulLogin() {
    LoginAttempt lastAttempt = beginAttemptsFromDistinctIps(
        1,
        TEST_USERNAME,
        MAX_FAILED_ATTEMPTS_PER_USERNAME - 1
    );

    service.recordSuccessfulLogin(lastAttempt);

    beginAttemptsFromDistinctIps(
        100,
        TEST_USERNAME,
        MAX_FAILED_ATTEMPTS_PER_USERNAME
    );

    assertRateLimited(
        () -> service.beginAttempt(ipNumber(200), TEST_USERNAME)
    );
  }

  @Test
  @DisplayName("Should clear the username/IP lock without affecting other users")
  void shouldClearUsernameAndIpLockOfOnlyThatUser() {
    beginAttempts(TEST_IP, "user.a", MAX_FAILED_ATTEMPTS);
    beginAttempts(TEST_IP, "user.b", MAX_FAILED_ATTEMPTS);

    service.clearFailures("USER.A");

    assertDoesNotThrow(
        () -> service.beginAttempt(TEST_IP, "user.a")
    );

    assertRateLimited(
        () -> service.beginAttempt(TEST_IP, "user.b")
    );
  }

  @Test
  @DisplayName("Should clear the username lock across all IP addresses")
  void shouldClearUsernameLock() {
    beginAttemptsFromDistinctIps(
        1,
        TEST_USERNAME,
        MAX_FAILED_ATTEMPTS_PER_USERNAME
    );

    assertRateLimited(
        () -> service.beginAttempt(ipNumber(100), TEST_USERNAME)
    );

    service.clearFailures(TEST_USERNAME);

    assertDoesNotThrow(
        () -> service.beginAttempt(ipNumber(100), TEST_USERNAME)
    );
  }
}
