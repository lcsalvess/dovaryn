package com.lcsalvess.dovaryn.unit.service.security.ratelimit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lcsalvess.dovaryn.exception.security.RateLimitExceededException;
import com.lcsalvess.dovaryn.properties.security.LoginRateLimitProperties;
import com.lcsalvess.dovaryn.support.concurrency.ConcurrentTestSupport;
import com.lcsalvess.dovaryn.unit.service.security.ratelimit.support.ProtectionServiceTestSupport;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.IntFunction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Concurrent requests")
class ConcurrencyTests extends ProtectionServiceTestSupport {

  private static final int THREADS = 50;

  private static final Duration CONCURRENCY_TIMEOUT =
      Duration.ofSeconds(10);

  @Test
  @DisplayName(
      "Should admit at most the username/IP limit under concurrent requests"
  )
  void shouldAdmitOnlyMaximumAttemptsForSameUsernameAndIp()
      throws Exception {

    configureService(new LoginRateLimitProperties(
        DEFAULT_IP_CAPACITY,
        IP_REFILL_PERIOD,
        5,
        100,
        FAILURE_WINDOW,
        LOCK_DURATION,
        MAXIMUM_TRACKED_KEYS
    ));

    int admitted = countAdmittedConcurrently(index -> TEST_IP);

    assertEquals(5, admitted);
  }

  @Test
  @DisplayName(
      "Should admit at most the per-user limit under concurrent requests from different IPs"
  )
  void shouldAdmitOnlyMaximumAttemptsForSameUsername()
      throws Exception {

    configureService(new LoginRateLimitProperties(
        DEFAULT_IP_CAPACITY,
        IP_REFILL_PERIOD,
        3,
        10,
        FAILURE_WINDOW,
        LOCK_DURATION,
        MAXIMUM_TRACKED_KEYS
    ));

    int admitted = countAdmittedConcurrently(
        ConcurrencyTests::ipNumberForThread
    );

    assertEquals(10, admitted);
  }

  private static String ipNumberForThread(int index) {
    return "198.51.100." + (index + 1);
  }

  private int countAdmittedConcurrently(
      IntFunction<String> ipForThread
  ) throws Exception {

    List<Callable<Boolean>> tasks = new ArrayList<>(THREADS);

    for (int i = 0; i < THREADS; i++) {
      tasks.add(attempt(ipForThread.apply(i)));
    }

    List<Boolean> results = ConcurrentTestSupport.runConcurrently(
        tasks,
        CONCURRENCY_TIMEOUT
    );

    assertEquals(
        THREADS,
        results.size(),
        "Every concurrent request should produce a result."
    );

    return Math.toIntExact(
        results.stream()
            .filter(Boolean::booleanValue)
            .count()
    );
  }

  private Callable<Boolean> attempt(String ip) {
    return () -> {
      try {
        service.beginAttempt(ip, TEST_USERNAME);
        return true;
      } catch (RateLimitExceededException exception) {
        return false;
      }
    };
  }
}
