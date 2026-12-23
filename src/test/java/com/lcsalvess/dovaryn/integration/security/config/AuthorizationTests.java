package com.lcsalvess.dovaryn.integration.security.config;

import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.ADMIN_URL;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.AUTH_PROBE_URL;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.PROTECTED_URL;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.USERNAME;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.integration.security.config.support.AbstractSecurityConfigWebMvcTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;

@DisplayName("Authorization")
@ActiveProfiles("test")
class AuthorizationTests extends AbstractSecurityConfigWebMvcTest {

  @Test
  @DisplayName("Should authenticate the token user and expose it to the application")
  void shouldAuthenticateTokenUser() throws Exception {
    User user = createUser(Role.EMPLOYEE);
    when(userDetailsService.loadUserByUsername(USERNAME)).thenReturn(user);

    mockMvc.perform(get(PROTECTED_URL)
            .header(HttpHeaders.AUTHORIZATION, bearer(user)))
        .andExpect(status().isOk())
        .andExpect(content().string(USERNAME));

    verify(userDetailsService).loadUserByUsername(USERNAME);
    verifyNoMoreInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should deny an auth route without an explicit rule, even with a valid token")
  void shouldDenyUnmatchedAuthRouteForAuthenticatedTokenUser() throws Exception {
    User user = createUser(Role.EMPLOYEE);
    when(userDetailsService.loadUserByUsername(USERNAME)).thenReturn(user);

    mockMvc.perform(post(AUTH_PROBE_URL)
            .header(HttpHeaders.AUTHORIZATION, bearer(user)))
        .andExpect(status().isForbidden());

    verify(userDetailsService).loadUserByUsername(USERNAME);
  }

  @Test
  @DisplayName("Should allow ADMIN on an admin-only route")
  void shouldAllowAdminOnAdminRoute() throws Exception {
    User admin = createUser(Role.ADMIN);
    when(userDetailsService.loadUserByUsername(USERNAME)).thenReturn(admin);

    mockMvc.perform(get(ADMIN_URL)
            .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
        .andExpect(status().isOk())
        .andExpect(content().string("admin"));
  }

  @Test
  @DisplayName("Should return 403 for EMPLOYEE on an admin-only route")
  void shouldForbidEmployeeOnAdminRoute() throws Exception {
    User employee = createUser(Role.EMPLOYEE);
    when(userDetailsService.loadUserByUsername(USERNAME)).thenReturn(employee);

    mockMvc.perform(get(ADMIN_URL)
            .header(HttpHeaders.AUTHORIZATION, bearer(employee)))
        .andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("Should return 401, not 403, for an anonymous user on an admin-only route")
  void shouldReturn401ForAnonymousOnAdminRoute() throws Exception {
    expectUnauthorized(mockMvc.perform(get(ADMIN_URL)));
  }
}
