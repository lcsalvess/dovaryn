package com.lcsalvess.dovaryn.integration.web.handler.security;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lcsalvess.dovaryn.exception.messages.ApiErrorMessages;
import com.lcsalvess.dovaryn.exception.security.RateLimitExceededException;
import com.lcsalvess.dovaryn.exception.security.RateLimitOperation;
import com.lcsalvess.dovaryn.exception.security.RateLimitScope;
import com.lcsalvess.dovaryn.integration.web.handler.support.HandlerTestSupport;
import com.lcsalvess.dovaryn.support.config.MvcTestConfig;
import com.lcsalvess.dovaryn.web.handler.GlobalExceptionHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.transaction.CannotCreateTransactionException;

@WebMvcTest(controllers = HandlerTestSupport.TestController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import({
    MvcTestConfig.class,
    GlobalExceptionHandler.class,
    HandlerTestSupport.TestController.class
})
@DisplayName("Security exception handlers")
class SecurityHandlerMvcTests extends HandlerTestSupport {

  @Nested
  @DisplayName("Authentication")
  class AuthenticationTests {

    @Test
    void shouldReturnUnauthorizedWhenCredentialsAreInvalid()
        throws Exception {

      performThrowing(new BadCredentialsException("Sensitive detail"))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.status").value(401))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.INVALID_CREDENTIALS))
          .andExpect(content().string(
              not(containsString("Sensitive detail"))
          ));
    }

    @Test
    void shouldReturnUnauthorizedWhenAuthenticationFails()
        throws Exception {

      performThrowing(
          new InsufficientAuthenticationException("Internal auth detail")
      )
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.status").value(401))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.AUTHENTICATION_FAILED))
          .andExpect(content().string(
              not(containsString("Internal auth detail"))
          ));
    }

    @Test
    void shouldReturnServiceUnavailableWhenAuthenticationFailsBecauseOfDatabase()
        throws Exception {

      performThrowing(
          new InternalAuthenticationServiceException(
              "Sensitive connection detail",
              new DataAccessResourceFailureException(
                  "Sensitive connection detail"
              )
          )
      )
          .andExpect(status().isServiceUnavailable())
          .andExpect(jsonPath("$.status").value(503))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.DATABASE_TEMPORARILY_UNAVAILABLE))
          .andExpect(content().string(
              not(containsString("Sensitive connection detail"))
          ));
    }

    @Test
    void shouldReturnServiceUnavailableWhenAuthenticationFailsBecauseOfTransaction()
        throws Exception {

      performThrowing(
          new AuthenticationServiceException(
              "Sensitive transaction detail",
              new CannotCreateTransactionException(
                  "Sensitive transaction detail"
              )
          )
      )
          .andExpect(status().isServiceUnavailable())
          .andExpect(jsonPath("$.status").value(503))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.DATABASE_TEMPORARILY_UNAVAILABLE))
          .andExpect(content().string(
              not(containsString("Sensitive transaction detail"))
          ));
    }

    @Test
    void shouldReturnInternalServerErrorWhenAuthenticationFailsForUnknownReason()
        throws Exception {

      performThrowing(
          new AuthenticationServiceException("Internal auth detail")
      )
          .andExpect(status().isInternalServerError())
          .andExpect(jsonPath("$.status").value(500))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.INTERNAL_SERVER_ERROR))
          .andExpect(content().string(
              not(containsString("Internal auth detail"))
          ));
    }

    @Test
    void shouldLogAuthenticationDatabaseFailureWithoutSensitiveDetails()
        throws Exception {

      assertSanitizedHandlerLog(
          new InternalAuthenticationServiceException(
              "Sensitive connection detail",
              new DataAccessResourceFailureException(
                  "Sensitive connection detail"
              )
          ),
          "Authentication unavailable: database failure.",
          "InternalAuthenticationServiceException",
          "DataAccessResourceFailureException",
          "Sensitive connection detail"
      );
    }

    @Test
    void shouldLogUnknownAuthenticationFailureWithoutSensitiveDetails()
        throws Exception {

      assertSanitizedHandlerLog(
          new AuthenticationServiceException(
              "Sensitive authentication detail"
          ),
          "Authentication failed due to an internal error.",
          "AuthenticationServiceException",
          "none",
          "Sensitive authentication detail"
      );
    }
  }

  @Nested
  @DisplayName("Rate limiting")
  class RateLimitTests {

    @ParameterizedTest
    @EnumSource(
        value = RateLimitScope.class,
        mode = EnumSource.Mode.EXCLUDE,
        names = "USER_ID"
    )
    void shouldReturnTooManyRequestsWithRetryAfterWhenLoginRateLimitIsExceeded(
        RateLimitScope scope
    ) throws Exception {

      performThrowing(
          new RateLimitExceededException(
              42L,
              RateLimitOperation.LOGIN,
              scope
          )
      )
          .andExpect(status().isTooManyRequests())
          .andExpect(header().string(HttpHeaders.RETRY_AFTER, "42"))
          .andExpect(jsonPath("$.status").value(429))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.LOGIN_RATE_LIMIT_EXCEEDED))
          .andExpect(content().string(
              not(containsString(scope.name()))
          ));
    }

    @Test
    void shouldReturnPasswordChangeMessageWhenPasswordChangeRateLimitIsExceeded()
        throws Exception {

      performThrowing(
          new RateLimitExceededException(
              42L,
              RateLimitOperation.PASSWORD_CHANGE,
              RateLimitScope.USER_ID
          )
      )
          .andExpect(status().isTooManyRequests())
          .andExpect(header().string(HttpHeaders.RETRY_AFTER, "42"))
          .andExpect(jsonPath("$.status").value(429))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.PASSWORD_CHANGE_RATE_LIMIT_EXCEEDED))
          .andExpect(content().string(
              not(containsString(RateLimitOperation.PASSWORD_CHANGE.name()))
          ));
    }

    @Test
    void shouldReturnAtLeastOneSecondInRetryAfterWhenWaitIsNotPositive()
        throws Exception {

      performThrowing(
          new RateLimitExceededException(
              0L,
              RateLimitOperation.LOGIN,
              RateLimitScope.CLIENT_IP
          )
      )
          .andExpect(status().isTooManyRequests())
          .andExpect(header().string(HttpHeaders.RETRY_AFTER, "1"));
    }
  }

  @Nested
  @DisplayName("Authorization")
  class AuthorizationTests {

    @Test
    void shouldReturnForbiddenWhenAccessIsDenied()
        throws Exception {

      performThrowing(
          new AccessDeniedException("Sensitive authorization detail")
      )
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.status").value(403))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.ACCESS_DENIED_RESOURCE))
          .andExpect(content().string(
              not(containsString("Sensitive authorization detail"))
          ));
    }
  }
}
