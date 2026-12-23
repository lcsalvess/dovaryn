package com.lcsalvess.dovaryn.unit.service.transaction.idempotency.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lcsalvess.dovaryn.service.transaction.idempotency.metrics.IdempotencyCleanupMetrics;
import com.lcsalvess.dovaryn.service.transaction.idempotency.metrics.IdempotencyCleanupMetrics.Outcome;
import com.lcsalvess.dovaryn.service.transaction.idempotency.metrics.IdempotencyCleanupMetrics.Trigger;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayName("Idempotency cleanup metrics")
class CleanupMetricsTests {

  private static final String RUNS_METRIC =
      "idempotency.cleanup.runs";
  private static final String DELETED_RECORDS_METRIC =
      "idempotency.cleanup.deleted";
  private static final String DURATION_METRIC =
      "idempotency.cleanup.duration";

  private SimpleMeterRegistry meterRegistry;
  private IdempotencyCleanupMetrics cleanupMetrics;

  @BeforeEach
  void setUp() {
    meterRegistry = new SimpleMeterRegistry();
    cleanupMetrics = new IdempotencyCleanupMetrics(meterRegistry);
  }

  @AfterEach
  void tearDown() {
    meterRegistry.close();
  }

  @Nested
  @DisplayName("Successful executions")
  class SuccessfulExecutions {

    @Test
    @DisplayName("Should record successful scheduled cleanup metrics")
    void shouldRecordSuccessfulScheduledCleanupMetrics() {
      Duration duration = Duration.ofMillis(250);

      cleanupMetrics.recordRun(
          Trigger.SCHEDULED,
          Outcome.SUCCESS,
          3,
          duration
      );

      assertEquals(
          1.0,
          counter(
              RUNS_METRIC,
              "trigger", "scheduled",
              "outcome", "success"
          ).count()
      );

      assertEquals(
          3.0,
          counter(
              DELETED_RECORDS_METRIC,
              "trigger", "scheduled"
          ).count()
      );

      Timer timer = timer(
          "trigger", "scheduled",
          "outcome", "success"
      );

      assertEquals(1, timer.count());
      assertEquals(
          250.0,
          timer.totalTime(TimeUnit.MILLISECONDS),
          0.1
      );
    }

    @Test
    @DisplayName("Should record successful startup cleanup metrics")
    void shouldRecordSuccessfulStartupCleanupMetrics() {
      cleanupMetrics.recordRun(
          Trigger.STARTUP,
          Outcome.SUCCESS,
          5,
          Duration.ofMillis(100)
      );

      assertEquals(
          1.0,
          counter(
              RUNS_METRIC,
              "trigger", "startup",
              "outcome", "success"
          ).count()
      );

      assertEquals(
          5.0,
          counter(
              DELETED_RECORDS_METRIC,
              "trigger", "startup"
          ).count()
      );

      assertEquals(
          1,
          timer(
              "trigger", "startup",
              "outcome", "success"
          ).count()
      );
    }

    @Test
    @DisplayName("Should record successful execution when no records are deleted")
    void shouldRecordSuccessfulExecutionWithoutDeletedRecords() {
      cleanupMetrics.recordRun(
          Trigger.SCHEDULED,
          Outcome.SUCCESS,
          0,
          Duration.ZERO
      );

      assertEquals(
          1.0,
          counter(
              RUNS_METRIC,
              "trigger", "scheduled",
              "outcome", "success"
          ).count()
      );

      assertEquals(
          0.0,
          counter(
              DELETED_RECORDS_METRIC,
              "trigger", "scheduled"
          ).count()
      );

      assertEquals(
          1,
          timer(
              "trigger", "scheduled",
              "outcome", "success"
          ).count()
      );
    }
  }

  @Nested
  @DisplayName("Failed executions")
  class FailedExecutions {

    @Test
    @DisplayName("Should record failed startup cleanup metrics")
    void shouldRecordFailedStartupCleanupMetrics() {
      Duration duration = Duration.ofMillis(75);

      cleanupMetrics.recordRun(
          Trigger.STARTUP,
          Outcome.FAILURE,
          0,
          duration
      );

      assertEquals(
          1.0,
          counter(
              RUNS_METRIC,
              "trigger", "startup",
              "outcome", "failure"
          ).count()
      );

      assertEquals(
          0.0,
          counter(
              DELETED_RECORDS_METRIC,
              "trigger", "startup"
          ).count()
      );

      Timer timer = timer(
          "trigger", "startup",
          "outcome", "failure"
      );

      assertEquals(1, timer.count());
      assertEquals(
          75.0,
          timer.totalTime(TimeUnit.MILLISECONDS),
          0.1
      );
    }
  }

  @Nested
  @DisplayName("Metric isolation")
  class MetricIsolation {

    @Test
    @DisplayName("Should keep execution outcomes separated")
    void shouldKeepExecutionOutcomesSeparated() {
      cleanupMetrics.recordRun(
          Trigger.SCHEDULED,
          Outcome.SUCCESS,
          2,
          Duration.ofMillis(100)
      );

      cleanupMetrics.recordRun(
          Trigger.SCHEDULED,
          Outcome.FAILURE,
          0,
          Duration.ofMillis(50)
      );

      assertEquals(
          1.0,
          counter(
              RUNS_METRIC,
              "trigger", "scheduled",
              "outcome", "success"
          ).count()
      );

      assertEquals(
          1.0,
          counter(
              RUNS_METRIC,
              "trigger", "scheduled",
              "outcome", "failure"
          ).count()
      );

      assertEquals(
          1,
          timer(
              "trigger", "scheduled",
              "outcome", "success"
          ).count()
      );

      assertEquals(
          1,
          timer(
              "trigger", "scheduled",
              "outcome", "failure"
          ).count()
      );
    }

    @Test
    @DisplayName("Should keep deleted record counters separated by trigger")
    void shouldKeepDeletedRecordCountersSeparatedByTrigger() {
      cleanupMetrics.recordRun(
          Trigger.SCHEDULED,
          Outcome.SUCCESS,
          2,
          Duration.ofMillis(100)
      );

      cleanupMetrics.recordRun(
          Trigger.STARTUP,
          Outcome.SUCCESS,
          5,
          Duration.ofMillis(150)
      );

      assertEquals(
          2.0,
          counter(
              DELETED_RECORDS_METRIC,
              "trigger", "scheduled"
          ).count()
      );

      assertEquals(
          5.0,
          counter(
              DELETED_RECORDS_METRIC,
              "trigger", "startup"
          ).count()
      );
    }
  }

  @Nested
  @DisplayName("Argument validation")
  class ArgumentValidation {

    @Test
    @DisplayName("Should reject a null trigger")
    void shouldRejectNullTrigger() {
      assertThrows(
          NullPointerException.class,
          () -> cleanupMetrics.recordRun(
              null,
              Outcome.SUCCESS,
              0,
              Duration.ZERO
          )
      );
    }

    @Test
    @DisplayName("Should reject a null outcome")
    void shouldRejectNullOutcome() {
      assertThrows(
          NullPointerException.class,
          () -> cleanupMetrics.recordRun(
              Trigger.SCHEDULED,
              null,
              0,
              Duration.ZERO
          )
      );
    }

    @Test
    @DisplayName("Should reject a null duration")
    void shouldRejectNullDuration() {
      assertThrows(
          NullPointerException.class,
          () -> cleanupMetrics.recordRun(
              Trigger.SCHEDULED,
              Outcome.SUCCESS,
              0,
              null
          )
      );
    }

    @Test
    @DisplayName("Should reject negative deleted record counts")
    void shouldRejectNegativeDeletedRecords() {
      assertThrows(
          IllegalArgumentException.class,
          () -> cleanupMetrics.recordRun(
              Trigger.SCHEDULED,
              Outcome.SUCCESS,
              -1,
              Duration.ZERO
          )
      );
    }

    @Test
    @DisplayName("Should reject negative execution durations")
    void shouldRejectNegativeDuration() {
      assertThrows(
          IllegalArgumentException.class,
          () -> cleanupMetrics.recordRun(
              Trigger.SCHEDULED,
              Outcome.SUCCESS,
              0,
              Duration.ofMillis(-1)
          )
      );
    }
  }

  private Counter counter(String metricName, String... tags) {
    Counter counter = meterRegistry.find(metricName)
        .tags(tags)
        .counter();

    assertNotNull(counter);
    return counter;
  }

  private Timer timer(String... tags) {
    Timer timer = meterRegistry.find(DURATION_METRIC)
        .tags(tags)
        .timer();

    assertNotNull(timer);
    return timer;
  }
}
