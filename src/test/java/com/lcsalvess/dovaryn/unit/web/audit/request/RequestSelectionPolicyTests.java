package com.lcsalvess.dovaryn.unit.web.audit.request;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.web.audit.request.AuditRequestSelectionPolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("Audit Request Selection Policy")
class RequestSelectionPolicyTests {

  private static final String API_PATH = "/api/v1/users";
  private static final String LOGIN_PATH = "/api/v1/auth/login";

  @Nested
  @DisplayName("Login request selection")
  class LoginRequestSelectionTests {

    @Test
    @DisplayName("Should record a successful anonymous login")
    void shouldRecordSuccessfulLogin() {
      assertTrue(
          AuditRequestSelectionPolicy.shouldRecord(
              "POST",
              LOGIN_PATH,
              200,
              false
          )
      );
    }

    @Test
    @DisplayName("Should record a failed anonymous login")
    void shouldRecordFailedLogin() {
      assertTrue(
          AuditRequestSelectionPolicy.shouldRecord(
              "POST",
              LOGIN_PATH,
              401,
              false
          )
      );
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 400, 401, 403, 500, 503})
    @DisplayName("Should record login outcomes except rate-limit blocks")
    void shouldRecordLoginOutcomesExceptRateLimitBlocks(int status) {
      assertTrue(
          AuditRequestSelectionPolicy.shouldRecord(
              "POST",
              LOGIN_PATH,
              status,
              false
          )
      );
    }

    @Test
    @DisplayName("Should ignore rate-limited login requests")
    void shouldIgnoreRateLimitedLogin() {
      assertFalse(
          AuditRequestSelectionPolicy.shouldRecord(
              "POST",
              LOGIN_PATH,
              429,
              false
          )
      );
    }

    @Test
    @DisplayName("Should ignore non-POST requests to the login endpoint")
    void shouldIgnoreNonPostLoginRequests() {
      assertFalse(
          AuditRequestSelectionPolicy.shouldRecord(
              "GET",
              LOGIN_PATH,
              401,
              false
          )
      );
    }

    @Test
    @DisplayName("Should require the exact login endpoint")
    void shouldRequireExactLoginPath() {
      assertFalse(
          AuditRequestSelectionPolicy.shouldRecord(
              "POST",
              LOGIN_PATH + "/",
              401,
              false
          )
      );
    }
  }

  @Nested
  @DisplayName("Authenticated request selection")
  class AuthenticatedRequestSelectionTests {

    @ParameterizedTest
    @ValueSource(strings = {"POST", "PUT", "PATCH", "DELETE"})
    @DisplayName("Should record successful state-changing requests")
    void shouldRecordSuccessfulStateChangingRequests(String method) {
      assertTrue(
          AuditRequestSelectionPolicy.shouldRecord(
              method,
              API_PATH,
              201,
              true
          )
      );
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 404, 429, 500, 503})
    @DisplayName("Should record failed authenticated requests")
    void shouldRecordFailedAuthenticatedRequests(int status) {
      assertTrue(
          AuditRequestSelectionPolicy.shouldRecord(
              "GET",
              API_PATH,
              status,
              true
          )
      );
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "HEAD", "OPTIONS", "TRACE"})
    @DisplayName("Should ignore successful read-only requests")
    void shouldIgnoreSuccessfulReadOnlyRequests(String method) {
      assertFalse(
          AuditRequestSelectionPolicy.shouldRecord(
              method,
              API_PATH,
              200,
              true
          )
      );
    }

    @Test
    @DisplayName("Should ignore successful requests with unknown methods")
    void shouldIgnoreSuccessfulRequestsWithUnknownMethods() {
      assertFalse(
          AuditRequestSelectionPolicy.shouldRecord(
              "OTHER",
              API_PATH,
              200,
              true
          )
      );
    }
  }

  @Nested
  @DisplayName("Anonymous request selection")
  class AnonymousRequestSelectionTests {

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 429, 500, 503})
    @DisplayName("Should ignore anonymous failures outside the login endpoint")
    void shouldIgnoreAnonymousFailures(int status) {
      assertFalse(
          AuditRequestSelectionPolicy.shouldRecord(
              "POST",
              API_PATH,
              status,
              false
          )
      );
    }

    @Test
    @DisplayName("Should ignore successful anonymous state-changing requests")
    void shouldIgnoreSuccessfulAnonymousStateChangingRequests() {
      assertFalse(
          AuditRequestSelectionPolicy.shouldRecord(
              "POST",
              API_PATH,
              201,
              false
          )
      );
    }

    @Test
    @DisplayName("Should ignore successful anonymous read-only requests")
    void shouldIgnoreSuccessfulAnonymousReadOnlyRequests() {
      assertFalse(
          AuditRequestSelectionPolicy.shouldRecord(
              "GET",
              API_PATH,
              200,
              false
          )
      );
    }
  }

  @Nested
  @DisplayName("API boundary selection")
  class ApiBoundarySelectionTests {

    @Test
    @DisplayName("Should record requests on the API base path")
    void shouldRecordRequestsOnApiBasePath() {
      assertTrue(
          AuditRequestSelectionPolicy.shouldRecord(
              "POST",
              "/api/v1",
              201,
              true
          )
      );
    }

    @Test
    @DisplayName("Should ignore authenticated requests outside the API")
    void shouldIgnoreAuthenticatedRequestsOutsideApi() {
      assertFalse(
          AuditRequestSelectionPolicy.shouldRecord(
              "POST",
              "/actuator/health",
              500,
              true
          )
      );
    }

    @Test
    @DisplayName("Should reject paths with a similar API prefix")
    void shouldRejectSimilarApiPrefixes() {
      assertFalse(
          AuditRequestSelectionPolicy.shouldRecord(
              "POST",
              "/api/v10/users",
              201,
              true
          )
      );
    }
  }
}
