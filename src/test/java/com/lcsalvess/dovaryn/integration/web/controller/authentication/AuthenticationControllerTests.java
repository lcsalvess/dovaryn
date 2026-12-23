package com.lcsalvess.dovaryn.integration.web.controller.authentication;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.exception.messages.ApiErrorMessages;
import com.lcsalvess.dovaryn.properties.security.LoginRateLimitProperties;
import com.lcsalvess.dovaryn.repository.UserRepository;
import com.lcsalvess.dovaryn.service.security.ratelimit.RateLimitProtectionService;
import com.lcsalvess.dovaryn.support.cleanup.LedgerTestCleaner;
import com.lcsalvess.dovaryn.support.cleanup.UserTestCleaner;
import com.lcsalvess.dovaryn.support.factory.UserTestFactory;
import com.lcsalvess.dovaryn.support.security.PasswordTestSupport;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class AuthenticationControllerTests {

  private static final AtomicInteger TEST_IP_COUNTER =
      new AtomicInteger(1);

  private static final String NONEXISTENT_USERNAME = "test-invalid-user";

  @Autowired
  private UserRepository userRepository;

  @Autowired
  private UserTestCleaner userTestCleaner;

  @Autowired
  private PasswordEncoder passwordEncoder;

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private LedgerTestCleaner ledgerTestCleaner;

  @Autowired
  private RateLimitProtectionService rateLimitProtectionService;

  @Autowired
  private LoginRateLimitProperties rateLimitProperties;

  private User testUser;

  private String testPassword;

  @BeforeEach
  void setUp() {
    testPassword = PasswordTestSupport.newValidPassword();

    ledgerTestCleaner.deleteAllTransactions();
    userTestCleaner.deleteHumanUsers();

    testUser = UserTestFactory.userBuilder("auth")
        .withPassword(testPassword, passwordEncoder)
        .build();

    // The fixed username is the only one that can carry state between tests.
    rateLimitProtectionService.clearFailures(NONEXISTENT_USERNAME);

    testUser = userRepository.save(testUser);
  }

  private String nextTestIp() {
    int lastOctet = TEST_IP_COUNTER.getAndUpdate(
        current -> current >= 254 ? 1 : current + 1
    );

    return "192.0.2." + lastOctet;
  }

  private RequestPostProcessor withNextTestIp() {
    return withIp(nextTestIp());
  }

  private RequestPostProcessor withIp(String ip) {
    return request -> {
      request.setRemoteAddr(ip);
      return request;
    };
  }

  private ResultActions login(
      String username,
      String password,
      String ip
  ) throws Exception {
    return mockMvc.perform(post("/api/v1/auth/login")
        .with(withIp(ip))
        .contentType(MediaType.APPLICATION_JSON)
        .content(
            """
            {
                "username": "%s",
                "password": "%s"
            }
            """.formatted(username, password)));
  }

  @Nested
  @DisplayName("When authenticating")
  class AuthTest {

    private static final String URL = "/api/v1/auth/login";

    @Test
    @DisplayName("Should authenticate with valid credentials")
    void shouldAuthenticateWithValidCredentials() throws Exception {
      mockMvc.perform(post(URL)
              .with(withNextTestIp())
              .contentType(MediaType.APPLICATION_JSON)
              .content(
                  """
                  {
                      "username": "%s",
                      "password": "%s"
                  }
                  """.formatted(testUser.getUsername(), testPassword)))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.token").isNotEmpty())
          .andExpect(jsonPath("$.username").value(testUser.getUsername()));
    }

    @Test
    @DisplayName("Should reject an invalid password")
    void shouldRejectInvalidPassword() throws Exception {
      mockMvc.perform(post(URL)
              .with(withNextTestIp())
              .contentType(MediaType.APPLICATION_JSON)
              .content(
                  """
                  {
                      "username": "%s",
                      "password": "test-invalid-password"
                  }
                  """.formatted(testUser.getUsername())))
          .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Should reject a nonexistent user")
    void shouldRejectNonexistentUser() throws Exception {
      mockMvc.perform(post(URL)
              .with(withNextTestIp())
              .contentType(MediaType.APPLICATION_JSON)
              .content(
                  """
                  {
                      "username": "%s",
                      "password": "test-invalid-password"
                  }
                  """.formatted(NONEXISTENT_USERNAME)))
          .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Should reject a blank username")
    void shouldRejectBlankUsername() throws Exception {
      mockMvc.perform(post(URL)
              .with(withNextTestIp())
              .contentType(MediaType.APPLICATION_JSON)
              .content(
                  """
                  {
                      "username": "",
                      "password": "test-invalid-password"
                  }
                  """))
          .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Should reject a blank password")
    void shouldRejectBlankPassword() throws Exception {
      mockMvc.perform(post(URL)
              .with(withNextTestIp())
              .contentType(MediaType.APPLICATION_JSON)
              .content(
                  """
                  {
                      "username": "%s",
                      "password": ""
                  }
                  """.formatted(testUser.getUsername())))
          .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Should reject an inactive user")
    void shouldRejectDisabledUser() throws Exception {
      User user = userRepository
          .findByUsernameIgnoreCase(testUser.getUsername())
          .orElseThrow();

      user.deactivate();
      userRepository.save(user);

      mockMvc.perform(post(URL)
              .with(withNextTestIp())
              .contentType(MediaType.APPLICATION_JSON)
              .content(
                  """
                  {
                      "username": "%s",
                      "password": "%s"
                  }
                  """.formatted(testUser.getUsername(), testPassword)))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.status").value(401))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.INVALID_CREDENTIALS));
    }

    @Test
    @DisplayName(
        "Should reject the system migration user like any invalid credentials"
    )
    void shouldRejectSystemMigrationUserLogin() throws Exception {
      User systemUser = userRepository
          .findByUsernameIgnoreCase("system_migration")
          .orElseThrow();

      // Guards against a vacuous pass: the technical user must exist,
      // be inactive and have no stored password hash.
      assertNull(systemUser.getPassword());
      assertFalse(systemUser.isActive());

      login("system_migration", testPassword, nextTestIp())
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.status").value(401))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.INVALID_CREDENTIALS));
    }
  }

  @Nested
  @DisplayName("When logging out")
  class LogoutTests {

    private static final String LOGOUT_URL = "/api/v1/auth/logout";
    private static final String CURRENT_USER_URL = "/api/v1/users/me";

    @Test
    @DisplayName(
        "Should invalidate the current token and allow a new login"
    )
    void shouldInvalidateCurrentTokenAndAllowNewLogin() throws Exception {
      String oldToken = loginAndGetToken(
          testUser.getUsername(),
          nextTestIp()
      );

      int previousVersion = userRepository.findById(testUser.getId())
          .orElseThrow()
          .getTokenVersion();

      // Logout using the current access token.
      mockMvc.perform(post(LOGOUT_URL)
              .header(
                  HttpHeaders.AUTHORIZATION,
                  "Bearer " + oldToken
              ))
          .andExpect(status().isNoContent());

      // The credential version must be incremented.
      User updatedUser = userRepository.findById(testUser.getId())
          .orElseThrow();

      assertEquals(
          previousVersion + 1,
          updatedUser.getTokenVersion()
      );

      // The previously issued token must no longer be accepted.
      mockMvc.perform(get(CURRENT_USER_URL)
              .header(
                  HttpHeaders.AUTHORIZATION,
                  "Bearer " + oldToken
              ))
          .andExpect(status().isUnauthorized());

      // A new login must issue a valid token.
      String newToken = loginAndGetToken(
          testUser.getUsername(),
          nextTestIp()
      );

      mockMvc.perform(get(CURRENT_USER_URL)
              .header(
                  HttpHeaders.AUTHORIZATION,
                  "Bearer " + newToken
              ))
          .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Should reject logout without an access token")
    void shouldRejectLogoutWithoutToken() throws Exception {
      mockMvc.perform(post(LOGOUT_URL))
          .andExpect(status().isUnauthorized());
    }

    private String loginAndGetToken(
        String username,
        String ip
    ) throws Exception {
      String response = login(username, testPassword, ip)
          .andExpect(status().isOk())
          .andReturn()
          .getResponse()
          .getContentAsString();

      return JsonPath.read(response, "$.token");
    }
  }

  @Nested
  @DisplayName("When exceeding the login attempt limit")
  class RateLimitTests {

    private static final String WRONG_PASSWORD = "test-wrong-password";

    @Test
    @DisplayName(
        "Should return 429 with Retry-After after exceeding the maximum login attempts "
            + "from the same IP"
    )
    void shouldRespondTooManyRequestsAfterMaximumAttempts() throws Exception {
      String ip = nextTestIp();

      for (int i = 0; i < rateLimitProperties.maxFailedAttempts(); i++) {
        login(testUser.getUsername(), WRONG_PASSWORD, ip)
            .andExpect(status().isUnauthorized());
      }

      login(testUser.getUsername(), WRONG_PASSWORD, ip)
          .andExpect(status().isTooManyRequests())
          .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
          .andExpect(jsonPath("$.status").value(429))
          .andExpect(jsonPath("$.message")
              .value(ApiErrorMessages.LOGIN_RATE_LIMIT_EXCEEDED));
    }

    @Test
    @DisplayName("Should reject the correct password while the user is locked out from the IP")
    void shouldRejectCorrectPasswordWhileLocked() throws Exception {
      String ip = nextTestIp();

      for (int i = 0; i < rateLimitProperties.maxFailedAttempts(); i++) {
        login(testUser.getUsername(), WRONG_PASSWORD, ip)
            .andExpect(status().isUnauthorized());
      }

      login(testUser.getUsername(), testPassword, ip)
          .andExpect(status().isTooManyRequests())
          .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
    }

    @Test
    @DisplayName("Should not prevent a legitimate user from logging in from another IP")
    void shouldNotLockLegitimateUserFromAnotherIp() throws Exception {
      String attackerIp = nextTestIp();
      String userIp = nextTestIp();

      for (int i = 0; i < rateLimitProperties.maxFailedAttempts(); i++) {
        login(testUser.getUsername(), WRONG_PASSWORD, attackerIp)
            .andExpect(status().isUnauthorized());
      }

      login(testUser.getUsername(), WRONG_PASSWORD, attackerIp)
          .andExpect(status().isTooManyRequests());

      login(testUser.getUsername(), testPassword, userIp)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.token").isNotEmpty());
    }

    @Test
    @DisplayName("Should reset the failed login attempt count after a successful login")
    void shouldResetCountAfterSuccessfulLogin() throws Exception {
      String ip = nextTestIp();
      int maxAttempts = rateLimitProperties.maxFailedAttempts();

      for (int i = 0; i < maxAttempts - 1; i++) {
        login(testUser.getUsername(), WRONG_PASSWORD, ip)
            .andExpect(status().isUnauthorized());
      }

      login(testUser.getUsername(), testPassword, ip)
          .andExpect(status().isOk());

      for (int i = 0; i < maxAttempts; i++) {
        login(testUser.getUsername(), WRONG_PASSWORD, ip)
            .andExpect(status().isUnauthorized());
      }

      login(testUser.getUsername(), WRONG_PASSWORD, ip)
          .andExpect(status().isTooManyRequests());
    }

    @Test
    @DisplayName("Should limit requests from the same IP even when different usernames are used")
    void shouldLimitRequestsPerIp() throws Exception {
      String ip = nextTestIp();
      int capacity = rateLimitProperties.ipCapacity();

      int accepted = 0;
      boolean limited = false;

      // The bucket replenishes tokens over time, so the request immediately
      // after reaching capacity may succeed if the loop takes too long.
      // A small margin is therefore included.
      for (int i = 0; i < capacity + 10 && !limited; i++) {
        ResultActions result = login(
            "test-iplimit-" + i,
            WRONG_PASSWORD,
            ip
        );

        int status = result.andReturn().getResponse().getStatus();

        if (status == 429) {
          limited = true;

          result.andExpect(header().exists(HttpHeaders.RETRY_AFTER));
        } else {
          assertEquals(401, status);
          accepted++;
        }
      }

      assertTrue(limited, "The IP rate limit should have been reached.");
      assertTrue(
          accepted >= capacity,
          "Requests within the bucket capacity should be accepted."
      );
    }
  }
}
