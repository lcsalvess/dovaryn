package com.lcsalvess.dovaryn.integration.web.handler.support;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.lcsalvess.dovaryn.exception.base.BusinessException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Valid;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Provides shared infrastructure for global exception handler MVC tests.
 */
public abstract class HandlerTestSupport {

  private static final String THROW_URL = "/__test/throw";

  private static final String HANDLER_LOGGER_NAME =
      "com.lcsalvess.dovaryn.web.handler";

  @Autowired
  protected MockMvc mockMvc;

  @Autowired
  protected TestController testController;

  @BeforeEach
  protected void clearConfiguredException() {
    testController.clearThrowable();
  }

  /**
   * Executes a request configured to throw the supplied exception.
   *
   * @param throwable exception to be thrown by the test controller
   * @return the MVC result actions
   * @throws Exception if the request execution fails
   */
  protected ResultActions performThrowing(Throwable throwable)
      throws Exception {

    testController.setThrowable(throwable);

    try {
      return mockMvc.perform(get(THROW_URL));
    } finally {
      testController.clearThrowable();
    }
  }

  /**
   * Executes the configured validation endpoint with a binding exception.
   *
   * @param bindingResult validation errors to include in the exception
   * @return the MVC result actions
   * @throws Exception if the request execution fails
   */
  protected ResultActions performInvalidArgument(
      BindingResult bindingResult
  ) throws Exception {

    MethodParameter parameter = new MethodParameter(
        TestController.class.getDeclaredMethod(
            "validated",
            ValidationFixtures.TestRequest.class
        ),
        0
    );

    return performThrowing(
        new MethodArgumentNotValidException(parameter, bindingResult)
    );
  }

  /**
   * Verifies that handler logs contain only sanitized exception information.
   *
   * @param exception        exception that triggers the handler
   * @param expectedMessage  expected log message prefix
   * @param exceptionType    expected exception type
   * @param rootCauseType    expected root cause type
   * @param sensitiveDetails details that must not appear in the log
   * @throws Exception if request execution fails
   */
  protected void assertSanitizedHandlerLog(
      Throwable exception,
      String expectedMessage,
      String exceptionType,
      String rootCauseType,
      String... sensitiveDetails
  ) throws Exception {

    List<ILoggingEvent> events = captureHandlerLogs(
        () -> performThrowing(exception)
    );

    ILoggingEvent event = events.stream()
        .filter(loggingEvent -> loggingEvent.getFormattedMessage()
            .startsWith(expectedMessage))
        .findFirst()
        .orElseThrow(() -> new AssertionError(
            "Expected a sanitized exception log to be recorded."
        ));

    String formattedMessage = event.getFormattedMessage();

    assertTrue(formattedMessage.contains(
        "exceptionType=" + exceptionType
    ));

    assertTrue(formattedMessage.contains(
        "rootCauseType=" + rootCauseType
    ));

    for (String sensitiveDetail : sensitiveDetails) {
      assertFalse(formattedMessage.contains(sensitiveDetail));
    }

    assertNull(event.getThrowableProxy());
  }

  /**
   * Captures log events emitted by the handler package and its descendants.
   *
   * @param action operation that produces the log events
   * @return captured log events
   * @throws Exception if the operation fails
   */
  protected static List<ILoggingEvent> captureHandlerLogs(
      ThrowingAction action
  ) throws Exception {

    Logger handlerLogger = (Logger) LoggerFactory.getLogger(
        HANDLER_LOGGER_NAME
    );

    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();

    handlerLogger.addAppender(appender);

    try {
      action.run();
      return List.copyOf(appender.list);
    } finally {
      handlerLogger.detachAppender(appender);
      appender.stop();
    }
  }

  @FunctionalInterface
  protected interface ThrowingAction {

    void run() throws Exception;
  }

  /**
   * Business exception used by MVC handler tests.
   */
  public static final class TestBusinessException
      extends BusinessException {

    public TestBusinessException(String message, HttpStatus status) {
      super(message, status, "TEST_BUSINESS_EXCEPTION");
    }
  }

  /**
   * Controller exposing endpoints used to exercise exception handlers.
   */
  @RestController
  public static class TestController {

    private volatile Throwable configuredThrowable;

    void setThrowable(Throwable throwable) {
      configuredThrowable = Objects.requireNonNull(throwable);
    }

    void clearThrowable() {
      configuredThrowable = null;
    }

    @GetMapping("/__test/throw")
    String throwConfigured() {
      Throwable throwable = configuredThrowable;

      if (throwable == null) {
        throw new IllegalStateException(
            "No exception was configured for this test."
        );
      }

      sneakyThrow(throwable);

      return "unreachable";
    }

    @SuppressWarnings("unused")
    @PostMapping(
        value = "/__test/validated",
        consumes = MediaType.APPLICATION_JSON_VALUE
    )
    String validated(@Valid @RequestBody ValidationFixtures.TestRequest request) {
      return "valid";
    }

    @GetMapping("/__test/required-parameter")
    String requiredParameter(
        @RequestParam("name") String name
    ) {
      return name;
    }

    @GetMapping("/__test/type-mismatch")
    String typeMismatch(
        @RequestParam("id") Integer id
    ) {
      return id.toString();
    }

    @GetMapping("/__test/required-header")
    String requiredHeader(
        @RequestHeader("Idempotency-Key") String key
    ) {
      return key;
    }

    @PostMapping("/__test/post-only")
    String postOnly() {
      return "ok";
    }
  }

  /**
   * Groups validation DTOs and utilities used by MVC tests.
   */
  public static final class ValidationFixtures {

    private ValidationFixtures() {
    }

    /**
     * Creates an empty binding result for the test request.
     *
     * @return binding result associated with the test request
     */
    public static BindingResult bindingResult() {
      return new BeanPropertyBindingResult(
          new TestRequest(null, null),
          "testRequest"
      );
    }

    /**
     * Creates a field error for the name property.
     *
     * @param code    validation error code
     * @param message validation error message
     * @return configured field error
     */
    public static FieldError nameError(String code, String message) {
      return new FieldError(
          "testRequest",
          "name",
          null,
          false,
          new String[] {code},
          null,
          message
      );
    }

    /**
     * Validates a nested test request.
     *
     * @param request request to validate
     * @return validation violations
     */
    public static Set<ConstraintViolation<?>> violationsFor(
        TestOuter request
    ) {

      try (ValidatorFactory factory =
               Validation.buildDefaultValidatorFactory()) {

        return new HashSet<>(
            factory.getValidator().validate(request)
        );
      }
    }

    public record TestRequest(
        @NotBlank
        @Size(max = 5)
        @Pattern(regexp = "[a-z]+")
        String name,

        @NotNull
        @Min(18)
        Integer age
    ) {
    }

    public record TestInner(
        @NotBlank
        @Size(min = 3)
        @Pattern(regexp = "\\d+")
        String value
    ) {
    }

    public record TestOuter(
        @Valid TestInner inner,

        @NotBlank
        String code
    ) {
    }
  }

  /**
   * Groups database-specific fixtures used by MVC tests.
   */
  public static final class DatabaseFixtures {

    private DatabaseFixtures() {
    }

    /**
     * Creates a PostgreSQL unique constraint violation.
     *
     * @param constraintName optional constraint name
     * @return PostgreSQL exception with SQLState 23505
     */
    public static PSQLException postgresViolation(String constraintName) {
      StringBuilder serverError = new StringBuilder()
          .append('S').append("ERROR").append('\0')
          .append('C').append("23505").append('\0')
          .append('M').append("duplicate key value").append('\0');

      if (constraintName != null) {
        serverError.append('n').append(constraintName).append('\0');
      }

      serverError.append('\0');

      return new PSQLException(
          new ServerErrorMessage(serverError.toString())
      );
    }
  }

  @SuppressWarnings("unchecked")
  private static <T extends Throwable> void sneakyThrow(
      Throwable throwable
  ) throws T {

    throw (T) throwable;
  }
}
