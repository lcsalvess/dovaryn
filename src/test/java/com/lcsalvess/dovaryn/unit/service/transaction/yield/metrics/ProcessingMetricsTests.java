package com.lcsalvess.dovaryn.unit.service.transaction.yield.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldProcessingResult;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldRunStatus;
import com.lcsalvess.dovaryn.service.transaction.yield.metrics.YieldProcessingMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Yield Processing Metrics")
class ProcessingMetricsTests {

  private static final String RUNS_METRIC =
      "yield.processing.runs";
  private static final String DURATION_METRIC =
      "yield.processing.duration";
  private static final String PERIODS_METRIC =
      "yield.processing.periods";
  private static final String ATTEMPTED_PERIODS_METRIC =
      "yield.processing.periods.attempted";
  private static final String RETRIES_METRIC =
      "yield.processing.retries";
  private static final String SKIPPED_ACCOUNTS_METRIC =
      "yield.processing.accounts.skipped";
  private static final String LAST_SUCCESSFUL_RUN_TIMESTAMP_METRIC =
      "yield.processing.last.successful.run.timestamp";

  private static final Instant COMPLETED_AT =
      Instant.parse("2026-12-17T03:05:00Z");

  private SimpleMeterRegistry meterRegistry;
  private YieldProcessingMetrics metrics;

  @BeforeEach
  void setUp() {
    meterRegistry = new SimpleMeterRegistry();
    metrics = new YieldProcessingMetrics(meterRegistry);
  }

  @AfterEach
  void tearDown() {
    meterRegistry.close();
  }

  @Test
  @DisplayName("Should record execution outcomes and durations")
  void shouldRecordExecutionOutcomesAndDurations() {
    for (DailyYieldRunStatus status : DailyYieldRunStatus.values()) {
      metrics.recordRun(
          status,
          Duration.ofMillis(125),
          COMPLETED_AT
      );

      String outcome = status.name().toLowerCase(Locale.ROOT);

      assertThat(runCount(outcome)).isEqualTo(1.0);
      assertThat(durationCount(outcome)).isEqualTo(1L);
      assertThat(durationTotalMillis(outcome)).isEqualTo(125.0);
    }
  }

  @Test
  @DisplayName("Should initialize the successful run timestamp with zero")
  void shouldInitializeSuccessfulRunTimestampWithZero() {
    assertThat(lastSuccessfulRunTimestamp()).isZero();
  }

  @Test
  @DisplayName("Should update the timestamp only after a successful run")
  void shouldUpdateTimestampOnlyAfterSuccessfulRun() {
    metrics.recordRun(
        DailyYieldRunStatus.COMPLETED,
        Duration.ofMillis(100),
        COMPLETED_AT
    );

    double successfulTimestamp = lastSuccessfulRunTimestamp();

    assertThat(successfulTimestamp)
        .isEqualTo((double) COMPLETED_AT.getEpochSecond());

    metrics.recordRun(
        DailyYieldRunStatus.COMPLETED_WITH_FAILURES,
        Duration.ofMillis(100),
        COMPLETED_AT.plusSeconds(60)
    );

    metrics.recordRun(
        DailyYieldRunStatus.ABORTED,
        Duration.ofMillis(100),
        COMPLETED_AT.plusSeconds(120)
    );

    assertThat(lastSuccessfulRunTimestamp())
        .isEqualTo(successfulTimestamp);
  }

  @Test
  @DisplayName("Should record processing results and operational counters")
  void shouldRecordProcessingResultsAndOperationalCounters() {
    for (DailyYieldProcessingResult result
        : DailyYieldProcessingResult.values()) {
      metrics.recordPeriodResult(result);

      assertThat(periodCount(
          result.name().toLowerCase(Locale.ROOT)
      )).isEqualTo(1.0);
    }

    metrics.recordAttemptedPeriod();
    metrics.recordFailedPeriod();
    metrics.recordUnknownPeriod();
    metrics.recordRetry();
    metrics.recordSkippedAccount();

    assertThat(counterCount(ATTEMPTED_PERIODS_METRIC)).isEqualTo(1.0);
    assertThat(periodCount(YieldProcessingMetrics.FAILED_RESULT_TAG))
        .isEqualTo(1.0);
    assertThat(periodCount(YieldProcessingMetrics.UNKNOWN_RESULT_TAG))
        .isEqualTo(1.0);
    assertThat(counterCount(RETRIES_METRIC)).isEqualTo(1.0);
    assertThat(counterCount(SKIPPED_ACCOUNTS_METRIC)).isEqualTo(1.0);
  }

  @Test
  @DisplayName("Should not reuse a processing result name as a reserved result tag")
  void shouldNotReuseProcessingResultNameAsReservedResultTag() {
    List<String> resultTags = Arrays.stream(DailyYieldProcessingResult.values())
        .map(result -> result.name().toLowerCase(Locale.ROOT))
        .toList();

    assertThat(resultTags)
        .doesNotContain(
            YieldProcessingMetrics.FAILED_RESULT_TAG,
            YieldProcessingMetrics.UNKNOWN_RESULT_TAG
        );
  }

  @Test
  @DisplayName("Should register one distinct period counter per result tag")
  void shouldRegisterOneDistinctPeriodCounterPerResultTag() {
    List<String> registeredTags = meterRegistry.find(PERIODS_METRIC)
        .counters()
        .stream()
        .map(Counter::getId)
        .map(id -> id.getTag("result"))
        .toList();

    // A collision would make Micrometer return the same counter twice,
    // leaving fewer distinct meters than expected.
    assertThat(registeredTags)
        .hasSize(DailyYieldProcessingResult.values().length + 2)
        .doesNotHaveDuplicates()
        .contains(
            YieldProcessingMetrics.FAILED_RESULT_TAG,
            YieldProcessingMetrics.UNKNOWN_RESULT_TAG
        );
  }

  @Test
  @DisplayName("Should keep failed and unknown counts separate from processing results")
  void shouldKeepFailedAndUnknownCountsSeparateFromProcessingResults() {
    for (DailyYieldProcessingResult result
        : DailyYieldProcessingResult.values()) {
      metrics.recordPeriodResult(result);
    }

    metrics.recordFailedPeriod();
    metrics.recordFailedPeriod();
    metrics.recordUnknownPeriod();

    for (DailyYieldProcessingResult result
        : DailyYieldProcessingResult.values()) {
      assertThat(periodCount(result.name().toLowerCase(Locale.ROOT)))
          .isEqualTo(1.0);
    }

    assertThat(periodCount(YieldProcessingMetrics.FAILED_RESULT_TAG))
        .isEqualTo(2.0);
    assertThat(periodCount(YieldProcessingMetrics.UNKNOWN_RESULT_TAG))
        .isEqualTo(1.0);
  }

  private double runCount(String outcome) {
    return meterRegistry.get(RUNS_METRIC)
        .tag("outcome", outcome)
        .counter()
        .count();
  }

  private long durationCount(String outcome) {
    return meterRegistry.get(DURATION_METRIC)
        .tag("outcome", outcome)
        .timer()
        .count();
  }

  private double durationTotalMillis(String outcome) {
    return meterRegistry.get(DURATION_METRIC)
        .tag("outcome", outcome)
        .timer()
        .totalTime(TimeUnit.MILLISECONDS);
  }

  private double periodCount(String result) {
    return meterRegistry.get(PERIODS_METRIC)
        .tag("result", result)
        .counter()
        .count();
  }

  private double counterCount(String metric) {
    return meterRegistry.get(metric)
        .counter()
        .count();
  }

  private double lastSuccessfulRunTimestamp() {
    return meterRegistry.get(LAST_SUCCESSFUL_RUN_TIMESTAMP_METRIC)
        .gauge()
        .value();
  }
}
