package com.lcsalvess.dovaryn.integration.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.exception.messages.ApiErrorMessages;
import com.lcsalvess.dovaryn.properties.security.LoginRateLimitProperties;
import com.lcsalvess.dovaryn.repository.UserRepository;
import com.lcsalvess.dovaryn.service.user.UserService;
import com.lcsalvess.dovaryn.support.LedgerTestCleaner;
import com.lcsalvess.dovaryn.support.PasswordTestSupport;
import com.lcsalvess.dovaryn.support.UserTestCleaner;
import com.lcsalvess.dovaryn.support.UserTestFactory;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * End-to-end password change flow against PostgreSQL: login, password change,
 * revocation of previous tokens, and a new login.
 */
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class PasswordChangeIntegrationTests {

  private static final String LOGIN_URL = "/api/v1/auth/login";
  private static final String PASSWORD_URL = "/api/v1/auth/password";

  private String username;
  private String currentPassword;
  private String newPassword;
  private String wrongPassword;

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private UserRepository userRepository;

  @Autowired
  private UserTestCleaner userTestCleaner;

  @Autowired
  private UserService userService;

  @Autowired
  private LedgerTestCleaner ledgerTestCleaner;

  @Autowired
  private PasswordEncoder passwordEncoder;

  @Autowired
  private LoginRateLimitProperties rateLimitProperties;

  @BeforeEach
  void setUp() {
    currentPassword = PasswordTestSupport.newValidPassword();
    newPassword = PasswordTestSupport.newValidPassword();
    wrongPassword = PasswordTestSupport.newValidPassword();

    ledgerTestCleaner.deleteAllTransactions();
    userTestCleaner.deleteHumanUsers();

    final User user = userRepository.save(
        UserTestFactory.userBuilder("pwd")
            .withPassword(currentPassword, passwordEncoder)
            .build()
    );

    username = user.getUsername();
  }

  @Test
  @DisplayName("Should change the password and return 204 without a response body")
  void shouldChangePassword() throws Exception {
    final String token = loginAndGetToken(currentPassword);

    changePassword(token, currentPassword, newPassword)
        .andExpect(status().isNoContent());

    final User user = userRepository.findByUsernameIgnoreCase(username).orElseThrow();

    assertTrue(passwordEncoder.matches(newPassword, user.getPassword()));
    assertEquals(1, user.getTokenVersion());
  }

  @Test
  @DisplayName("Should accept the new password and reject the old password during login")
  void shouldLoginOnlyWithNewPassword() throws Exception {
    final String token = loginAndGetToken(currentPassword);

    changePassword(token, currentPassword, newPassword)
        .andExpect(status().isNoContent());

    login(currentPassword).andExpect(status().isUnauthorized());
    login(newPassword)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.token").isNotEmpty());
  }

  @Test
  @DisplayName(
      "Should invalidate the token used for the password change "
          + "and all previously issued tokens"
  )
  void shouldRevokeTokensIssuedBeforeTheChange() throws Exception {
    final String tokenUsedOnChange = loginAndGetToken(currentPassword);
    final String otherSessionToken = loginAndGetToken(currentPassword);

    changePassword(tokenUsedOnChange, currentPassword, newPassword)
        .andExpect(status().isNoContent());

    changePassword(tokenUsedOnChange, newPassword, currentPassword)
        .andExpect(status().isUnauthorized());

    changePassword(otherSessionToken, newPassword, currentPassword)
        .andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName("Should accept a token issued after the password change")
  void shouldAcceptTokenIssuedAfterTheChange() throws Exception {
    final String token = loginAndGetToken(currentPassword);
    final String secondNewPassword = PasswordTestSupport.newValidPassword();

    changePassword(token, currentPassword, newPassword)
        .andExpect(status().isNoContent());

    final String newToken = loginAndGetToken(newPassword);

    changePassword(newToken, newPassword, secondNewPassword)
        .andExpect(status().isNoContent());
  }

  @Test
  @DisplayName("Should return 400 when the current password is incorrect")
  void shouldRejectWhenCurrentPasswordIsIncorrect() throws Exception {
    final String token = loginAndGetToken(currentPassword);

    changePassword(token, wrongPassword, newPassword)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message")
            .value(ApiErrorMessages.INVALID_CURRENT_PASSWORD));

    // Nothing should change: the token and the old password must remain valid.
    login(currentPassword).andExpect(status().isOk());
    changePassword(token, currentPassword, newPassword)
        .andExpect(status().isNoContent());
  }

  @Test
  @DisplayName(
      "Should return 429 after repeated incorrect current password "
          + "attempts without blocking login"
  )
  void shouldRateLimitRepeatedWrongCurrentPassword() throws Exception {
    final String token = loginAndGetToken(currentPassword);

    for (int i = 0; i < rateLimitProperties.maxFailedAttempts(); i++) {
      changePassword(token, wrongPassword, newPassword)
          .andExpect(status().isBadRequest());
    }

    changePassword(token, wrongPassword, newPassword)
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
        .andExpect(jsonPath("$.status").value(429))
        .andExpect(jsonPath("$.message")
            .value(ApiErrorMessages.PASSWORD_CHANGE_RATE_LIMIT_EXCEEDED));

    // While the account is rate-limited, even the correct password must not be evaluated.
    changePassword(token, currentPassword, newPassword)
        .andExpect(status().isTooManyRequests());

    // The password change rate limit must not affect login.
    login(currentPassword).andExpect(status().isOk());
  }

  @Test
  @DisplayName("Should return 400 when the new password matches the current password")
  void shouldRejectWhenNewPasswordEqualsCurrent() throws Exception {
    final String token = loginAndGetToken(currentPassword);

    changePassword(token, currentPassword, currentPassword)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message")
            .value(ApiErrorMessages.PASSWORD_UNCHANGED));

    assertEquals(
        0,
        userRepository.findByUsernameIgnoreCase(username)
            .orElseThrow()
            .getTokenVersion()
    );
  }

  @Test
  @DisplayName("Should return 400 when the new password is too short")
  void shouldRejectShortNewPassword() throws Exception {
    final String token = loginAndGetToken(currentPassword);

    changePassword(token, currentPassword, "short")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors.newPassword").exists());
  }

  @Test
  @DisplayName("Should return 400 when the new password exceeds 64 characters")
  void shouldRejectTooLongNewPassword() throws Exception {
    final String token = loginAndGetToken(currentPassword);

    changePassword(token, currentPassword, "a".repeat(65))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors.newPassword").exists());
  }

  @Test
  @DisplayName("Should return 400 when the new password exceeds 72 bytes")
  void shouldRejectNewPasswordAbove72Bytes() throws Exception {
    final String token = loginAndGetToken(currentPassword);

    // 40 two-byte characters = 80 bytes in UTF-8, within the 64-character limit.
    changePassword(token, currentPassword, "é".repeat(40))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors.newPassword").exists());
  }

  @Test
  @DisplayName("Should return 400 when required fields are missing")
  void shouldRejectMissingFields() throws Exception {
    final String token = loginAndGetToken(currentPassword);

    mockMvc.perform(patch(PASSWORD_URL)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors.currentPassword").exists())
        .andExpect(jsonPath("$.errors.newPassword").exists());
  }

  @Test
  @DisplayName("Should return 401 when no token is provided")
  void shouldRejectWithoutToken() throws Exception {
    mockMvc.perform(patch(PASSWORD_URL)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(currentPassword, newPassword)))
        .andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName("Should return 401 for a deactivated user")
  void shouldRejectDeactivatedUser() throws Exception {
    final String token = loginAndGetToken(currentPassword);

    User user = userRepository.findByUsernameIgnoreCase(username).orElseThrow();
    user.deactivate();
    userRepository.save(user);

    changePassword(token, currentPassword, newPassword)
        .andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName("Should keep old tokens invalid after deactivating and reactivating the user")
  void shouldKeepOldTokenRevokedAfterReactivation() throws Exception {
    final String oldToken = loginAndGetToken(currentPassword);

    User user = userRepository
        .findByUsernameIgnoreCase(username)
        .orElseThrow();

    final User actor = userRepository.saveAndFlush(
        UserTestFactory.userBuilder("actor")
            .withRole(Role.ADMIN)
            .build()
    );

    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(
        new UsernamePasswordAuthenticationToken(
            actor,
            null,
            actor.getAuthorities()
        )
    );
    SecurityContextHolder.setContext(context);

    try {
      userService.deactivate(user.getEmployeeId());
      userService.reactivate(user.getEmployeeId());
    } finally {
      SecurityContextHolder.clearContext();
    }

    User reactivatedUser = userRepository
        .findByUsernameIgnoreCase(username)
        .orElseThrow();

    assertTrue(reactivatedUser.isActive());

    assertEquals(
        1,
        reactivatedUser.getTokenVersion(),
        "Deactivation should increment the security version exactly once."
    );

    // The token issued before deactivation must remain invalid.
    changePassword(oldToken, currentPassword, newPassword)
        .andExpect(status().isUnauthorized());

    // A new login should issue a valid token.
    login(currentPassword)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.token").isNotEmpty());
  }

  @Test
  @DisplayName("Should allow only one password change when two requests are submitted concurrently")
  void shouldSerializeConcurrentPasswordChanges() throws Exception {
    final String token = loginAndGetToken(currentPassword);

    final String firstNewPassword = PasswordTestSupport.newValidPassword();
    final String secondNewPassword = PasswordTestSupport.newValidPassword();

    ExecutorService executor = Executors.newFixedThreadPool(2);

    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);

    try {
      Future<Integer> firstResult = executor.submit(
          () -> changePasswordAfterStart(token, firstNewPassword, ready, start)
      );

      Future<Integer> secondResult = executor.submit(
          () -> changePasswordAfterStart(token, secondNewPassword, ready, start)
      );

      // Ensure both tasks are ready before releasing them.
      assertTrue(
          ready.await(10, TimeUnit.SECONDS),
          "Both requests should be ready to start."
      );

      // Release both requests at nearly the same time.
      start.countDown();

      int firstStatus = firstResult.get(20, TimeUnit.SECONDS);
      int secondStatus = secondResult.get(20, TimeUnit.SECONDS);

      List<Integer> statuses = List.of(firstStatus, secondStatus);

      // Exactly one password change should succeed.
      assertEquals(
          1L,
          statuses.stream()
              .filter(status -> status == HttpStatus.NO_CONTENT.value())
              .count(),
          "Exactly one password change should succeed."
      );

      // The second request may receive 400 if it reaches the service
      // after the old password has already changed, or 401 if the JWT filter
      // detects that the token has been invalidated.
      assertTrue(
          statuses.stream().allMatch(status ->
              status == HttpStatus.NO_CONTENT.value()
                  || status == HttpStatus.BAD_REQUEST.value()
                  || status == HttpStatus.UNAUTHORIZED.value()
          ),
          "Responses must be 204, 400, or 401. Received: " + statuses
      );

      User savedUser = userRepository
          .findByUsernameIgnoreCase(username)
          .orElseThrow();

      // The security version must not suffer a lost update.
      assertEquals(
          1,
          savedUser.getTokenVersion(),
          "The security version must be incremented exactly once."
      );

      boolean firstPasswordWon = passwordEncoder.matches(
          firstNewPassword,
          savedUser.getPassword()
      );

      boolean secondPasswordWon = passwordEncoder.matches(
          secondNewPassword,
          savedUser.getPassword()
      );

      // Exactly one of the new passwords must match the persisted hash.
      assertTrue(
          firstPasswordWon ^ secondPasswordWon,
          "Only one of the new passwords should be stored."
      );

      String winningPassword = firstPasswordWon
          ? firstNewPassword
          : secondNewPassword;

      // The old password must no longer authenticate.
      login(currentPassword)
          .andExpect(status().isUnauthorized());

      // The winning password must authenticate successfully.
      login(winningPassword)
          .andExpect(status().isOk());
    } finally {
      // Prevent tasks from remaining blocked if an assertion fails.
      start.countDown();
      executor.shutdownNow();
    }
  }

  private ResultActions changePassword(
      String token,
      String currentPassword,
      String newPassword
  ) throws Exception {
    return mockMvc.perform(patch(PASSWORD_URL)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body(currentPassword, newPassword)));
  }

  private ResultActions login(String password) throws Exception {
    return mockMvc.perform(post(LOGIN_URL)
        .contentType(MediaType.APPLICATION_JSON)
        .content(
            """
            {
                "username": "%s",
                "password": "%s"
            }
            """.formatted(username, password)));
  }

  private String loginAndGetToken(String password) throws Exception {
    String json = login(password)
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();

    return com.jayway.jsonpath.JsonPath.read(json, "$.token");
  }

  private String body(String currentPassword, String newPassword) {
    return
        """
        {
            "currentPassword": "%s",
            "newPassword": "%s"
        }
        """.formatted(currentPassword, newPassword);
  }

  private int changePasswordAfterStart(
      String token,
      String newPassword,
      CountDownLatch ready,
      CountDownLatch start
  ) throws Exception {

    ready.countDown();

    if (!start.await(10, TimeUnit.SECONDS)) {
      throw new IllegalStateException(
          "Timed out waiting for the concurrent test to start."
      );
    }

    return changePassword(token, currentPassword, newPassword)
        .andReturn()
        .getResponse()
        .getStatus();
  }
}
