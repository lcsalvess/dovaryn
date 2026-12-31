package com.lcsalvess.dovaryn.service.operations.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Counts failures of the job history recording process, which never stop a job.
 */
@Component
public class JobExecutionRecordingMetrics {

  private static final String FAILURES_METRIC =
      "operations.job.execution.recording.failures";

  /**
   * Operations tracked by the job execution recording metrics.
   */
  public enum Operation {

    START,
    SUCCEED,
    FAIL,
    RECOVER,
    CLEANUP
  }

  private final Map<Operation, Counter> failures = new EnumMap<>(Operation.class);

  /**
   * Creates and registers a failure counter for each tracked operation.
   *
   * @param meterRegistry registry used to register the Micrometer counters
   */
  public JobExecutionRecordingMetrics(MeterRegistry meterRegistry) {
    for (Operation operation : Operation.values()) {
      failures.put(
          operation,
          Counter.builder(FAILURES_METRIC)
              .description("Failures while recording the job execution history")
              .tag("operation", operation.name().toLowerCase(Locale.ROOT))
              .register(meterRegistry)
      );
    }
  }

  /**
   * Increments the failure counter for the specified operation.
   *
   * @param operation operation whose recording failure should be counted
   */
  public void recordFailure(Operation operation) {
    failures.get(operation).increment();
  }
}
