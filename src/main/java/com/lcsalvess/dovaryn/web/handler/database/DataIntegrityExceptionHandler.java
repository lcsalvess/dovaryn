package com.lcsalvess.dovaryn.web.handler.database;

import static java.util.Map.entry;

import com.lcsalvess.dovaryn.dto.response.exception.ApiErrorResponse;
import com.lcsalvess.dovaryn.exception.database.DatabaseConstraint;
import com.lcsalvess.dovaryn.exception.messages.ApiErrorMessages;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Map;
import org.hibernate.JDBCException;
import org.hibernate.exception.ConstraintViolationException;
import org.postgresql.util.PSQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

/**
 * Handles database integrity violations and translates known constraints
 * into standardized business error responses.
 *
 * <p>Unknown integrity violations are treated as internal database errors.
 * Sensitive database details are never exposed in API responses or logs.
 */
@Component
public class DataIntegrityExceptionHandler {

  private static final Logger log =
      LoggerFactory.getLogger(DataIntegrityExceptionHandler.class);

  private static final Map<DatabaseConstraint, String> CONSTRAINT_ERROR_MESSAGES =
      Map.ofEntries(
          entry(
              DatabaseConstraint.CLIENT_EMAIL_UNIQUE,
              ApiErrorMessages.CLIENT_EMAIL_ALREADY_EXISTS
          ),
          entry(
              DatabaseConstraint.CLIENT_CPF_UNIQUE,
              ApiErrorMessages.CLIENT_CPF_ALREADY_EXISTS
          ),
          entry(
              DatabaseConstraint.ACCOUNT_CLIENT_TYPE_ACTIVE_UNIQUE,
              ApiErrorMessages.ACTIVE_ACCOUNT_ALREADY_EXISTS
          ),
          entry(
              DatabaseConstraint.ACCOUNT_BALANCE_MAX,
              ApiErrorMessages.BALANCE_LIMIT_EXCEEDED
          ),
          entry(
              DatabaseConstraint.USER_USERNAME_UNIQUE,
              ApiErrorMessages.USERNAME_ALREADY_EXISTS
          ),
          entry(
              DatabaseConstraint.USER_EMAIL_UNIQUE,
              ApiErrorMessages.USER_EMAIL_ALREADY_EXISTS
          ),
          entry(
              DatabaseConstraint.SYSTEM_MIGRATION_USER_INACTIVE,
              ApiErrorMessages.SYSTEM_USER_CANNOT_BE_REACTIVATED
          ),
          entry(
              DatabaseConstraint.USER_USERNAME_RESERVED,
              ApiErrorMessages.RESERVED_USERNAME
          ),
          entry(
              DatabaseConstraint.SYSTEM_MIGRATION_IDENTITY,
              ApiErrorMessages.RESERVED_USERNAME
          ),
          entry(
              DatabaseConstraint.SYSTEM_MIGRATION_EMAIL_RESERVED,
              ApiErrorMessages.USER_EMAIL_ALREADY_EXISTS
          )
      );

  private final Clock clock;

  public DataIntegrityExceptionHandler(Clock clock) {
    this.clock = clock;
  }

  /**
   * Handles database integrity violations and translates known constraints
   * into business errors.
   *
   * <p>Returns HTTP 409 for recognized constraint violations and HTTP 500
   * for unexpected integrity failures.
   *
   * @param exception the database integrity violation
   * @return the standardized error response
   */
  public ResponseEntity<ApiErrorResponse> handleDataIntegrityViolation(
      DataIntegrityViolationException exception) {

    for (Map.Entry<DatabaseConstraint, String> entry
        : CONSTRAINT_ERROR_MESSAGES.entrySet()) {

      if (entry.getKey().isViolatedBy(exception)) {
        return ResponseEntity
            .status(HttpStatus.CONFLICT)
            .body(ApiErrorResponse.of(
                clock,
                HttpStatus.CONFLICT.value(),
                entry.getValue()
            ));
      }
    }

    // Do not log the exception: PostgreSQL's Detail field contains row values
    // (balances, CPF, and password hashes). Log only the SQLState and constraint name.
    log.warn(
        "Data integrity violation: sqlState={}, constraint={}",
        sqlStateOf(exception),
        constraintNameOf(exception)
    );

    return ResponseEntity
        .status(HttpStatus.INTERNAL_SERVER_ERROR)
        .body(ApiErrorResponse.of(
            clock,
            HttpStatus.INTERNAL_SERVER_ERROR.value(),
            ApiErrorMessages.DATABASE_INTEGRITY_ERROR
        ));
  }

  private static String sqlStateOf(Throwable throwable) {
    for (Throwable cause = throwable;
         cause != null;
         cause = cause.getCause()) {

      if (cause instanceof JDBCException jdbcException) {
        SQLException sqlException = jdbcException.getSQLException();

        if (sqlException != null
            && sqlException.getSQLState() != null) {
          return sqlException.getSQLState();
        }
      }

      if (cause instanceof SQLException sqlException
          && sqlException.getSQLState() != null) {
        return sqlException.getSQLState();
      }
    }

    return "unknown";
  }

  private static String constraintNameOf(Throwable throwable) {
    for (Throwable cause = throwable;
         cause != null;
         cause = cause.getCause()) {

      if (cause instanceof ConstraintViolationException violation
          && violation.getConstraintName() != null) {
        return violation.getConstraintName();
      }

      if (cause instanceof PSQLException postgresException) {
        var serverError = postgresException.getServerErrorMessage();

        if (serverError != null
            && serverError.getConstraint() != null) {
          return serverError.getConstraint();
        }
      }
    }

    return "unknown";
  }
}
