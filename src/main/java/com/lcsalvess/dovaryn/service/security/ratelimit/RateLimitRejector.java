package com.lcsalvess.dovaryn.service.security.ratelimit;

import com.lcsalvess.dovaryn.exception.security.RateLimitExceededException;
import com.lcsalvess.dovaryn.exception.security.RateLimitOperation;
import com.lcsalvess.dovaryn.exception.security.RateLimitScope;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Builds rate limit rejections, recording the metric and the log entry.
 */
final class RateLimitRejector {

  private static final Logger log =
      LoggerFactory.getLogger(RateLimitRejector.class);

  private static final String REJECTION_METRIC =
      "security.rate_limit.rejected";

  private final Map<RateLimitOperation, Map<RateLimitScope, Counter>>
      rejectionCounters;

  RateLimitRejector(MeterRegistry meterRegistry) {
    Map<RateLimitOperation, Map<RateLimitScope, Counter>> counters =
        new EnumMap<>(RateLimitOperation.class);

    register(
        counters,
        meterRegistry,
        RateLimitOperation.LOGIN,
        RateLimitScope.CLIENT_IP
    );
    register(
        counters,
        meterRegistry,
        RateLimitOperation.LOGIN,
        RateLimitScope.USERNAME_AND_IP
    );
    register(
        counters,
        meterRegistry,
        RateLimitOperation.LOGIN,
        RateLimitScope.USERNAME
    );
    register(
        counters,
        meterRegistry,
        RateLimitOperation.PASSWORD_CHANGE,
        RateLimitScope.USER_ID
    );

    counters.replaceAll((operation, byScope) -> Map.copyOf(byScope));
    this.rejectionCounters = Map.copyOf(counters);
  }

  /**
   * Records the rejection and returns the exception to be thrown.
   */
  RateLimitExceededException reject(
      RateLimitOperation operation,
      RateLimitScope scope,
      Duration wait
  ) {
    Map<RateLimitScope, Counter> byScope =
        rejectionCounters.getOrDefault(operation, Map.of());

    Counter counter = byScope.get(scope);

    if (counter == null) {
      throw new IllegalStateException(
          "No rejection counter registered for operation "
              + operation + " and scope " + scope
      );
    }

    counter.increment();

    log.warn(
        "Request rejected: rate limit exceeded. "
            + "operation={}, scope={}",
        operation.metricTag(),
        scope.metricTag()
    );

    return new RateLimitExceededException(
        retryAfterSeconds(wait),
        operation,
        scope
    );
  }

  private static void register(
      Map<RateLimitOperation, Map<RateLimitScope, Counter>> counters,
      MeterRegistry meterRegistry,
      RateLimitOperation operation,
      RateLimitScope scope
  ) {
    Counter counter = Counter.builder(REJECTION_METRIC)
        .description("Requests rejected by the security rate limiter")
        .tag("operation", operation.metricTag())
        .tag("scope", scope.metricTag())
        .register(meterRegistry);

    counters
        .computeIfAbsent(
            operation,
            ignored -> new EnumMap<>(RateLimitScope.class)
        )
        .put(scope, counter);
  }

  private static long retryAfterSeconds(Duration duration) {
    if (duration.isNegative() || duration.isZero()) {
      return 1L;
    }

    long seconds = duration.getSeconds();

    if (duration.getNano() > 0) {
      seconds++;
    }

    return Math.max(1L, seconds);
  }
}
