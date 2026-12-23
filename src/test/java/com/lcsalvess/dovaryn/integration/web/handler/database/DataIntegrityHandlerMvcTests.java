package com.lcsalvess.dovaryn.integration.web.handler.database;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.spi.ILoggingEvent;
import com.lcsalvess.dovaryn.exception.database.DatabaseConstraint;
import com.lcsalvess.dovaryn.exception.messages.ApiErrorMessages;
import com.lcsalvess.dovaryn.integration.web.handler.support.HandlerTestSupport;
import com.lcsalvess.dovaryn.support.config.MvcTestConfig;
import com.lcsalvess.dovaryn.web.handler.GlobalExceptionHandler;
import java.sql.SQLException;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

@WebMvcTest(controllers = HandlerTestSupport.TestController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import({
    MvcTestConfig.class,
    GlobalExceptionHandler.class,
    HandlerTestSupport.TestController.class
})
@DisplayName("Data integrity exception handler")
class DataIntegrityHandlerMvcTests extends HandlerTestSupport {

  @Nested
  @DisplayName("Known constraints")
  class KnownConstraintsTests {

    @ParameterizedTest
    @MethodSource("knownConstraintCases")
    void shouldReturnConflictWhenKnownConstraintIsViolated(
        DatabaseConstraint constraint,
        String expectedMessage
    ) throws Exception {

      var cause = new org.hibernate.exception.ConstraintViolationException(
          "Duplicate key",
          null,
          constraint.getConstraintName()
      );

      DataIntegrityViolationException exception =
          new DataIntegrityViolationException(
              "Database detail",
              cause
          );

      performThrowing(exception)
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.status").value(409))
          .andExpect(jsonPath("$.message").value(expectedMessage));
    }

    static Stream<Arguments> knownConstraintCases() {
      return Stream.of(
          Arguments.of(
              DatabaseConstraint.CLIENT_EMAIL_UNIQUE,
              ApiErrorMessages.CLIENT_EMAIL_ALREADY_EXISTS
          ),
          Arguments.of(
              DatabaseConstraint.CLIENT_CPF_UNIQUE,
              ApiErrorMessages.CLIENT_CPF_ALREADY_EXISTS
          ),
          Arguments.of(
              DatabaseConstraint.USER_USERNAME_UNIQUE,
              ApiErrorMessages.USERNAME_ALREADY_EXISTS
          ),
          Arguments.of(
              DatabaseConstraint.USER_EMAIL_UNIQUE,
              ApiErrorMessages.USER_EMAIL_ALREADY_EXISTS
          ),
          Arguments.of(
              DatabaseConstraint.SYSTEM_MIGRATION_USER_INACTIVE,
              ApiErrorMessages.SYSTEM_USER_CANNOT_BE_REACTIVATED
          ),
          Arguments.of(
              DatabaseConstraint.USER_USERNAME_RESERVED,
              ApiErrorMessages.RESERVED_USERNAME
          ),
          Arguments.of(
              DatabaseConstraint.SYSTEM_MIGRATION_IDENTITY,
              ApiErrorMessages.RESERVED_USERNAME
          ),
          Arguments.of(
              DatabaseConstraint.SYSTEM_MIGRATION_EMAIL_RESERVED,
              ApiErrorMessages.USER_EMAIL_ALREADY_EXISTS
          ),
          Arguments.of(
              DatabaseConstraint.ACCOUNT_CLIENT_TYPE_ACTIVE_UNIQUE,
              ApiErrorMessages.ACTIVE_ACCOUNT_ALREADY_EXISTS
          ),
          Arguments.of(
              DatabaseConstraint.ACCOUNT_BALANCE_MAX,
              ApiErrorMessages.BALANCE_LIMIT_EXCEEDED
          )
      );
    }
  }

  @Nested
  @DisplayName("Unknown constraints")
  class UnknownConstraintTests {

    @Test
    void shouldReturnInternalServerErrorWhenConstraintIsUnknown()
        throws Exception {

      var cause = new org.hibernate.exception.ConstraintViolationException(
          "Unknown constraint",
          null,
          "uk_unknown_constraint"
      );

      performThrowing(
          new DataIntegrityViolationException(
              "Sensitive database detail",
              cause
          )
      )
          .andExpect(status().isInternalServerError())
          .andExpect(jsonPath("$.status").value(500))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.DATABASE_INTEGRITY_ERROR))
          .andExpect(content().string(
              not(containsString("Sensitive database detail"))
          ));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("unknownConstraintLogCases")
    void shouldLogOnlySqlStateAndConstraintWhenConstraintIsUnknown(
        String description,
        Throwable cause,
        String expectedLogMessage
    ) throws Exception {

      List<ILoggingEvent> events = captureHandlerLogs(() ->
          performThrowing(
              new DataIntegrityViolationException(
                  "Sensitive database detail",
                  cause
              )
          )
              .andExpect(status().isInternalServerError())
              .andExpect(jsonPath("$.message")
                  .value(ApiErrorMessages.DATABASE_INTEGRITY_ERROR))
              .andExpect(content().string(
                  not(containsString("Sensitive database detail"))
              ))
      );

      ILoggingEvent event = events.stream()
          .filter(loggingEvent -> loggingEvent.getFormattedMessage()
              .startsWith("Data integrity violation"))
          .findFirst()
          .orElseThrow(() -> new AssertionError(
              "Expected a data integrity warning to be logged."
          ));

      assertEquals(expectedLogMessage, event.getFormattedMessage());

      // The exception itself is never logged because its detail contains row values.
      assertNull(event.getThrowableProxy());
    }

    static Stream<Arguments> unknownConstraintLogCases() {
      return Stream.of(
          Arguments.of(
              "Hibernate violation with SQLState and constraint",
              new org.hibernate.exception.ConstraintViolationException(
                  "Unknown constraint",
                  new SQLException("reason", "23505"),
                  "uk_unknown_constraint"
              ),
              "Data integrity violation: sqlState=23505, "
                  + "constraint=uk_unknown_constraint"
          ),
          Arguments.of(
              "Hibernate violation whose SQLException has no SQLState",
              new org.hibernate.exception.ConstraintViolationException(
                  "Unknown constraint",
                  new SQLException("reason"),
                  "uk_unknown_constraint"
              ),
              "Data integrity violation: sqlState=unknown, "
                  + "constraint=uk_unknown_constraint"
          ),
          Arguments.of(
              "Hibernate violation without name wrapping a PostgreSQL error",
              new org.hibernate.exception.ConstraintViolationException(
                  "Unknown constraint",
                  DatabaseFixtures.postgresViolation("uk_from_postgres"),
                  null
              ),
              "Data integrity violation: sqlState=23505, "
                  + "constraint=uk_from_postgres"
          ),
          Arguments.of(
              "PostgreSQL error with constraint",
              DatabaseFixtures.postgresViolation("uk_from_postgres"),
              "Data integrity violation: sqlState=23505, "
                  + "constraint=uk_from_postgres"
          ),
          Arguments.of(
              "PostgreSQL error without constraint field",
              DatabaseFixtures.postgresViolation(null),
              "Data integrity violation: sqlState=23505, "
                  + "constraint=unknown"
          ),
          Arguments.of(
              "PostgreSQL error without server error message",
              new PSQLException(
                  "No server message",
                  PSQLState.UNEXPECTED_ERROR
              ),
              "Data integrity violation: sqlState="
                  + PSQLState.UNEXPECTED_ERROR.getState()
                  + ", constraint=unknown"
          ),
          Arguments.of(
              "Plain SQLException without SQLState",
              new SQLException("no state"),
              "Data integrity violation: sqlState=unknown, "
                  + "constraint=unknown"
          )
      );
    }
  }
}
