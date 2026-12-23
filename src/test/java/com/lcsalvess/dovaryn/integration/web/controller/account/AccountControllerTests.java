package com.lcsalvess.dovaryn.integration.web.controller.account;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lcsalvess.dovaryn.config.pagination.PaginationConfig;
import com.lcsalvess.dovaryn.dto.request.account.AccountRequestDto;
import com.lcsalvess.dovaryn.dto.response.account.AccountResponseDto;
import com.lcsalvess.dovaryn.entity.account.AccountStatus;
import com.lcsalvess.dovaryn.entity.account.AccountType;
import com.lcsalvess.dovaryn.exception.account.AccountAlreadyExistsException;
import com.lcsalvess.dovaryn.exception.account.AccountHasBalanceException;
import com.lcsalvess.dovaryn.exception.account.AccountIsNotActiveException;
import com.lcsalvess.dovaryn.exception.account.AccountNotFoundException;
import com.lcsalvess.dovaryn.exception.account.InvalidAccountDigitException;
import com.lcsalvess.dovaryn.exception.client.ClientNotFoundException;
import com.lcsalvess.dovaryn.exception.messages.ApiErrorMessages;
import com.lcsalvess.dovaryn.service.account.AccountService;
import com.lcsalvess.dovaryn.support.config.MvcTestConfig;
import com.lcsalvess.dovaryn.validation.messages.ValidationMessages;
import com.lcsalvess.dovaryn.web.controller.account.AccountController;
import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@WebMvcTest(AccountController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import({
    MvcTestConfig.class,
    PaginationConfig.class
})
class AccountControllerTests {

  private static final String PROVIDER =
      "com.lcsalvess.dovaryn.integration.web.controller.account.AccountControllerTests#";

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private ObjectMapper objectMapper;

  @MockitoBean
  private AccountService accountService;

  @Nested
  @DisplayName("GET /api/v1/accounts")
  class FindAll {

    private static final String URL = "/api/v1/accounts";

    @Test
    @DisplayName("Should return a page of accounts successfully")
    void shouldReturnPageOfAccountsSuccessfully() throws Exception {
      AccountResponseDto account1 =
          mockAccount("99999", "5", AccountType.CHECKING);
      AccountResponseDto account2 =
          mockAccount("99998", "6", AccountType.SAVINGS);

      Pageable pageable = PageRequest.of(0, 10, Sort.by("accountNumber"));
      Page<AccountResponseDto> page =
          new PageImpl<>(List.of(account1, account2), pageable, 2);

      when(accountService.findAll(any(Pageable.class))).thenReturn(page);

      MvcResult result = mockMvc.perform(get(URL)
              .param("page", "0")
              .param("size", "10")
              .param("sort", "accountNumber,asc"))
          .andExpect(status().isOk())
          .andExpect(content().contentType(MediaType.APPLICATION_JSON))
          .andExpect(jsonPath("$.content", hasSize(2)))
          .andExpect(jsonPath("$.page.number").value(0))
          .andExpect(jsonPath("$.page.size").value(10))
          .andExpect(jsonPath("$.page.totalElements").value(2))
          .andExpect(jsonPath("$.page.totalPages").value(1))
          .andReturn();

      JsonNode content = objectMapper.readTree(
          result.getResponse().getContentAsString()
      ).get("content");

      AccountResponseDto[] response = objectMapper.treeToValue(
          content,
          AccountResponseDto[].class
      );

      assertAccountEquals(account1, response[0]);
      assertAccountEquals(account2, response[1]);

      verify(accountService).findAll(any(Pageable.class));
      verifyNoMoreInteractions(accountService);
    }

    @Test
    @DisplayName("Should return an empty page when there are no accounts")
    void shouldReturnEmptyPageWhenThereAreNoAccounts() throws Exception {
      Pageable pageable = PageRequest.of(0, 10, Sort.by("accountNumber"));
      Page<AccountResponseDto> page =
          new PageImpl<>(List.of(), pageable, 0);

      when(accountService.findAll(any(Pageable.class))).thenReturn(page);

      mockMvc.perform(get(URL))
          .andExpect(status().isOk())
          .andExpect(content().contentType(MediaType.APPLICATION_JSON))
          .andExpect(jsonPath("$.content", hasSize(0)))
          .andExpect(jsonPath("$.page.number").value(0))
          .andExpect(jsonPath("$.page.size").value(10))
          .andExpect(jsonPath("$.page.totalElements").value(0))
          .andExpect(jsonPath("$.page.totalPages").value(0));

      verify(accountService).findAll(any(Pageable.class));
      verifyNoMoreInteractions(accountService);
    }

    @Test
    @DisplayName("Should return 500 when service throws an unexpected exception")
    void shouldReturnInternalServerErrorWhenServiceFails() throws Exception {
      when(accountService.findAll(any(Pageable.class)))
          .thenThrow(new RuntimeException());

      performErrorResponse(
          mockMvc.perform(get(URL)),
          500,
          ApiErrorMessages.INTERNAL_SERVER_ERROR
      );

      verify(accountService).findAll(any(Pageable.class));
      verifyNoMoreInteractions(accountService);
    }
  }

  @Nested
  @DisplayName("GET /api/v1/accounts/{accountNumber}")
  class FindByAccountNumber {

    private static final String URL = "/api/v1/accounts/{accountNumber}";

    @Test
    @DisplayName("Should return the account successfully")
    void shouldReturnTheAccountSuccessfully() throws Exception {
      AccountResponseDto expected = mockAccount("99999", "5", AccountType.CHECKING);

      when(accountService.findByAccountNumber("99999", "5")).thenReturn(expected);

      MvcResult result = mockMvc.perform(get(URL, "99999")
              .param("digit", "5"))
          .andExpect(status().isOk())
          .andExpect(content().contentType(MediaType.APPLICATION_JSON))
          .andReturn();

      assertAccountEquals(expected, readAccount(result));

      verify(accountService).findByAccountNumber("99999", "5");
      verifyNoMoreInteractions(accountService);
    }

    @Test
    @DisplayName("Should return 400 when digit is invalid")
    void shouldReturnBadRequestWhenDigitIsInvalid() throws Exception {
      when(accountService.findByAccountNumber("99999", "3"))
          .thenThrow(new InvalidAccountDigitException(ApiErrorMessages.INVALID_ACCOUNT_DIGIT));

      performGet("3", 400, ApiErrorMessages.INVALID_ACCOUNT_DIGIT);

      verify(accountService).findByAccountNumber("99999", "3");
      verifyNoMoreInteractions(accountService);
    }

    @Test
    @DisplayName("Should return 404 when account does not exist")
    void shouldReturnNotFoundWhenAccountDoesNotExist() throws Exception {
      when(accountService.findByAccountNumber("99999", "5"))
          .thenThrow(new AccountNotFoundException(ApiErrorMessages.ACCOUNT_NOT_FOUND));

      performGet("5", 404, ApiErrorMessages.ACCOUNT_NOT_FOUND);

      verify(accountService).findByAccountNumber("99999", "5");
      verifyNoMoreInteractions(accountService);
    }

    @Test
    @DisplayName("Should return 500 when service throws an unexpected exception")
    void shouldReturnInternalServerErrorWhenServiceFails() throws Exception {
      when(accountService.findByAccountNumber("99999", "5"))
          .thenThrow(new RuntimeException());

      performGet("5", 500, ApiErrorMessages.INTERNAL_SERVER_ERROR);

      verify(accountService).findByAccountNumber("99999", "5");
      verifyNoMoreInteractions(accountService);
    }

    @Test
    @DisplayName("Should return 400 when digit is missing")
    void shouldReturnBadRequestWhenDigitIsMissing() throws Exception {
      performErrorResponse(
          mockMvc.perform(get(URL, "99999")),
          400,
          ApiErrorMessages.MISSING_REQUIRED_PARAMETER
      );

      verifyNoInteractions(accountService);
    }

    private void performGet(String digit, int status, String message) throws Exception {
      ResultActions result = mockMvc.perform(
          get(URL, "99999")
              .param("digit", digit)
      );

      performErrorResponse(result, status, message);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource(PROVIDER + "invalidAccountNumbers")
    @DisplayName("Should return 400 when account number is invalid")
    void shouldReturnBadRequestWhenAccountNumberIsInvalid(
        String scenario,
        String accountNumber
    ) throws Exception {
      mockMvc.perform(get(URL, accountNumber)
              .param("digit", "5"))
          .andExpect(status().isBadRequest())
          .andExpect(content().contentType(MediaType.APPLICATION_JSON))
          .andExpect(jsonPath("$.status").value(400))
          .andExpect(jsonPath("$.message").value(ApiErrorMessages.VALIDATION_ERROR))
          .andExpect(jsonPath("$.errors.accountNumber")
              .value(ValidationMessages.INVALID_ACCOUNT_NUMBER_LENGTH));

      verifyNoInteractions(accountService);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource(PROVIDER + "invalidAccountDigits")
    @DisplayName("Should return 400 when account digit has invalid format")
    void shouldReturnBadRequestWhenAccountDigitHasInvalidFormat(
        String scenario,
        String digit
    ) throws Exception {
      mockMvc.perform(get(URL, "99999")
              .param("digit", digit))
          .andExpect(status().isBadRequest())
          .andExpect(content().contentType(MediaType.APPLICATION_JSON))
          .andExpect(jsonPath("$.status").value(400))
          .andExpect(jsonPath("$.message").value(ApiErrorMessages.VALIDATION_ERROR))
          .andExpect(jsonPath("$.errors.digit")
              .value(ValidationMessages.INVALID_ACCOUNT_CHECK_DIGIT_LENGTH));

      verifyNoInteractions(accountService);
    }
  }

  @Nested
  @DisplayName("POST /api/v1/accounts")
  class Create {

    private static final String URL = "/api/v1/accounts";

    @Test
    @DisplayName("Should create an account successfully")
    void shouldCreateAnAccountSuccessfully() throws Exception {
      AccountRequestDto request = accountRequest();
      AccountResponseDto expected = mockAccount("12345", "6", AccountType.CHECKING);

      when(accountService.create(request)).thenReturn(expected);

      MvcResult result = mockMvc.perform(post(URL)
              .contentType(MediaType.APPLICATION_JSON)
              .content(objectMapper.writeValueAsString(request)))
          .andExpect(status().isCreated())
          .andExpect(content().contentType(MediaType.APPLICATION_JSON))
          .andReturn();

      assertAccountEquals(expected, readAccount(result));

      verify(accountService).create(request);
      verifyNoMoreInteractions(accountService);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource(PROVIDER + "invalidAccountRequests")
    @DisplayName("Should return 400 when request body is invalid")
    void shouldReturnBadRequestWhenRequestBodyIsInvalid(
        String scenario,
        AccountRequestDto request,
        String field,
        String message
    ) throws Exception {
      performValidationError(request, field, message);

      verifyNoInteractions(accountService);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource(PROVIDER + "unreadableRequestBodies")
    @DisplayName("Should return 400 when request body cannot be read")
    void shouldReturnBadRequestWhenRequestBodyCannotBeRead(
        String scenario,
        String body
    ) throws Exception {
      ResultActions result = mockMvc.perform(post(URL)
          .contentType(MediaType.APPLICATION_JSON)
          .content(body));

      performErrorResponse(result, 400, ApiErrorMessages.INVALID_REQUEST_DATA);

      verifyNoInteractions(accountService);
    }

    @Test
    @DisplayName("Should return 400 when request body is missing")
    void shouldReturnBadRequestWhenRequestBodyIsMissing() throws Exception {
      performMissingBody();

      verifyNoInteractions(accountService);
    }

    @Test
    @DisplayName("Should return 404 when client does not exist")
    void shouldReturnNotFoundWhenClientDoesNotExist() throws Exception {
      AccountRequestDto request = accountRequest();

      when(accountService.create(request))
          .thenThrow(new ClientNotFoundException(ApiErrorMessages.CLIENT_NOT_FOUND));

      performPost(request, 404, ApiErrorMessages.CLIENT_NOT_FOUND);

      verify(accountService).create(request);
      verifyNoMoreInteractions(accountService);
    }

    @Test
    @DisplayName("Should return 409 when client already has an account of the same type")
    void shouldReturnConflictWhenAccountAlreadyExists() throws Exception {
      AccountRequestDto request = accountRequest();

      when(accountService.create(request))
          .thenThrow(
              new AccountAlreadyExistsException(
                  ApiErrorMessages.CHECKING_ACCOUNT_ALREADY_EXISTS
              )
          );

      performPost(request, 409, ApiErrorMessages.CHECKING_ACCOUNT_ALREADY_EXISTS);

      verify(accountService).create(request);
      verifyNoMoreInteractions(accountService);
    }

    @Test
    @DisplayName("Should return 500 when service throws an unexpected exception")
    void shouldReturnInternalServerErrorWhenServiceFails() throws Exception {
      AccountRequestDto request = accountRequest();

      when(accountService.create(request))
          .thenThrow(new RuntimeException());

      performPost(request, 500, ApiErrorMessages.INTERNAL_SERVER_ERROR);

      verify(accountService).create(request);
      verifyNoMoreInteractions(accountService);
    }
  }

  @Nested
  @DisplayName("PATCH /api/v1/accounts/{accountNumber}")
  class Cancel {

    private static final String URL = "/api/v1/accounts/{accountNumber}";

    @Test
    @DisplayName("Should cancel the account successfully")
    void shouldCancelTheAccountSuccessfully() throws Exception {
      mockMvc.perform(patch(URL, "99999")
              .param("digit", "5"))
          .andExpect(status().isNoContent())
          .andExpect(content().string(""));

      verify(accountService).cancel("99999", "5");
      verifyNoMoreInteractions(accountService);
    }

    @Test
    @DisplayName("Should return 400 when digit is invalid")
    void shouldReturnBadRequestWhenDigitIsInvalid() throws Exception {
      doThrow(new InvalidAccountDigitException(ApiErrorMessages.INVALID_ACCOUNT_DIGIT))
          .when(accountService).cancel("99999", "3");

      performCancel("3", 400, ApiErrorMessages.INVALID_ACCOUNT_DIGIT);

      verify(accountService).cancel("99999", "3");
      verifyNoMoreInteractions(accountService);
    }

    @Test
    @DisplayName("Should return 404 when account does not exist")
    void shouldReturnNotFoundWhenAccountDoesNotExist() throws Exception {
      doThrow(new AccountNotFoundException(ApiErrorMessages.ACCOUNT_NOT_FOUND))
          .when(accountService).cancel("99999", "5");

      performCancel("5", 404, ApiErrorMessages.ACCOUNT_NOT_FOUND);

      verify(accountService).cancel("99999", "5");
      verifyNoMoreInteractions(accountService);
    }

    @Test
    @DisplayName("Should return 409 when account is not active")
    void shouldReturnConflictWhenAccountIsNotActive() throws Exception {
      doThrow(new AccountIsNotActiveException(ApiErrorMessages.ACCOUNT_IS_NOT_ACTIVE))
          .when(accountService).cancel("99999", "5");

      performCancel("5", 409, ApiErrorMessages.ACCOUNT_IS_NOT_ACTIVE);

      verify(accountService).cancel("99999", "5");
      verifyNoMoreInteractions(accountService);
    }

    @Test
    @DisplayName("Should return 409 when account has balance")
    void shouldReturnConflictWhenAccountHasBalance() throws Exception {
      doThrow(new AccountHasBalanceException(ApiErrorMessages.ACCOUNT_HAS_BALANCE))
          .when(accountService).cancel("99999", "5");

      performCancel("5", 409, ApiErrorMessages.ACCOUNT_HAS_BALANCE);

      verify(accountService).cancel("99999", "5");
      verifyNoMoreInteractions(accountService);
    }

    @Test
    @DisplayName("Should return 500 when service throws an unexpected exception")
    void shouldReturnInternalServerErrorWhenServiceFails() throws Exception {
      doThrow(new RuntimeException())
          .when(accountService).cancel("99999", "5");

      performCancel("5", 500, ApiErrorMessages.INTERNAL_SERVER_ERROR);

      verify(accountService).cancel("99999", "5");
      verifyNoMoreInteractions(accountService);
    }

    @Test
    @DisplayName("Should return 400 when digit is missing")
    void shouldReturnBadRequestWhenDigitIsMissing() throws Exception {
      performErrorResponse(
          mockMvc.perform(patch(URL, "99999")),
          400,
          ApiErrorMessages.MISSING_REQUIRED_PARAMETER
      );

      verifyNoInteractions(accountService);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource(PROVIDER + "invalidAccountNumbers")
    @DisplayName("Should return 400 when account number is invalid")
    void shouldReturnBadRequestWhenAccountNumberIsInvalid(
        String scenario,
        String accountNumber
    ) throws Exception {
      mockMvc.perform(patch(URL, accountNumber)
              .param("digit", "5"))
          .andExpect(status().isBadRequest())
          .andExpect(content().contentType(MediaType.APPLICATION_JSON))
          .andExpect(jsonPath("$.status").value(400))
          .andExpect(jsonPath("$.message").value(ApiErrorMessages.VALIDATION_ERROR))
          .andExpect(jsonPath("$.errors.accountNumber")
              .value(ValidationMessages.INVALID_ACCOUNT_NUMBER_LENGTH));

      verifyNoInteractions(accountService);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource(PROVIDER + "invalidAccountDigits")
    @DisplayName("Should return 400 when account digit has invalid format")
    void shouldReturnBadRequestWhenAccountDigitHasInvalidFormat(
        String scenario,
        String digit
    ) throws Exception {
      mockMvc.perform(patch(URL, "99999")
              .param("digit", digit))
          .andExpect(status().isBadRequest())
          .andExpect(content().contentType(MediaType.APPLICATION_JSON))
          .andExpect(jsonPath("$.status").value(400))
          .andExpect(jsonPath("$.message").value(ApiErrorMessages.VALIDATION_ERROR))
          .andExpect(jsonPath("$.errors.digit")
              .value(ValidationMessages.INVALID_ACCOUNT_CHECK_DIGIT_LENGTH));

      verifyNoInteractions(accountService);
    }

    private void performCancel(String digit, int status, String message) throws Exception {
      ResultActions result = mockMvc.perform(
          patch(URL, "99999")
              .param("digit", digit)
      );

      performErrorResponse(result, status, message);
    }
  }

  // Cada cenário tem UMA violação: o @NotNull e o @Positive de clientId não falham juntos
  // (null só viola @NotNull; 0 e −1 só violam @Positive).
  @SuppressWarnings("unused") // usado via @MethodSource (referência por String)
  static Stream<Arguments> invalidAccountRequests() {
    return Stream.of(
        Arguments.of("client ID is null",
            new AccountRequestDto(null, AccountType.CHECKING),
            "clientId", ValidationMessages.REQUIRED_HOLDER_ID),
        Arguments.of("client ID is zero",
            new AccountRequestDto(0L, AccountType.CHECKING),
            "clientId", ValidationMessages.POSITIVE_HOLDER_ID),
        Arguments.of("client ID is negative",
            new AccountRequestDto(-1L, AccountType.CHECKING),
            "clientId", ValidationMessages.POSITIVE_HOLDER_ID),
        Arguments.of("account type is null",
            new AccountRequestDto(1L, null),
            "type", ValidationMessages.REQUIRED_ACCOUNT_TYPE)
    );
  }

  @SuppressWarnings("unused")
  static Stream<Arguments> invalidAccountNumbers() {
    return Stream.of(
        Arguments.of("account number is too short", "1234"),
        Arguments.of("account number exceeds maximum length", "123456789012345678901"),
        Arguments.of("account number contains letters", "1234A"),
        Arguments.of("account number contains special characters", "123-5")
    );
  }

  @SuppressWarnings("unused")
  static Stream<Arguments> invalidAccountDigits() {
    return Stream.of(
        Arguments.of("account digit is empty", ""),
        Arguments.of("account digit contains multiple digits", "12"),
        Arguments.of("account digit contains letters", "A"),
        Arguments.of("account digit contains special characters", "-")
    );
  }

  @SuppressWarnings("unused") // usado via @MethodSource (referência por String)
  static Stream<Arguments> unreadableRequestBodies() {
    return Stream.of(
        Arguments.of("request body is malformed",
            "{clientId: "),
        Arguments.of("account type is not a valid enum value",
            "{\"clientId\": 1, \"type\": \"INVALID\"}"),
        Arguments.of("client ID is not a number",
            "{\"clientId\": \"abc\", \"type\": \"CHECKING\"}")
    );
  }

  private void performPost(Object request, int status, String message) throws Exception {
    ResultActions result = mockMvc.perform(post(Create.URL)
        .contentType(MediaType.APPLICATION_JSON)
        .content(objectMapper.writeValueAsString(request)));

    performErrorResponse(result, status, message);
  }

  private void performErrorResponse(
      ResultActions result,
      int status,
      String message
  ) throws Exception {
    result.andExpect(status().is(status))
        .andExpect(content().contentType(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.status").value(status))
        .andExpect(jsonPath("$.message").value(message));
  }

  private void performValidationError(
      Object request,
      String field,
      String message
  ) throws Exception {
    mockMvc.perform(post(Create.URL)
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(request)))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentType(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.status").value(400))
        .andExpect(jsonPath("$.message").value(ApiErrorMessages.VALIDATION_ERROR))
        .andExpect(jsonPath("$.errors." + field).value(message));
  }

  private void performMissingBody() throws Exception {
    mockMvc.perform(post(Create.URL).contentType(MediaType.APPLICATION_JSON))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentType(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.status").value(400))
        .andExpect(jsonPath("$.message").value(ApiErrorMessages.INVALID_REQUEST_DATA));
  }

  private AccountResponseDto readAccount(MvcResult result) throws Exception {
    return objectMapper.readValue(
        result.getResponse().getContentAsString(),
        AccountResponseDto.class
    );
  }

  private static void assertAccountEquals(
      AccountResponseDto expected,
      AccountResponseDto actual
  ) {
    assertEquals(expected.accountNumber(), actual.accountNumber());
    assertEquals(expected.accountDigit(), actual.accountDigit());
    assertEquals(expected.clientName(), actual.clientName());
    assertEquals(0, expected.balance().compareTo(actual.balance()));
    assertEquals(expected.type(), actual.type());
    assertEquals(expected.status(), actual.status());
  }

  private static AccountRequestDto accountRequest() {
    return new AccountRequestDto(1L, AccountType.CHECKING);
  }

  private static AccountResponseDto mockAccount(
      String accountNumber,
      String accountDigit,
      AccountType type
  ) {
    return new AccountResponseDto(
        accountNumber,
        accountDigit,
        "Jane Doe",
        new BigDecimal("500.40"),
        type,
        AccountStatus.ACTIVE
    );
  }
}
