package com.lcsalvess.dovaryn.unit.service.transaction.yield.processing.support;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.lcsalvess.dovaryn.context.correlation.CorrelationIdContext;
import com.lcsalvess.dovaryn.entity.account.AccountStatus;
import com.lcsalvess.dovaryn.entity.account.SavingsAccount;
import com.lcsalvess.dovaryn.repository.AccountRepository;
import com.lcsalvess.dovaryn.service.audit.recording.AuditTrailRecorder;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldProcessingResult;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldRunStatus;
import com.lcsalvess.dovaryn.service.transaction.yield.DailyYieldService;
import com.lcsalvess.dovaryn.service.transaction.yield.metrics.YieldProcessingMetrics;
import com.lcsalvess.dovaryn.service.transaction.yield.processing.DailyYieldAccountProcessor;
import com.lcsalvess.dovaryn.service.transaction.yield.processing.DailyYieldRunFinalizer;
import com.lcsalvess.dovaryn.service.transaction.yield.processing.DailyYieldScheduler;
import com.lcsalvess.dovaryn.support.factory.account.AccountTestFactory;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

/**
 * Provides shared fixtures and utilities for daily yield processing tests.
 *
 * <p>Centralizes mock initialization, processor and scheduler construction,
 * metrics registry lifecycle, logging capture, and common test fixtures.
 */
@ExtendWith(MockitoExtension.class)
public abstract class YieldSchedulerTestSupport {

  protected static final ZoneId ZONE =
      ZoneId.of("America/Sao_Paulo");

  protected static final LocalDateTime NOW =
      LocalDateTime.of(2026, 1, 15, 0, 5);

  protected static final LocalDate TODAY =
      NOW.toLocalDate();

  protected static final Clock CLOCK =
      Clock.fixed(NOW.atZone(ZONE).toInstant(), ZONE);

  protected static final String SENSITIVE_ACCOUNT_NUMBER =
      "99999999999999999999";

  protected static final String SENSITIVE_ACCOUNT_DIGIT = "8";

  protected static final String SENSITIVE_EXCEPTION_MESSAGE =
      "Sensitive SQL value: 888888";

  @Mock
  protected AccountRepository accountRepository;

  @Mock
  protected AuditTrailRecorder auditTrailRecorder;

  @Mock
  protected DailyYieldService dailyYieldService;

  protected SimpleMeterRegistry meterRegistry;

  protected YieldProcessingMetrics yieldProcessingMetrics;

  protected DailyYieldAccountProcessor accountProcessor;
  protected DailyYieldRunFinalizer runFinalizer;
  protected DailyYieldScheduler scheduler;

  protected Logger schedulerLogger;
  protected Logger accountProcessorLogger;
  protected Logger finalizerLogger;

  protected ListAppender<ILoggingEvent> logAppender;

  @BeforeEach
  protected void setUpSchedulerTestSupport() {
    meterRegistry = new SimpleMeterRegistry();

    yieldProcessingMetrics =
        new YieldProcessingMetrics(meterRegistry);

    accountProcessor = new DailyYieldAccountProcessor(
        dailyYieldService,
        yieldProcessingMetrics
    );

    runFinalizer = finalizerWith(yieldProcessingMetrics);

    scheduler = new DailyYieldScheduler(
        accountRepository,
        accountProcessor,
        runFinalizer,
        CLOCK
    );

    schedulerLogger =
        (Logger) LoggerFactory.getLogger(DailyYieldScheduler.class);

    accountProcessorLogger =
        (Logger) LoggerFactory.getLogger(DailyYieldAccountProcessor.class);

    finalizerLogger =
        (Logger) LoggerFactory.getLogger(DailyYieldRunFinalizer.class);

    logAppender = new ListAppender<>();
    logAppender.start();

    schedulerLogger.addAppender(logAppender);
    accountProcessorLogger.addAppender(logAppender);
    finalizerLogger.addAppender(logAppender);
  }

  @AfterEach
  protected void tearDownSchedulerTestSupport() {
    schedulerLogger.detachAppender(logAppender);
    accountProcessorLogger.detachAppender(logAppender);
    finalizerLogger.detachAppender(logAppender);

    logAppender.stop();

    meterRegistry.close();
    CorrelationIdContext.clear();
  }

  /**
   * Creates a finalizer using the supplied metrics publisher.
   */
  protected DailyYieldRunFinalizer finalizerWith(
      YieldProcessingMetrics metrics
  ) {
    return new DailyYieldRunFinalizer(
        auditTrailRecorder,
        metrics,
        CLOCK
    );
  }

  /**
   * Returns the captured log events for the specified level.
   */
  protected List<ILoggingEvent> eventsAt(Level level) {
    return logAppender.list.stream()
        .filter(event -> event.getLevel().equals(level))
        .toList();
  }

  /**
   * Verifies that a log event does not expose sensitive values or stack traces.
   */
  protected void assertSanitizedLog(
      ILoggingEvent event,
      String... sensitiveValues
  ) {
    String message = event.getFormattedMessage();

    assertNull(
        event.getThrowableProxy(),
        "The log must not contain an exception stack trace."
    );

    for (String sensitiveValue : sensitiveValues) {
      assertFalse(
          message.contains(sensitiveValue),
          "The log must not expose sensitive value: " + sensitiveValue
      );
    }
  }

  /**
   * Configures the first account batch.
   */
  protected void givenFirstBatch(SavingsAccount... accounts) {
    doReturn(List.of(accounts))
        .when(accountRepository)
        .findNextSavingsAccountsByStatus(
            eq(AccountStatus.ACTIVE),
            eq(0L),
            any(Pageable.class)
        );
  }

  /**
   * Configures the account repository to return a batch followed by an empty batch.
   */
  protected void givenAccounts(SavingsAccount... accounts) {
    givenFirstBatch(accounts);

    if (accounts.length == 0) {
      return;
    }

    long lastId = accounts[accounts.length - 1].getId();

    doReturn(List.of())
        .when(accountRepository)
        .findNextSavingsAccountsByStatus(
            eq(AccountStatus.ACTIVE),
            eq(lastId),
            any(Pageable.class)
        );
  }

  /**
   * Configures the account repository to fail when retrieving the next batch.
   */
  protected void givenBatchLookupFailure(SavingsAccount... accounts) {
    if (accounts.length == 0) {
      throw new IllegalArgumentException(
          "At least one account is required."
      );
    }

    givenFirstBatch(accounts);

    long lastId = accounts[accounts.length - 1].getId();

    doThrow(new IllegalStateException("Simulated batch lookup failure"))
        .when(accountRepository)
        .findNextSavingsAccountsByStatus(
            eq(AccountStatus.ACTIVE),
            eq(lastId),
            any(Pageable.class)
        );
  }

  /**
   * Configures the expected result for a daily yield processing operation.
   */
  protected void givenYieldResult(
      SavingsAccount account,
      LocalDate referenceDate,
      DailyYieldProcessingResult result
  ) {
    doReturn(result)
        .when(dailyYieldService)
        .processDailyYieldForDate(
            account.getAccountNumber(),
            account.getDigit(),
            referenceDate
        );
  }

  /**
   * Verifies that the account was processed for the current reference date.
   */
  protected void verifyTodayYieldCall(SavingsAccount account) {
    verify(dailyYieldService)
        .processDailyYieldForDate(
            account.getAccountNumber(),
            account.getDigit(),
            TODAY
        );
  }

  /**
   * Verifies the expected account batch pagination lookups.
   */
  protected void verifyBatchLookups(long... afterIds) {
    verify(accountRepository)
        .findNextSavingsAccountsByStatus(
            AccountStatus.ACTIVE,
            0L,
            PageRequest.of(0, 100)
        );

    for (long afterId : afterIds) {
      verify(accountRepository)
          .findNextSavingsAccountsByStatus(
              AccountStatus.ACTIVE,
              afterId,
              PageRequest.of(0, 100)
          );
    }
  }

  /**
   * Returns the value of a counter identified by its name and tag.
   */
  protected double metricCounter(
      String name,
      String tagKey,
      String tagValue
  ) {
    return meterRegistry.get(name)
        .tag(tagKey, tagValue)
        .counter()
        .count();
  }

  /**
   * Returns the value of a counter without tags.
   */
  protected double simpleMetricCounter(String name) {
    return meterRegistry.get(name)
        .counter()
        .count();
  }

  /**
   * Returns the execution timer count for the specified outcome.
   */
  protected long metricTimerCount(DailyYieldRunStatus status) {
    String outcome = status.name().toLowerCase(Locale.ROOT);

    return meterRegistry.get("yield.processing.duration")
        .tag("outcome", outcome)
        .timer()
        .count();
  }

  /**
   * Returns the timestamp of the most recent successful execution.
   */
  protected double lastSuccessfulRunTimestamp() {
    return meterRegistry
        .get("yield.processing.last.successful.run.timestamp")
        .gauge()
        .value();
  }

  /**
   * Creates a savings account fixture with a predefined identifier.
   */
  protected static SavingsAccount savingsAccount(
      Long id,
      String accountNumber,
      String digit
  ) {
    return AccountTestFactory.savingsAccount(
        null,
        accountNumber,
        digit,
        TODAY.minusDays(1),
        id
    );
  }
}
