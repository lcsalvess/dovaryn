package com.lcsalvess.dovaryn.integration.security.config;

import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.CORRELATION_ID_HEADER;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.POST_PROTECTED_URL;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.PROTECTED_URL;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.USERNAME;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.integration.security.config.support.AbstractSecurityConfigWebMvcTest;
import com.lcsalvess.dovaryn.web.filter.CorrelationIdFilter;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.CannotCreateTransactionException;

@DisplayName("Security filter chain")
@ActiveProfiles("test")
class FilterChainTests extends AbstractSecurityConfigWebMvcTest {

  @Test
  @DisplayName("Should not require a CSRF token on authenticated POST requests")
  void shouldNotRequireCsrfTokenForAuthenticatedPost() throws Exception {
    User user = createUser(Role.EMPLOYEE);
    when(userDetailsService.loadUserByUsername(USERNAME)).thenReturn(user);

    mockMvc.perform(post(POST_PROTECTED_URL)
            .header(HttpHeaders.AUTHORIZATION, bearer(user)))
        .andExpect(status().isOk())
        .andExpect(content().string("created"));
  }

  @Test
  @DisplayName("Should be stateless: no session and no cookie")
  void shouldBeStateless() throws Exception {
    User user = createUser(Role.EMPLOYEE);
    when(userDetailsService.loadUserByUsername(USERNAME)).thenReturn(user);

    MvcResult result = mockMvc.perform(get(PROTECTED_URL)
            .header(HttpHeaders.AUTHORIZATION, bearer(user)))
        .andExpect(status().isOk())
        .andReturn();

    assertNull(result.getRequest().getSession(false), "No session should be created");
    assertNull(result.getResponse().getHeader(HttpHeaders.SET_COOKIE));
  }

  @Test
  @DisplayName("Should return 503 as JSON, not 401, when the database is unavailable")
  void shouldReturn503WhenDatabaseIsUnavailable() throws Exception {
    when(userDetailsService.loadUserByUsername(USERNAME))
        .thenThrow(new DataAccessResourceFailureException("Sensitive connection detail"));

    expectServiceUnavailable(mockMvc.perform(get(PROTECTED_URL)
        .header(HttpHeaders.AUTHORIZATION, bearer(createUser(Role.EMPLOYEE)))));

    verify(userDetailsService).loadUserByUsername(USERNAME);
  }

  @Test
  @DisplayName("Should return 503 as JSON when a transaction cannot be opened")
  void shouldReturn503WhenTransactionCannotBeCreated() throws Exception {
    when(userDetailsService.loadUserByUsername(USERNAME))
        .thenThrow(new CannotCreateTransactionException("Sensitive transaction detail"));

    expectServiceUnavailable(mockMvc.perform(get(PROTECTED_URL)
        .header(HttpHeaders.AUTHORIZATION, bearer(createUser(Role.EMPLOYEE)))));
  }

  @Test
  @DisplayName("Should not expose failure details in the response")
  void shouldNotExposeFailureDetails() throws Exception {
    when(userDetailsService.loadUserByUsername(USERNAME))
        .thenThrow(new DataAccessResourceFailureException("Sensitive connection detail"));

    mockMvc.perform(get(PROTECTED_URL)
            .header(HttpHeaders.AUTHORIZATION, bearer(createUser(Role.EMPLOYEE))))
        .andExpect(status().isServiceUnavailable())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(content().string(
            org.hamcrest.Matchers.not(
                org.hamcrest.Matchers.containsString("Sensitive connection detail")
            )
        ));
  }

  @Test
  @DisplayName("Should include the correlation ID in the 503 response")
  void shouldIncludeCorrelationIdOnServiceUnavailableResponse() throws Exception {
    String correlationId = UUID.randomUUID().toString();

    when(userDetailsService.loadUserByUsername(USERNAME))
        .thenThrow(new DataAccessResourceFailureException("db down"));

    MvcResult result = mockMvc.perform(get(PROTECTED_URL)
            .header(CORRELATION_ID_HEADER, correlationId)
            .header(HttpHeaders.AUTHORIZATION, bearer(createUser(Role.EMPLOYEE))))
        .andExpect(status().isServiceUnavailable())
        .andReturn();

    assertEquals(correlationId, result.getResponse().getHeader(CORRELATION_ID_HEADER));
  }

  @Test
  @DisplayName("Should generate the header when the request does not send it")
  void shouldGenerateCorrelationIdWhenMissing() throws Exception {
    MvcResult result = mockMvc.perform(post(PROTECTED_URL))
        .andExpect(status().isUnauthorized())
        .andReturn();

    String correlationId =
        result.getResponse().getHeader(CORRELATION_ID_HEADER);

    assertNotNull(correlationId);
    assertDoesNotThrow(() -> UUID.fromString(correlationId));
  }

  @Test
  @DisplayName("Should echo the received header when it is a valid UUID")
  void shouldEchoValidCorrelationId() throws Exception {
    String correlationId = UUID.randomUUID().toString();

    MvcResult result = mockMvc.perform(post(PROTECTED_URL)
            .header(CORRELATION_ID_HEADER, correlationId))
        .andExpect(status().isUnauthorized())
        .andReturn();

    assertEquals(
        correlationId,
        result.getResponse().getHeader(CORRELATION_ID_HEADER)
    );
  }

  @Test
  @DisplayName("Should also include the header in 401 responses")
  void shouldIncludeCorrelationIdOnUnauthorizedResponses() throws Exception {
    String correlationId = UUID.randomUUID().toString();

    MvcResult result = mockMvc.perform(get(PROTECTED_URL)
            .header(CORRELATION_ID_HEADER, correlationId))
        .andExpect(status().isUnauthorized())
        .andReturn();

    assertEquals(correlationId, result.getResponse().getHeader(CORRELATION_ID_HEADER));
  }

  @Test
  @DisplayName("Should include the header in responses where the JWT filter rejects the token")
  void shouldIncludeCorrelationIdWhenJwtFilterRejectsToken() throws Exception {
    String correlationId = UUID.randomUUID().toString();

    MvcResult result = mockMvc.perform(get(PROTECTED_URL)
            .header(CORRELATION_ID_HEADER, correlationId)
            .header(HttpHeaders.AUTHORIZATION, "Bearer invalid-token"))
        .andExpect(status().isUnauthorized())
        .andReturn();

    assertEquals(correlationId, result.getResponse().getHeader(CORRELATION_ID_HEADER));
  }

  @Test
  @DisplayName("Should keep the filter's automatic servlet registration disabled")
  void shouldKeepServletRegistrationDisabled() {
    assertFalse(correlationIdFilterRegistration.isEnabled());
    assertInstanceOf(CorrelationIdFilter.class, correlationIdFilterRegistration.getFilter());
  }
}
