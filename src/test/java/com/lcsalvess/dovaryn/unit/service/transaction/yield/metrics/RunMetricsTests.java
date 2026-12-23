package com.lcsalvess.dovaryn.unit.service.transaction.yield.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldProcessingResult;
import com.lcsalvess.dovaryn.service.transaction.yield.metrics.DailyYieldRunMetrics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Yield run metrics")
class RunMetricsTests {

  @Test
  @DisplayName("Should register all recognized processing results")
  void shouldRegisterAllRecognizedProcessingResults() {
    DailyYieldRunMetrics metrics = new DailyYieldRunMetrics();

    for (DailyYieldProcessingResult result
        : DailyYieldProcessingResult.values()) {
      assertTrue(
          metrics.registerResult(result),
          "The result should be recognized: " + result
      );
    }

    assertEquals(
        "attempted=0, applied=1, alreadyProcessed=1, "
            + "notEligible=1, noYield=1, "
            + "balanceLimitReached=1, unknown=0, "
            + "skippedAccounts=0, failed=0, retries=0",
        metrics.toString()
    );
  }

  @Test
  @DisplayName("Should register unknown result when processing result is null")
  void shouldRegisterUnknownResultWhenResultIsNull() {
    DailyYieldRunMetrics metrics = new DailyYieldRunMetrics();

    assertFalse(metrics.registerResult(null));

    assertEquals(1, metrics.getUnknown());

    assertTrue(metrics.toString().contains("unknown=1"));
  }

  @Test
  @DisplayName("Should accumulate execution counters")
  void shouldAccumulateExecutionCounters() {
    DailyYieldRunMetrics metrics = new DailyYieldRunMetrics();

    metrics.incrementAttempted();
    metrics.incrementAttempted();

    metrics.incrementSkipped();

    metrics.incrementFailed();
    metrics.incrementFailed();

    metrics.incrementRetries();
    metrics.incrementRetries();

    assertEquals(2, metrics.getAttempted());
    assertEquals(2, metrics.getFailed());

    assertEquals(
        "attempted=2, applied=0, alreadyProcessed=0, "
            + "notEligible=0, noYield=0, "
            + "balanceLimitReached=0, unknown=0, "
            + "skippedAccounts=1, failed=2, retries=2",
        metrics.toString()
    );
  }

  @Test
  @DisplayName("Should maintain independent metrics between executions")
  void shouldMaintainIndependentMetricsBetweenExecutions() {
    DailyYieldRunMetrics firstRun = new DailyYieldRunMetrics();
    DailyYieldRunMetrics secondRun = new DailyYieldRunMetrics();

    firstRun.incrementAttempted();
    firstRun.incrementFailed();

    secondRun.incrementAttempted();
    secondRun.registerResult(DailyYieldProcessingResult.APPLIED);

    assertEquals(1, firstRun.getAttempted());
    assertEquals(1, firstRun.getFailed());

    assertEquals(1, secondRun.getAttempted());
    assertEquals(
        "attempted=1, applied=1, alreadyProcessed=0, "
            + "notEligible=0, noYield=0, "
            + "balanceLimitReached=0, unknown=0, "
            + "skippedAccounts=0, failed=0, retries=0",
        secondRun.toString()
    );
  }
}
