package com.lcsalvess.dovaryn.unit.service.security.ratelimit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.lcsalvess.dovaryn.exception.security.RateLimitExceededException;
import com.lcsalvess.dovaryn.exception.security.RateLimitOperation;
import com.lcsalvess.dovaryn.exception.security.RateLimitScope;
import com.lcsalvess.dovaryn.properties.security.LoginRateLimitProperties;
import com.lcsalvess.dovaryn.support.logging.LogCaptureExtension;
import com.lcsalvess.dovaryn.unit.service.security.ratelimit.support.ProtectionServiceTestSupport;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

@DisplayName("Rejection logging")
class RejectionLoggingTests extends ProtectionServiceTestSupport {

  private static final String RATE_LIMIT_LOGGER_NAME =
      "com.lcsalvess.dovaryn.service.security.ratelimit";

  private static final long SENSITIVE_USER_ID = 987654321L;

  @RegisterExtension
  private final LogCaptureExtension logs =
      LogCaptureExtension.forNames(RATE_LIMIT_LOGGER_NAME)
          .withLevel(Level.WARN);

  @Test
  @DisplayName("Should not expose client IP addresses in rejection logs")
  void shouldNotExposeClientIpInRejectionLogs() {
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

    RateLimitExceededException exception =
        assertRateLimitedAndGetException(
            () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
        );

    assertRejection(
        exception,
        RateLimitOperation.LOGIN,
        RateLimitScope.CLIENT_IP
    );

    assertSanitizedWarning(
        RateLimitOperation.LOGIN,
        RateLimitScope.CLIENT_IP,
        TEST_IP,
        TEST_USERNAME
    );
  }

  @Test
  @DisplayName(
      "Should not expose username or IP addresses in username/IP rejection logs"
  )
  void shouldNotExposeUsernameAndIpInRejectionLogs() {
    beginAttempts(
        TEST_IP,
        TEST_USERNAME,
        MAX_FAILED_ATTEMPTS
    );

    RateLimitExceededException exception =
        assertRateLimitedAndGetException(
            () -> service.beginAttempt(TEST_IP, TEST_USERNAME)
        );

    assertRejection(
        exception,
        RateLimitOperation.LOGIN,
        RateLimitScope.USERNAME_AND_IP
    );

    assertSanitizedWarning(
        RateLimitOperation.LOGIN,
        RateLimitScope.USERNAME_AND_IP,
        TEST_IP,
        TEST_USERNAME
    );
  }

  @Test
  @DisplayName("Should not expose usernames in username rejection logs")
  void shouldNotExposeUsernameInRejectionLogs() {
    beginAttemptsFromDistinctIps(
        1,
        TEST_USERNAME,
        MAX_FAILED_ATTEMPTS_PER_USERNAME
    );

    String rejectedIp = ipNumber(100);

    RateLimitExceededException exception =
        assertRateLimitedAndGetException(
            () -> service.beginAttempt(rejectedIp, TEST_USERNAME)
        );

    assertRejection(
        exception,
        RateLimitOperation.LOGIN,
        RateLimitScope.USERNAME
    );

    assertSanitizedWarning(
        RateLimitOperation.LOGIN,
        RateLimitScope.USERNAME,
        TEST_USERNAME,
        rejectedIp
    );
  }

  @Test
  @DisplayName("Should not expose user IDs in password change rejection logs")
  void shouldNotExposeUserIdInRejectionLogs() {
    beginMaximumPasswordChangeAttempts(SENSITIVE_USER_ID);

    RateLimitExceededException exception =
        assertRateLimitedAndGetException(
            () -> service.beginPasswordChangeAttempt(SENSITIVE_USER_ID)
        );

    assertRejection(
        exception,
        RateLimitOperation.PASSWORD_CHANGE,
        RateLimitScope.USER_ID
    );

    assertSanitizedWarning(
        RateLimitOperation.PASSWORD_CHANGE,
        RateLimitScope.USER_ID,
        String.valueOf(SENSITIVE_USER_ID),
        "user:" + SENSITIVE_USER_ID
    );
  }

  private void assertSanitizedWarning(
      RateLimitOperation operation,
      RateLimitScope scope,
      String... sensitiveValues
  ) {
    List<ILoggingEvent> warningEvents = logs.events(Level.WARN);

    assertEquals(
        1,
        warningEvents.size(),
        "Exactly one warning should be recorded."
    );

    String message = warningEvents.getFirst().getFormattedMessage();

    assertTrue(
        message.contains("operation=" + operation.metricTag()),
        "The log should contain the operation tag."
    );

    assertTrue(
        message.contains("scope=" + scope.metricTag()),
        "The log should contain the scope tag."
    );

    for (String sensitiveValue : sensitiveValues) {
      assertFalse(
          message.contains(sensitiveValue),
          "The log must not expose sensitive value: " + sensitiveValue
      );
    }
  }
}
