package com.lcsalvess.dovaryn.support.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.slf4j.LoggerFactory;

/**
 * Captures the log events of one or more loggers during each test.
 *
 * <p>Register it with {@code @RegisterExtension}. The appender is attached before each test
 * and detached afterwards, and any overridden logger level is restored.
 */
public final class LogCaptureExtension implements BeforeEachCallback, AfterEachCallback {

  private final List<String> loggerNames;
  private final Level level;
  private final List<Logger> loggers = new ArrayList<>();
  private final List<Level> previousLevels = new ArrayList<>();

  private ListAppender<ILoggingEvent> appender;

  private LogCaptureExtension(Level level, List<String> loggerNames) {
    this.level = level;
    this.loggerNames = loggerNames;
  }

  public static LogCaptureExtension forClasses(Class<?>... sources) {
    return new LogCaptureExtension(
        null,
        Arrays.stream(sources).map(Class::getName).toList()
    );
  }

  /** Captures loggers by name, such as a whole package. */
  public static LogCaptureExtension forNames(String... loggerNames) {
    return new LogCaptureExtension(null, List.of(loggerNames));
  }

  /** Returns a copy that also overrides the level of the captured loggers. */
  public LogCaptureExtension withLevel(Level newLevel) {
    return new LogCaptureExtension(newLevel, loggerNames);
  }

  @Override
  public void beforeEach(@NonNull ExtensionContext context) {
    appender = new ListAppender<>();
    appender.setContext((LoggerContext) LoggerFactory.getILoggerFactory());
    appender.start();

    for (String loggerName : loggerNames) {
      Logger logger = (Logger) LoggerFactory.getLogger(loggerName);
      loggers.add(logger);
      previousLevels.add(logger.getLevel());

      if (level != null) {
        logger.setLevel(level);
      }

      logger.addAppender(appender);
    }
  }

  @Override
  public void afterEach(@NonNull ExtensionContext context) {
    for (int index = 0; index < loggers.size(); index++) {
      Logger logger = loggers.get(index);
      logger.detachAppender(appender);
      logger.setLevel(previousLevels.get(index));
    }

    loggers.clear();
    previousLevels.clear();
    appender.stop();
  }

  public List<ILoggingEvent> events() {
    return List.copyOf(appender.list);
  }

  public List<ILoggingEvent> events(Level eventLevel) {
    return appender.list.stream()
        .filter(event -> event.getLevel().equals(eventLevel))
        .toList();
  }
}
