package com.lcsalvess.dovaryn.integration.web.handler.infrastructure;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lcsalvess.dovaryn.exception.address.AddressProviderUnavailableException;
import com.lcsalvess.dovaryn.exception.messages.ApiErrorMessages;
import com.lcsalvess.dovaryn.integration.web.handler.support.HandlerTestSupport;
import com.lcsalvess.dovaryn.support.config.MvcTestConfig;
import com.lcsalvess.dovaryn.web.handler.GlobalExceptionHandler;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.CannotCreateTransactionException;

@WebMvcTest(controllers = HandlerTestSupport.TestController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import({
    MvcTestConfig.class,
    GlobalExceptionHandler.class,
    HandlerTestSupport.TestController.class
})
@DisplayName("Infrastructure exception handlers")
class InfrastructureHandlerMvcTests extends HandlerTestSupport {

  @Nested
  @DisplayName("Address provider")
  class AddressProviderTests {

    @Test
    void shouldReturnServiceUnavailableWhenAddressProviderIsUnavailable()
        throws Exception {

      performThrowing(
          new AddressProviderUnavailableException(
              "Sensitive provider detail"
          )
      )
          .andExpect(status().isServiceUnavailable())
          .andExpect(jsonPath("$.status").value(503))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.ADDRESS_PROVIDER_UNAVAILABLE))
          .andExpect(content().string(
              not(containsString("Sensitive provider detail"))
          ));
    }

    @Test
    void shouldLogAddressProviderFailureWithoutSensitiveDetails()
        throws Exception {

      assertSanitizedHandlerLog(
          new AddressProviderUnavailableException(
              "Sensitive provider detail"
          ),
          "Address lookup provider unavailable.",
          "AddressProviderUnavailableException",
          "none",
          "Sensitive provider detail"
      );
    }
  }

  @Nested
  @DisplayName("Database availability")
  class DatabaseAvailabilityTests {

    @ParameterizedTest
    @MethodSource("databaseUnavailableExceptions")
    void shouldReturnServiceUnavailableWhenDatabaseIsUnavailable(
        Throwable exception
    ) throws Exception {

      performThrowing(exception)
          .andExpect(status().isServiceUnavailable())
          .andExpect(jsonPath("$.status").value(503))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.DATABASE_TEMPORARILY_UNAVAILABLE))
          .andExpect(content().string(
              not(containsString("Sensitive database detail"))
          ));
    }

    @SuppressWarnings("unused")
    static Stream<Throwable> databaseUnavailableExceptions() {
      return Stream.of(
          new DataAccessResourceFailureException(
              "Sensitive database detail"
          ),
          new QueryTimeoutException("Sensitive database detail"),
          new CannotCreateTransactionException(
              "Sensitive database detail"
          )
      );
    }

    @ParameterizedTest
    @MethodSource("databaseUnavailableLogCases")
    void shouldLogDatabaseFailuresWithoutSensitiveDetails(
        Throwable exception,
        String exceptionType
    ) throws Exception {

      assertSanitizedHandlerLog(
          exception,
          "Database unavailable.",
          exceptionType,
          "none",
          "Sensitive database detail"
      );
    }

    @SuppressWarnings("unused")
    static Stream<Arguments> databaseUnavailableLogCases() {
      return Stream.of(
          Arguments.of(
              new DataAccessResourceFailureException(
                  "Sensitive database detail"
              ),
              "DataAccessResourceFailureException"
          ),
          Arguments.of(
              new QueryTimeoutException("Sensitive database detail"),
              "QueryTimeoutException"
          ),
          Arguments.of(
              new CannotCreateTransactionException(
                  "Sensitive database detail"
              ),
              "CannotCreateTransactionException"
          )
      );
    }

    @Test
    void shouldReturnServiceUnavailableWhenDatabaseLockCannotBeAcquired()
        throws Exception {

      performThrowing(
          new CannotAcquireLockException(
              "Sensitive database lock detail"
          )
      )
          .andExpect(status().isServiceUnavailable())
          .andExpect(jsonPath("$.status").value(503))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.DATABASE_TEMPORARILY_UNAVAILABLE))
          .andExpect(content().string(
              not(containsString("Sensitive database lock detail"))
          ));
    }

    @Test
    void shouldLogDatabaseLockFailureWithoutSensitiveDetails()
        throws Exception {

      assertSanitizedHandlerLog(
          new CannotAcquireLockException(
              "Sensitive database lock detail"
          ),
          "Could not acquire database lock.",
          "CannotAcquireLockException",
          "none",
          "Sensitive database lock detail"
      );
    }
  }
}
