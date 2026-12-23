package com.lcsalvess.dovaryn.integration.security.config;

import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.OTHER_SECRET;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.PROTECTED_URL;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.SECRET;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.USERNAME;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.integration.security.config.support.AbstractSecurityConfigWebMvcTest;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import java.time.Instant;
import java.util.Date;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;

@DisplayName("JWT authentication")
@ActiveProfiles("test")
class AuthenticationTests extends AbstractSecurityConfigWebMvcTest {

  @Test
  @DisplayName("Should return 401 as JSON when there is no token")
  void shouldReturn401WhenTokenIsMissing() throws Exception {
    expectUnauthorized(mockMvc.perform(get(PROTECTED_URL)));

    verifyNoInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should ignore authorization schemes other than Bearer")
  void shouldIgnoreNonBearerAuthorizationSchemes() throws Exception {
    expectUnauthorized(mockMvc.perform(get(PROTECTED_URL)
        .header(HttpHeaders.AUTHORIZATION, "Basic dXN1YXJpbzpzZW5oYQ==")));

    verifyNoInteractions(userDetailsService);
  }

  @ParameterizedTest(name = "Authorization: {0}")
  @ValueSource(strings = {
      "Bearer invalid-token",
      "Bearer a.b.c",
      "Bearer abc.def"
  })
  @DisplayName("Should return 401 as JSON for a malformed token")
  void shouldReturn401ForMalformedToken(String authorization) throws Exception {
    expectUnauthorized(mockMvc.perform(get(PROTECTED_URL)
        .header(HttpHeaders.AUTHORIZATION, authorization)));

    verifyNoInteractions(userDetailsService);
  }

  @ParameterizedTest(name = "Authorization: \"{0}\"")
  @ValueSource(strings = {
      "Bearer ",
      "Bearer    "
  })
  @DisplayName("Should return 401 as JSON when the Bearer scheme has no token")
  void shouldReturn401WhenBearerHasNoToken(String authorization) throws Exception {
    expectUnauthorized(mockMvc.perform(get(PROTECTED_URL)
        .header(HttpHeaders.AUTHORIZATION, authorization)));

    verifyNoInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should return 401 for an expired token")
  void shouldReturn401ForExpiredToken() throws Exception {
    String token = serviceOf(SECRET, -60, jwtIssuer)
        .generateToken(createUser(Role.EMPLOYEE));

    expectUnauthorized(mockMvc.perform(get(PROTECTED_URL)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)));

    verifyNoInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should return 401 for a token signed with another key")
  void shouldReturn401ForTokenSignedWithAnotherKey() throws Exception {
    String token = serviceOf(OTHER_SECRET, 3600, jwtIssuer)
        .generateToken(createUser(Role.EMPLOYEE));

    expectUnauthorized(mockMvc.perform(get(PROTECTED_URL)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)));

    verifyNoInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should return 401 for a token with a different issuer")
  void shouldReturn401ForTokenWithDifferentIssuer() throws Exception {
    String token = serviceOf(SECRET, 3600, "another-issuer")
        .generateToken(createUser(Role.EMPLOYEE));

    expectUnauthorized(mockMvc.perform(get(PROTECTED_URL)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)));

    verifyNoInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should return 401 when the token user no longer exists")
  void shouldReturn401WhenTokenUserNoLongerExists() throws Exception {
    when(userDetailsService.loadUserByUsername(USERNAME))
        .thenThrow(new UsernameNotFoundException("Usuário ou senha inválidos."));

    expectUnauthorized(mockMvc.perform(get(PROTECTED_URL)
        .header(HttpHeaders.AUTHORIZATION, bearer(createUser(Role.EMPLOYEE)))));

    verify(userDetailsService).loadUserByUsername(USERNAME);
  }

  @Test
  @DisplayName("Should return 401 when the token user is inactive")
  void shouldReturn401WhenTokenUserIsDisabled() throws Exception {
    User user = createUser(Role.EMPLOYEE);
    user.deactivate();

    when(userDetailsService.loadUserByUsername(USERNAME)).thenReturn(user);

    expectUnauthorized(mockMvc.perform(get(PROTECTED_URL)
        .header(HttpHeaders.AUTHORIZATION, bearer(user))));

    verify(userDetailsService).loadUserByUsername(USERNAME);
  }

  @Test
  @DisplayName("Should return 401 for a token issued before the password change")
  void shouldReturn401ForTokenIssuedBeforePasswordChange() throws Exception {
    User user = createUser(Role.EMPLOYEE);
    String tokenBeforeChange = bearer(user);

    user.changePassword("new-hash");
    when(userDetailsService.loadUserByUsername(USERNAME)).thenReturn(user);

    expectUnauthorized(mockMvc.perform(get(PROTECTED_URL)
        .header(HttpHeaders.AUTHORIZATION, tokenBeforeChange)));
  }

  @Test
  @DisplayName("Should accept a token issued after the password change")
  void shouldAcceptTokenIssuedAfterPasswordChange() throws Exception {
    User user = createUser(Role.EMPLOYEE);

    user.changePassword("new-hash");
    when(userDetailsService.loadUserByUsername(USERNAME)).thenReturn(user);

    mockMvc.perform(get(PROTECTED_URL)
            .header(HttpHeaders.AUTHORIZATION, bearer(user)))
        .andExpect(MockMvcResultMatchers.status().isOk())
        .andExpect(MockMvcResultMatchers.content().string(USERNAME));
  }

  @Test
  @DisplayName("Should return 401 for a token without the version claim")
  void shouldReturn401ForTokenWithoutVersionClaim() throws Exception {
    expectUnauthorized(mockMvc.perform(get(PROTECTED_URL)
        .header(
            HttpHeaders.AUTHORIZATION,
            "Bearer " + tokenWithoutVersion()
        )));

    verifyNoInteractions(userDetailsService);
  }

  @Test
  @DisplayName("Should return 401 for a token with an invalid tv claim")
  void shouldReturn401ForTokenWithInvalidVersionClaim() throws Exception {
    String token = Jwts.builder()
        .subject(USERNAME)
        .issuer(jwtIssuer)
        .issuedAt(Date.from(Instant.now()))
        .expiration(Date.from(Instant.now().plusSeconds(3600)))
        .claim("tv", "invalid")
        .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(SECRET)))
        .compact();

    expectUnauthorized(mockMvc.perform(get(PROTECTED_URL)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)));

    verifyNoInteractions(userDetailsService);
  }
}
