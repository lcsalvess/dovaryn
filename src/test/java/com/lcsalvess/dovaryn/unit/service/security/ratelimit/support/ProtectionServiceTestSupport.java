package com.lcsalvess.dovaryn.unit.service.security.ratelimit.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lcsalvess.dovaryn.exception.security.RateLimitExceededException;
import com.lcsalvess.dovaryn.exception.security.RateLimitOperation;
import com.lcsalvess.dovaryn.exception.security.RateLimitScope;
import com.lcsalvess.dovaryn.properties.security.LoginRateLimitProperties;
import com.lcsalvess.dovaryn.service.security.ratelimit.LoginAttempt;
import com.lcsalvess.dovaryn.service.security.ratelimit.PasswordChangeAttempt;
import com.lcsalvess.dovaryn.service.security.ratelimit.RateLimitProtectionService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Objects;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.function.Executable;

public abstract class ProtectionServiceTestSupport {

  protected static final Instant INITIAL_INSTANT =
      Instant.parse("2026-01-01T12:00:00Z");

  protected static final String TEST_IP = "192.0.2.10";
  protected static final String OTHER_IP = "192.0.2.11";
  protected static final String TEST_USERNAME = "test.user";

  protected static final int DEFAULT_IP_CAPACITY = 1000;

  protected static final Duration IP_REFILL_PERIOD =
      Duration.ofMinutes(1);

  protected static final int MAX_FAILED_ATTEMPTS = 3;
  protected static final int MAX_FAILED_ATTEMPTS_PER_USERNAME = 6;

  protected static final Duration FAILURE_WINDOW =
      Duration.ofMinutes(10);

  protected static final Duration LOCK_DURATION =
      Duration.ofMinutes(5);

  protected static final long MAXIMUM_TRACKED_KEYS = 1000;

  protected MutableClock clock;
  protected SimpleMeterRegistry meterRegistry;
  protected RateLimitProtectionService service;

  @BeforeEach
  protected void setUpProtectionService() {
    clock = new MutableClock(INITIAL_INSTANT, ZoneOffset.UTC);
    meterRegistry = new SimpleMeterRegistry();

    configureDefaultService();
  }

  @AfterEach
  protected void tearDownProtectionService() {
    meterRegistry.close();
  }

  protected final void configureDefaultService() {
    configureService(new LoginRateLimitProperties(
        DEFAULT_IP_CAPACITY,
        IP_REFILL_PERIOD,
        MAX_FAILED_ATTEMPTS,
        MAX_FAILED_ATTEMPTS_PER_USERNAME,
        FAILURE_WINDOW,
        LOCK_DURATION,
        MAXIMUM_TRACKED_KEYS
    ));
  }

  protected final void configureService(
      LoginRateLimitProperties properties
  ) {
    Objects.requireNonNull(
        properties,
        "Rate limit properties must not be null."
    );

    service = new RateLimitProtectionService(
        properties,
        clock,
        meterRegistry
    );
  }

  protected LoginAttempt beginAttempts(
      String ip,
      String username,
      int attempts
  ) {
    requirePositiveAttempts(attempts);

    LoginAttempt lastAttempt = null;

    for (int attempt = 0; attempt < attempts; attempt++) {
      lastAttempt = service.beginAttempt(ip, username);
    }

    return lastAttempt;
  }

  protected LoginAttempt beginAttemptsFromDistinctIps(
      int firstIpNumber,
      String username,
      int attempts
  ) {
    requirePositiveAttempts(attempts);

    LoginAttempt lastAttempt = null;

    for (int attempt = 0; attempt < attempts; attempt++) {
      lastAttempt = service.beginAttempt(
          ipNumber(firstIpNumber + attempt),
          username
      );
    }

    return lastAttempt;
  }

  protected PasswordChangeAttempt beginMaximumPasswordChangeAttempts(
      long userId
  ) {
    PasswordChangeAttempt lastAttempt = null;

    for (int attempt = 0; attempt < MAX_FAILED_ATTEMPTS; attempt++) {
      lastAttempt = service.beginPasswordChangeAttempt(userId);
    }

    return lastAttempt;
  }

  protected static String ipNumber(int number) {
    return "203.0.113." + number;
  }

  protected void assertRateLimited(Executable action) {
    assertThrows(
        RateLimitExceededException.class,
        action
    );
  }

  protected RateLimitExceededException assertRateLimitedAndGetException(
      Executable action
  ) {
    return assertThrows(
        RateLimitExceededException.class,
        action
    );
  }

  protected static void assertRejection(
      RateLimitExceededException exception,
      RateLimitOperation expectedOperation,
      RateLimitScope expectedScope
  ) {
    assertEquals(expectedOperation, exception.getOperation());
    assertEquals(expectedScope, exception.getScope());
  }

  private static void requirePositiveAttempts(int attempts) {
    if (attempts < 1) {
      throw new IllegalArgumentException(
          "At least one attempt is required."
      );
    }
  }

  protected static final class MutableClock extends Clock {

    private Instant currentInstant;
    private final ZoneId zone;

    private MutableClock(Instant currentInstant, ZoneId zone) {
      this.currentInstant = currentInstant;
      this.zone = zone;
    }

    @Override
    public ZoneId getZone() {
      return zone;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return new MutableClock(currentInstant, zone);
    }

    @Override
    public Instant instant() {
      return currentInstant;
    }

    @Override
    public long millis() {
      return currentInstant.toEpochMilli();
    }

    public void advance(Duration duration) {
      currentInstant = currentInstant.plus(duration);
    }
  }
}
