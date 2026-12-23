package com.lcsalvess.dovaryn.integration.web.handler.business;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lcsalvess.dovaryn.exception.base.BusinessException;
import com.lcsalvess.dovaryn.exception.messages.ApiErrorMessages;
import com.lcsalvess.dovaryn.exception.user.InvalidCurrentPasswordException;
import com.lcsalvess.dovaryn.exception.user.PasswordUnchangedException;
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
import org.springframework.http.HttpStatus;

@WebMvcTest(controllers = HandlerTestSupport.TestController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import({
    MvcTestConfig.class,
    GlobalExceptionHandler.class,
    HandlerTestSupport.TestController.class
})
@DisplayName("Business exception handlers")
class BusinessHandlerMvcTests extends HandlerTestSupport {

  @Nested
  @DisplayName("Business rules")
  class BusinessRuleTests {

    @Test
    void shouldReturnStatusAndMessageDefinedByBusinessException()
        throws Exception {

      performThrowing(
          new TestBusinessException(
              "Operação de negócio inválida.",
              HttpStatus.UNPROCESSABLE_CONTENT
          )
      )
          .andExpect(status().isUnprocessableContent())
          .andExpect(jsonPath("$.status").value(422))
          .andExpect(jsonPath("$.message")
              .value("Operação de negócio inválida."));
    }
  }

  @Nested
  @DisplayName("Password change")
  class PasswordChangeTests {

    @ParameterizedTest
    @MethodSource("passwordChangeExceptions")
    void shouldReturnBadRequestWhenPasswordChangeIsRejected(
        BusinessException exception,
        String expectedMessage
    ) throws Exception {

      performThrowing(exception)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.status").value(400))
          .andExpect(jsonPath("$.message").value(expectedMessage));
    }

    @SuppressWarnings("unused")
    static Stream<Arguments> passwordChangeExceptions() {
      return Stream.of(
          Arguments.of(
              new InvalidCurrentPasswordException(
                  ApiErrorMessages.INVALID_CURRENT_PASSWORD
              ),
              ApiErrorMessages.INVALID_CURRENT_PASSWORD
          ),
          Arguments.of(
              new PasswordUnchangedException(
                  ApiErrorMessages.PASSWORD_UNCHANGED
              ),
              ApiErrorMessages.PASSWORD_UNCHANGED
          )
      );
    }
  }
}
