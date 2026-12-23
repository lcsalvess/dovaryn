package com.lcsalvess.dovaryn.integration.web.handler.unexpected;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lcsalvess.dovaryn.exception.messages.ApiErrorMessages;
import com.lcsalvess.dovaryn.integration.web.handler.support.HandlerTestSupport;
import com.lcsalvess.dovaryn.support.config.MvcTestConfig;
import com.lcsalvess.dovaryn.web.handler.GlobalExceptionHandler;
import java.sql.SQLException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;

@WebMvcTest(controllers = HandlerTestSupport.TestController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import({
    MvcTestConfig.class,
    GlobalExceptionHandler.class,
    HandlerTestSupport.TestController.class
})
@DisplayName("Unexpected exception handler")
class UnexpectedHandlerMvcTests extends HandlerTestSupport {

  @Nested
  @DisplayName("Unexpected exceptions")
  class UnexpectedExceptionTests {

    @Test
    void shouldReturnInternalServerErrorForUnexpectedException()
        throws Exception {

      performThrowing(
          new IllegalStateException("Sensitive internal detail")
      )
          .andExpect(status().isInternalServerError())
          .andExpect(jsonPath("$.status").value(500))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.INTERNAL_SERVER_ERROR))
          .andExpect(content().string(
              not(containsString("Sensitive internal detail"))
          ));
    }

    @Test
    void shouldLogRootCauseTypeOfWrappedExceptionsWithoutSensitiveDetails()
        throws Exception {

      assertSanitizedHandlerLog(
          new IllegalStateException(
              "Sensitive wrapper detail",
              new RuntimeException(
                  "Sensitive intermediate detail",
                  new SQLException("Sensitive root detail")
              )
          ),
          "Unexpected error while processing request.",
          "IllegalStateException",
          "SQLException",
          "Sensitive wrapper detail",
          "Sensitive intermediate detail",
          "Sensitive root detail"
      );
    }

    @Test
    void shouldLogUnexpectedExceptionWithoutSensitiveDetails()
        throws Exception {

      assertSanitizedHandlerLog(
          new IllegalStateException("Sensitive internal detail"),
          "Unexpected error while processing request.",
          "IllegalStateException",
          "none",
          "Sensitive internal detail"
      );
    }
  }
}
