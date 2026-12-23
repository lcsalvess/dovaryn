package com.lcsalvess.dovaryn.integration.security.config;

import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.ACCOUNT_TRANSACTIONS_URL;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.AUDIT_EVENTS_URL;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.AUTH_PROBE_URL;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.CURRENT_USER_URL;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.LOGIN_URL;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.PASSWORD_URL;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.SECRET;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.USERNAME;
import static org.junit.jupiter.api.Assertions.assertEquals;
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

import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.exception.messages.ApiErrorMessages;
import com.lcsalvess.dovaryn.integration.security.config.support.AbstractSecurityConfigWebMvcTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MvcResult;

@DisplayName("Route authorization")
@ActiveProfiles("test")
class RouteAuthorizationTests extends AbstractSecurityConfigWebMvcTest {

  @ParameterizedTest(name = "GET {0}")
  @ValueSource(strings = {
      "/swagger-ui/index.html",
      "/swagger-ui.html",
      "/v3/api-docs",
      "/v3/api-docs/swagger-config"
  })
  @DisplayName(
      "Should deny unauthenticated access to the documentation outside the local profile"
  )
  void shouldDenyOpenApiRoutesWithoutToken(String url) throws Exception {
    expectUnauthorized(mockMvc.perform(get(url)));

    verifyNoInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should allow POST /api/v1/auth/login without a token and without CSRF")
  void shouldAllowLoginWithoutTokenAndWithoutCsrf() throws Exception {
    MvcResult result = mockMvc.perform(post(LOGIN_URL))
        .andReturn();

    assertEquals(404, result.getResponse().getStatus());

    verifyNoInteractions(userDetailsService);
  }

  @ParameterizedTest(name = "Authorization: {0}")
  @ValueSource(strings = {
      "Bearer invalid-token",
      "Bearer a.b.c",
      "Bearer ",
      "Bearer    "
  })
  @DisplayName("Should allow login even with an invalid token in the header")
  void shouldAllowLoginWithInvalidToken(String authorization) throws Exception {
    MvcResult result = mockMvc.perform(post(LOGIN_URL)
            .header(HttpHeaders.AUTHORIZATION, authorization))
        .andReturn();

    assertEquals(404, result.getResponse().getStatus());

    verifyNoInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should allow login with an expired token in the header")
  void shouldAllowLoginWithExpiredToken() throws Exception {
    String token = serviceOf(SECRET, -60, jwtIssuer)
        .generateToken(createUser(Role.EMPLOYEE));

    MvcResult result = mockMvc.perform(post(LOGIN_URL)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andReturn();

    assertEquals(404, result.getResponse().getStatus());

    verifyNoInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should not load the user on login even with a valid token")
  void shouldNotLoadUserOnLoginWithValidToken() throws Exception {
    MvcResult result = mockMvc.perform(post(LOGIN_URL)
            .header(
                HttpHeaders.AUTHORIZATION,
                bearer(createUser(Role.EMPLOYEE))
            ))
        .andReturn();

    assertEquals(404, result.getResponse().getStatus());

    verifyNoInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should protect other HTTP methods on the login path")
  void shouldProtectOnlyPostOnLogin() throws Exception {
    expectUnauthorized(mockMvc.perform(get(LOGIN_URL)));

    verifyNoInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should require authentication on other auth routes")
  void shouldProtectOtherAuthRoutes() throws Exception {
    expectUnauthorized(mockMvc.perform(post(AUTH_PROBE_URL)));

    verifyNoInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should reject an invalid token on other auth routes")
  void shouldRejectInvalidTokenOnOtherAuthRoutes() throws Exception {
    expectUnauthorized(mockMvc.perform(post(AUTH_PROBE_URL)
        .header(HttpHeaders.AUTHORIZATION, "Bearer invalid-token")));

    verifyNoInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should allow EMPLOYEE on the account transaction history route")
  void shouldAllowEmployeeOnAccountTransactionHistory() throws Exception {
    User employee = createUser(Role.EMPLOYEE);

    when(userDetailsService.loadUserByUsername(USERNAME))
        .thenReturn(employee);

    mockMvc.perform(get(ACCOUNT_TRANSACTIONS_URL)
            .header(HttpHeaders.AUTHORIZATION, bearer(employee)))
        .andExpect(status().isOk())
        .andExpect(content().string(USERNAME));

    verify(userDetailsService).loadUserByUsername(USERNAME);
  }

  @Test
  @DisplayName("Should return 401 on the account transaction history route without a token")
  void shouldReturn401OnAccountTransactionHistoryWithoutToken() throws Exception {
    expectUnauthorized(mockMvc.perform(get(ACCOUNT_TRANSACTIONS_URL)));

    verifyNoInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should allow AUDITOR on the audit events route")
  void shouldAllowAuditorOnAuditEventsRoute() throws Exception {
    User auditor = createUser(Role.AUDITOR);

    when(userDetailsService.loadUserByUsername(USERNAME))
        .thenReturn(auditor);

    mockMvc.perform(get(AUDIT_EVENTS_URL)
            .header(HttpHeaders.AUTHORIZATION, bearer(auditor)))
        .andExpect(status().isOk())
        .andExpect(content().string("audit-events"));

    verify(userDetailsService).loadUserByUsername(USERNAME);
  }

  @ParameterizedTest(name = "Should allow {0} to access their own profile")
  @ValueSource(strings = {
      "ADMIN",
      "EMPLOYEE",
      "AUDITOR"
  })
  @DisplayName("Should allow every authenticated role to access the current user profile")
  void shouldAllowEveryAuthenticatedRoleToAccessCurrentUserProfile(
      String role
  ) throws Exception {
    User user = createUser(Role.valueOf(role));

    when(userDetailsService.loadUserByUsername(USERNAME))
        .thenReturn(user);

    mockMvc.perform(get(CURRENT_USER_URL)
            .header(HttpHeaders.AUTHORIZATION, bearer(user)))
        .andExpect(status().isOk())
        .andExpect(content().string(USERNAME));

    verify(userDetailsService).loadUserByUsername(USERNAME);
    verifyNoMoreInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should return 401 when accessing the current user profile without a token")
  void shouldReturn401WithoutToken() throws Exception {
    expectUnauthorized(mockMvc.perform(get(CURRENT_USER_URL)));

    verifyNoInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should deny non-ADMIN users on other HTTP methods of the current user path")
  void shouldDenyNonAdminOnOtherHttpMethods() throws Exception {
    User employee = createUser(Role.EMPLOYEE);

    when(userDetailsService.loadUserByUsername(USERNAME))
        .thenReturn(employee);

    mockMvc.perform(post(CURRENT_USER_URL)
            .header(HttpHeaders.AUTHORIZATION, bearer(employee)))
        .andExpect(status().isForbidden());

    verify(userDetailsService).loadUserByUsername(USERNAME);
    verifyNoMoreInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should return 401 as JSON without a token")
  void shouldReturn401WithoutTokenOnPasswordRoute() throws Exception {
    expectUnauthorized(mockMvc.perform(patch(PASSWORD_URL)));

    verifyNoInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should return 401 with an invalid token")
  void shouldReturn401WithInvalidTokenOnPasswordRoute() throws Exception {
    expectUnauthorized(mockMvc.perform(patch(PASSWORD_URL)
        .header(HttpHeaders.AUTHORIZATION, "Bearer invalid-token")));

    verifyNoInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should allow an authenticated EMPLOYEE, without requiring CSRF")
  void shouldAllowAuthenticatedEmployeeOnPasswordRoute() throws Exception {
    User employee = createUser(Role.EMPLOYEE);

    when(userDetailsService.loadUserByUsername(USERNAME))
        .thenReturn(employee);

    mockMvc.perform(patch(PASSWORD_URL)
            .header(HttpHeaders.AUTHORIZATION, bearer(employee)))
        .andExpect(status().isOk())
        .andExpect(content().string("password-probe"));
  }

  @Test
  @DisplayName("Should return 403 as JSON for EMPLOYEE on metrics")
  void shouldReturn403JsonForEmployeeOnActuatorMetrics() throws Exception {
    User employee = createUser(Role.EMPLOYEE);

    when(userDetailsService.loadUserByUsername(USERNAME))
        .thenReturn(employee);

    mockMvc.perform(get("/actuator/metrics")
            .header(HttpHeaders.AUTHORIZATION, bearer(employee)))
        .andExpect(status().isForbidden())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.status").value(403))
        .andExpect(jsonPath("$.message").value(ApiErrorMessages.ACCESS_DENIED_RESOURCE))
        .andExpect(jsonPath("$.timestamp").exists());

    verify(userDetailsService).loadUserByUsername(USERNAME);
  }
}
