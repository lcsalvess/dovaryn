package com.lcsalvess.dovaryn.integration.security.config;

import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.PROMETHEUS_TEST_PASSWORD;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.PROMETHEUS_TEST_USERNAME;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.USERNAME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lcsalvess.dovaryn.api.ApiRouteCatalog;
import com.lcsalvess.dovaryn.config.security.PrometheusSecurityConfig;
import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.integration.security.config.support.AbstractSecurityConfigWebMvcTest;
import com.lcsalvess.dovaryn.properties.security.PrometheusProperties;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

@DisplayName("Prometheus scraping security")
@ActiveProfiles("test")
class PrometheusSecurityTests extends AbstractSecurityConfigWebMvcTest {

  @Nested
  @DisplayName("Dedicated credentials")
  class DedicatedCredentials {

    @Test
    @DisplayName("Should allow scraping with valid credentials")
    void shouldAllowValidCredentials() throws Exception {
      mockMvc.perform(get(ApiRouteCatalog.ACTUATOR_PROMETHEUS_PATH)
              .header(HttpHeaders.AUTHORIZATION,
                  basic(PROMETHEUS_TEST_USERNAME, PROMETHEUS_TEST_PASSWORD)))
          .andExpect(status().isOk())
          .andExpect(content().string("prometheus"));
    }

    @Test
    @DisplayName("Should reject scraping without credentials")
    void shouldRejectAnonymousRequest() throws Exception {
      mockMvc.perform(get(ApiRouteCatalog.ACTUATOR_PROMETHEUS_PATH))
          .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Should reject an incorrect password")
    void shouldRejectIncorrectPassword() throws Exception {
      mockMvc.perform(get(ApiRouteCatalog.ACTUATOR_PROMETHEUS_PATH)
              .header(HttpHeaders.AUTHORIZATION,
                  basic(PROMETHEUS_TEST_USERNAME, "incorrect-password")))
          .andExpect(status().isUnauthorized());
    }
  }

  @Nested
  @DisplayName("Isolation from application authentication")
  class ApplicationIsolation {

    @Test
    @DisplayName("Should never authenticate application users")
    void shouldNotFallBackToApplicationUsers() throws Exception {
      mockMvc.perform(get(ApiRouteCatalog.ACTUATOR_PROMETHEUS_PATH)
              .header(HttpHeaders.AUTHORIZATION,
                  basic(USERNAME, "any-password")))
          .andExpect(status().isUnauthorized());

      verifyNoInteractions(userDetailsService);
    }

    @Test
    @DisplayName("Should reject a valid JWT")
    void shouldRejectValidJwt() throws Exception {
      mockMvc.perform(get(ApiRouteCatalog.ACTUATOR_PROMETHEUS_PATH)
              .header(HttpHeaders.AUTHORIZATION,
                  bearer(createUser(Role.ADMIN))))
          .andExpect(status().isUnauthorized());

      verifyNoInteractions(userDetailsService);
    }
  }

  @Nested
  @DisplayName("Configuration validation")
  class ConfigurationValidation {

    private static final String INVALID_SECRET_MESSAGE =
        "Prometheus scraping password must be an unpadded URL-safe "
            + "Base64 encoding of exactly 32 bytes.";

    @ParameterizedTest(name = "username: [{0}]")
    @NullAndEmptySource
    @ValueSource(strings = "   ")
    @DisplayName("Should fail when the username is missing")
    void shouldRequireUsername(String username) {
      assertConfigurationFailure(
          new PrometheusProperties(true, username, PROMETHEUS_TEST_PASSWORD),
          "Prometheus scraping username is required."
      );
    }

    @ParameterizedTest(name = "password: [{0}]")
    @NullAndEmptySource
    @ValueSource(strings = "   ")
    @DisplayName("Should fail when the password is missing")
    void shouldRequirePassword(String password) {
      assertConfigurationFailure(
          new PrometheusProperties(true, PROMETHEUS_TEST_USERNAME, password),
          "Prometheus scraping password is required."
      );
    }

    @ParameterizedTest
    @ValueSource(ints = {31, 33})
    @DisplayName("Should reject secrets with an invalid decoded length")
    void shouldRejectSecretWithInvalidDecodedLength(int byteCount) {
      String secret = Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString(new byte[byteCount]);

      assertConfigurationFailure(
          new PrometheusProperties(true, PROMETHEUS_TEST_USERNAME, secret),
          INVALID_SECRET_MESSAGE
      );
    }

    @Test
    @DisplayName("Should reject malformed Base64 secrets")
    void shouldRejectMalformedBase64Secret() {
      assertConfigurationFailure(
          new PrometheusProperties(
              true,
              PROMETHEUS_TEST_USERNAME,
              "not-a-valid-base64-secret!"
          ),
          INVALID_SECRET_MESSAGE
      );
    }

    @Test
    @DisplayName("Should reject standard Base64 characters")
    void shouldRejectStandardBase64Secret() {
      byte[] bytes = new byte[32];
      Arrays.fill(bytes, (byte) 0xFF);

      String secret = Base64.getEncoder().encodeToString(bytes);

      assertConfigurationFailure(
          new PrometheusProperties(true, PROMETHEUS_TEST_USERNAME, secret),
          INVALID_SECRET_MESSAGE
      );
    }

    @Test
    @DisplayName("Should reject padded Base64 secrets")
    void shouldRejectPaddedBase64Secret() {
      String secret = Base64.getUrlEncoder()
          .encodeToString(new byte[32]);

      assertConfigurationFailure(
          new PrometheusProperties(true, PROMETHEUS_TEST_USERNAME, secret),
          INVALID_SECRET_MESSAGE
      );
    }

    private void assertConfigurationFailure(
        PrometheusProperties properties,
        String expectedMessage
    ) {
      HttpSecurity http = mock(HttpSecurity.class);

      IllegalArgumentException exception = assertThrows(
          IllegalArgumentException.class,
          () -> new PrometheusSecurityConfig()
              .prometheusScrapeSecurityFilterChain(http, properties)
      );

      assertEquals(expectedMessage, exception.getMessage());

      // Validation must fail before the security chain is configured.
      verifyNoInteractions(http);
    }
  }

  @Nested
  @DisplayName("Disabled scraping")
  @TestPropertySource(properties = "core.security.prometheus.enabled=false")
  class DisabledScraping {

    @Test
    @DisplayName("Should not accept the scraping credentials")
    void shouldRejectScrapingCredentials() throws Exception {
      mockMvc.perform(get(ApiRouteCatalog.ACTUATOR_PROMETHEUS_PATH)
              .header(HttpHeaders.AUTHORIZATION,
                  basic(PROMETHEUS_TEST_USERNAME, PROMETHEUS_TEST_PASSWORD)))
          .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Should deny an authenticated user through the main chain")
    void shouldDenyAuthenticatedUser() throws Exception {
      User admin = createUser(Role.ADMIN);
      when(userDetailsService.loadUserByUsername(USERNAME)).thenReturn(admin);

      mockMvc.perform(get(ApiRouteCatalog.ACTUATOR_PROMETHEUS_PATH)
              .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
          .andExpect(status().isForbidden());
    }
  }

  private static String basic(String username, String password) {
    String credentials = username + ":" + password;

    return "Basic " + Base64.getEncoder().encodeToString(
        credentials.getBytes(StandardCharsets.UTF_8)
    );
  }
}
