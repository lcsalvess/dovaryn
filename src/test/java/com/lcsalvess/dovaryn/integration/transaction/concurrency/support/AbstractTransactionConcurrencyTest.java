package com.lcsalvess.dovaryn.integration.transaction.concurrency.support;

import com.lcsalvess.dovaryn.integration.transaction.support.AbstractTransactionIntegrationTest;
import java.time.Duration;
import java.util.List;

public abstract class AbstractTransactionConcurrencyTest
    extends AbstractTransactionIntegrationTest {

  // Keep at or below the Hikari default pool size (10).
  protected static final int THREADS = 10;

  protected static final Duration CONCURRENCY_TIMEOUT =
      Duration.ofSeconds(30);

  protected long countSucceeded(List<Boolean> results) {
    return results.stream()
        .filter(Boolean::booleanValue)
        .count();
  }
}
