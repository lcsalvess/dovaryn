package com.lcsalvess.dovaryn.support.database;

import static org.junit.jupiter.api.Assertions.fail;

import java.util.Objects;
import org.springframework.dao.DataAccessException;

/**
 * Shared assertions for database-level append-only protections.
 */
public final class AppendOnlyDatabaseAssertions {

  private AppendOnlyDatabaseAssertions() {
    throw new UnsupportedOperationException("Utility class");
  }

  /**
   * Verifies that a database operation was rejected by the append-only
   * protection of the specified table.
   *
   * @param exception the exception thrown by the database operation
   * @param tableName the name of the protected table
   */
  public static void assertAppendOnly(
      DataAccessException exception,
      String tableName
  ) {
    Objects.requireNonNull(exception, "exception must not be null");
    Objects.requireNonNull(tableName, "tableName must not be null");

    if (tableName.isBlank()) {
      throw new IllegalArgumentException("tableName must not be blank");
    }

    String expectedMessage = tableName + " is append-only";

    Throwable cause = exception;

    while (cause != null) {
      String message = cause.getMessage();

      if (message != null && message.contains(expectedMessage)) {
        return;
      }

      cause = cause.getCause();
    }

    fail(
        "Expected append-only protection for table '%s', "
            .formatted(tableName)
            + "but the statement failed for another reason: "
            + exception.getMessage()
    );
  }
}
