package com.lcsalvess.dovaryn.integration.web.handler.validation;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lcsalvess.dovaryn.exception.messages.ApiErrorMessages;
import com.lcsalvess.dovaryn.integration.web.handler.support.HandlerTestSupport;
import com.lcsalvess.dovaryn.support.config.MvcTestConfig;
import com.lcsalvess.dovaryn.web.handler.GlobalExceptionHandler;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import java.util.Set;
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
import org.springframework.http.MediaType;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.ServletRequestBindingException;

@WebMvcTest(controllers = HandlerTestSupport.TestController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import({
    MvcTestConfig.class,
    GlobalExceptionHandler.class,
    HandlerTestSupport.TestController.class
})
@DisplayName("Validation exception handlers")
class ValidationHandlerMvcTests extends HandlerTestSupport {

  @Nested
  @DisplayName("Request body validation")
  class RequestBodyValidationTests {

    @Test
    void shouldReturnBadRequestWhenRequestBodyIsInvalid()
        throws Exception {

      mockMvc.perform(post("/__test/validated")
              .contentType(MediaType.APPLICATION_JSON)
              .content(
                  """
                  {
                    "name": "",
                    "age": 12
                  }
                  """))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.status").value(400))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.VALIDATION_ERROR))
          .andExpect(jsonPath("$.errors").exists())
          .andExpect(jsonPath("$.errors.name").exists())
          .andExpect(jsonPath("$.errors.age").exists());
    }

    @Test
    void shouldReturnBadRequestWhenRequestBodyIsMalformed()
        throws Exception {

      mockMvc.perform(post("/__test/validated")
              .contentType(MediaType.APPLICATION_JSON)
              .content("{"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.status").value(400))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.INVALID_REQUEST_DATA));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("fieldErrorCases")
    void shouldResolveFieldErrorsDeterministically(
        String description,
        List<FieldError> fieldErrors,
        String expectedMessage
    ) throws Exception {

      BindingResult bindingResult = ValidationFixtures.bindingResult();
      fieldErrors.forEach(bindingResult::addError);

      performInvalidArgument(bindingResult)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.status").value(400))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.VALIDATION_ERROR))
          .andExpect(jsonPath("$.errors.name").value(expectedMessage));
    }

    static Stream<Arguments> fieldErrorCases() {
      return Stream.of(
          Arguments.of(
              "required error first: later errors are ignored",
              List.of(
                  ValidationFixtures.nameError(
                      "NotBlank",
                      "must not be blank"
                  ),
                  ValidationFixtures.nameError(
                      "Pattern",
                      "must match the pattern"
                  )
              ),
              "must not be blank"
          ),
          Arguments.of(
              "required error last: it replaces earlier errors",
              List.of(
                  ValidationFixtures.nameError(
                      "Pattern",
                      "must match the pattern"
                  ),
                  ValidationFixtures.nameError(
                      "NotBlank",
                      "must not be blank"
                  )
              ),
              "must not be blank"
          ),
          Arguments.of(
              "non-required errors are joined",
              List.of(
                  ValidationFixtures.nameError(
                      "Pattern",
                      "must match the pattern"
                  ),
                  ValidationFixtures.nameError(
                      "Size",
                      "size must be at most 5"
                  )
              ),
              "must match the pattern; size must be at most 5"
          ),
          Arguments.of(
              "missing default message uses the fallback",
              List.of(
                  ValidationFixtures.nameError("Pattern", null)
              ),
              "Valor inválido."
          )
      );
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("globalErrorCases")
    void shouldReportGlobalErrorsUnderTheObjectName(
        String description,
        String defaultMessage,
        String expectedMessage
    ) throws Exception {

      BindingResult bindingResult = ValidationFixtures.bindingResult();
      bindingResult.reject("PasswordsMatch", defaultMessage);

      performInvalidArgument(bindingResult)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.status").value(400))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.VALIDATION_ERROR))
          .andExpect(jsonPath("$.errors.testRequest")
              .value(expectedMessage));
    }

    static Stream<Arguments> globalErrorCases() {
      return Stream.of(
          Arguments.of(
              "with default message",
              "Passwords do not match",
              "Passwords do not match"
          ),
          Arguments.of(
              "without default message",
              null,
              "Objeto inválido."
          )
      );
    }
  }

  @Nested
  @DisplayName("Constraint violations")
  class ConstraintViolationTests {

    @Test
    void shouldReturnBadRequestWhenNestedConstraintsAreViolated()
        throws Exception {

      Set<ConstraintViolation<?>> violations =
          ValidationFixtures.violationsFor(
              new ValidationFixtures.TestOuter(
                  new ValidationFixtures.TestInner(""),
                  null
              )
          );

      ConstraintViolationException exception =
          new ConstraintViolationException(
              "Validation failed",
              violations
          );

      performThrowing(exception)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.status").value(400))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.VALIDATION_ERROR))
          .andExpect(jsonPath("$.errors").exists())
          .andExpect(jsonPath("$.errors.value").exists())
          .andExpect(jsonPath("$.errors.code").exists());
    }
  }

  @Nested
  @DisplayName("Request parameters and routing")
  class RequestParameterAndRoutingTests {

    @Test
    void shouldReturnBadRequestWhenRequiredParameterIsMissing()
        throws Exception {

      mockMvc.perform(get("/__test/required-parameter"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.status").value(400))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.MISSING_REQUIRED_PARAMETER));
    }

    @Test
    void shouldReturnBadRequestWhenRequiredHeaderIsMissing()
        throws Exception {

      mockMvc.perform(get("/__test/required-header"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.status").value(400))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.MISSING_REQUIRED_PARAMETER));
    }

    @Test
    void shouldReturnInvalidParameterMessageForOtherBindingExceptions()
        throws Exception {

      performThrowing(
          new ServletRequestBindingException("Binding failed")
      )
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.status").value(400))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.INVALID_REQUEST_PARAMETER));
    }

    @Test
    void shouldReturnBadRequestWhenParameterHasInvalidType()
        throws Exception {

      mockMvc.perform(get("/__test/type-mismatch")
              .param("id", "not-a-number"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.status").value(400))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.INVALID_REQUEST_PARAMETER));
    }

    @Test
    void shouldReturnNotFoundWhenResourceDoesNotExist()
        throws Exception {

      mockMvc.perform(get("/__test/does-not-exist"))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.status").value(404))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.RESOURCE_NOT_FOUND));
    }

    @Test
    void shouldReturnMethodNotAllowedWhenHttpMethodIsUnsupported()
        throws Exception {

      mockMvc.perform(get("/__test/post-only"))
          .andExpect(status().isMethodNotAllowed())
          .andExpect(jsonPath("$.status").value(405))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.METHOD_NOT_ALLOWED));
    }

    @Test
    void shouldReturnUnsupportedMediaTypeWhenContentTypeIsUnsupported()
        throws Exception {

      mockMvc.perform(post("/__test/validated")
              .contentType(MediaType.TEXT_PLAIN)
              .content("invalid content type"))
          .andExpect(status().isUnsupportedMediaType())
          .andExpect(jsonPath("$.status").value(415))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.UNSUPPORTED_MEDIA_TYPE));
    }
  }
}
