package com.lcsalvess.dovaryn.support.concurrency;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Utility methods for executing tasks concurrently in tests.
 */
public final class ConcurrentTestSupport {

  private static final Duration SHUTDOWN_TIMEOUT = Duration.ofSeconds(5);

  private ConcurrentTestSupport() {
  }

  /**
   * Executes all tasks concurrently, releasing them only after every worker
   * is ready to start.
   *
   * <p>The timeout covers both worker readiness and task execution.
   * Results are returned in the same order as the supplied tasks.</p>
   *
   * <p>Tasks are cancelled and the executor is shut down when execution
   * fails, times out, or is interrupted.</p>
   *
   * @param tasks   tasks to execute concurrently
   * @param timeout maximum time allowed for readiness and execution
   * @param <T>     task result type
   * @return task results in submission order
   * @throws InterruptedException     if the calling thread is interrupted
   * @throws ExecutionException       if a task fails
   * @throws TimeoutException         if the timeout expires
   * @throws IllegalArgumentException if the timeout is not positive
   */
  public static <T> List<T> runConcurrently(
      List<? extends Callable<T>> tasks,
      Duration timeout
  ) throws InterruptedException, ExecutionException, TimeoutException {

    Objects.requireNonNull(tasks, "Tasks must not be null.");
    Objects.requireNonNull(timeout, "Timeout must not be null.");

    if (timeout.isNegative() || timeout.isZero()) {
      throw new IllegalArgumentException(
          "Timeout must be positive."
      );
    }

    long timeoutNanos;

    try {
      timeoutNanos = timeout.toNanos();
    } catch (ArithmeticException exception) {
      throw new IllegalArgumentException(
          "Timeout is too large.",
          exception
      );
    }

    List<? extends Callable<T>> taskSnapshot = List.copyOf(tasks);

    if (taskSnapshot.isEmpty()) {
      return List.of();
    }

    long deadline = System.nanoTime() + timeoutNanos;

    ExecutorService executor = Executors.newFixedThreadPool(
        taskSnapshot.size()
    );

    CountDownLatch ready = new CountDownLatch(taskSnapshot.size());
    CountDownLatch start = new CountDownLatch(1);

    List<Future<T>> futures = new ArrayList<>(taskSnapshot.size());

    boolean completed = false;
    Throwable failure = null;

    try {
      for (Callable<T> task : taskSnapshot) {
        futures.add(executor.submit(() -> {
          ready.countDown();
          start.await();

          return task.call();
        }));
      }

      long remainingNanos = deadline - System.nanoTime();

      if (remainingNanos <= 0
          || !ready.await(remainingNanos, TimeUnit.NANOSECONDS)) {
        throw new TimeoutException(
            "Timed out waiting for concurrent tasks to become ready."
        );
      }

      start.countDown();

      List<T> results = new ArrayList<>(futures.size());

      for (Future<T> future : futures) {
        remainingNanos = deadline - System.nanoTime();

        if (remainingNanos <= 0) {
          throw new TimeoutException(
              "Timed out while executing concurrent tasks."
          );
        }

        results.add(
            future.get(remainingNanos, TimeUnit.NANOSECONDS)
        );
      }

      completed = true;

      return Collections.unmodifiableList(results);

    } catch (InterruptedException
             | ExecutionException
             | TimeoutException
             | RuntimeException
             | Error exception) {

      failure = exception;
      throw exception;

    } finally {
      start.countDown();

      shutdown(executor, futures, completed, failure);
    }
  }

  private static void shutdown(
      ExecutorService executor,
      List<? extends Future<?>> futures,
      boolean completed,
      Throwable failure
  ) throws InterruptedException {

    if (completed) {
      executor.shutdown();
    } else {
      futures.forEach(future -> future.cancel(true));
      executor.shutdownNow();
    }

    try {
      boolean terminated = executor.awaitTermination(
          SHUTDOWN_TIMEOUT.toNanos(),
          TimeUnit.NANOSECONDS
      );

      if (!terminated) {
        executor.shutdownNow();

        IllegalStateException shutdownFailure =
            new IllegalStateException(
                "Concurrent test tasks did not terminate "
                    + "within the shutdown timeout."
            );

        if (failure != null) {
          failure.addSuppressed(shutdownFailure);
        } else {
          throw shutdownFailure;
        }
      }

    } catch (InterruptedException exception) {
      executor.shutdownNow();

      if (failure != null) {
        failure.addSuppressed(exception);
        Thread.currentThread().interrupt();
      } else {
        throw exception;
      }
    }
  }
}
