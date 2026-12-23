package com.lcsalvess.dovaryn.integration.security.config;

import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.USERNAME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.integration.security.config.support.AbstractSecurityConfigWebMvcTest;
import com.lcsalvess.dovaryn.support.security.PasswordTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

@DisplayName("Authentication beans")
@ActiveProfiles("test")
class AuthenticationBeansTests extends AbstractSecurityConfigWebMvcTest {

  @Test
  @DisplayName("Should use BCrypt as the PasswordEncoder")
  void shouldUseBcryptPasswordEncoder() {
    assertInstanceOf(BCryptPasswordEncoder.class, passwordEncoder);

    final String hash = passwordEncoder.encode(testPassword);
    final String wrongPassword = PasswordTestSupport.newValidPassword();

    assertTrue(hash.startsWith("$2"), "The hash must be in BCrypt format");
    assertNotEquals(testPassword, hash);
    assertTrue(passwordEncoder.matches(testPassword, hash));
    assertFalse(passwordEncoder.matches(wrongPassword, hash));
    assertNotEquals(
        hash,
        passwordEncoder.encode(testPassword),
        "The salt must vary on each hash"
    );
  }

  @Test
  @DisplayName("Should authenticate with valid credentials")
  void shouldAuthenticateWithValidCredentials() {
    User user = createUserWithEncodedPassword();
    when(userDetailsService.loadUserByUsername(USERNAME)).thenReturn(user);

    Authentication result = authenticationManager.authenticate(
        UsernamePasswordAuthenticationToken.unauthenticated(
            USERNAME,
            testPassword
        )
    );

    assertTrue(result.isAuthenticated());
    assertSame(user, result.getPrincipal());
    assertEquals(USERNAME, result.getName());
  }

  @Test
  @DisplayName("Should reject a wrong password")
  void shouldRejectWrongPassword() {
    final String wrongPassword = PasswordTestSupport.newValidPassword();

    when(userDetailsService.loadUserByUsername(USERNAME))
        .thenReturn(createUserWithEncodedPassword());

    assertThrows(BadCredentialsException.class, () ->
        authenticationManager.authenticate(
            UsernamePasswordAuthenticationToken.unauthenticated(
                USERNAME,
                wrongPassword
            )
        ));
  }

  @Test
  @DisplayName("Should treat an unknown user as bad credentials")
  void shouldTreatUnknownUserAsBadCredentials() {
    when(userDetailsService.loadUserByUsername(anyString()))
        .thenThrow(new UsernameNotFoundException("Usuário ou senha inválidos."));

    assertThrows(BadCredentialsException.class, () ->
        authenticationManager.authenticate(
            UsernamePasswordAuthenticationToken.unauthenticated(
                "nonexistent",
                testPassword
            )
        ));
  }

  @Test
  @DisplayName(
      "Should report a database failure as "
          + "InternalAuthenticationServiceException, not as invalid credentials"
  )
  void shouldWrapDatabaseFailureAsInternalAuthenticationServiceException() {
    when(userDetailsService.loadUserByUsername(USERNAME))
        .thenThrow(new DataAccessResourceFailureException("db down"));

    InternalAuthenticationServiceException exception = assertThrows(
        InternalAuthenticationServiceException.class,
        () -> authenticationManager.authenticate(
            UsernamePasswordAuthenticationToken.unauthenticated(
                USERNAME,
                testPassword
            )
        )
    );

    assertInstanceOf(DataAccessResourceFailureException.class, exception.getCause());
  }

  @Test
  @DisplayName("Should reject an inactive user even with the correct password")
  void shouldRejectDisabledUserEvenWithCorrectPassword() {
    User user = createUserWithEncodedPassword();
    user.deactivate();

    assertFalse(user.isEnabled());

    when(userDetailsService.loadUserByUsername(USERNAME))
        .thenReturn(user);

    assertThrows(DisabledException.class, () ->
        authenticationManager.authenticate(
            UsernamePasswordAuthenticationToken.unauthenticated(
                USERNAME,
                testPassword
            )
        ));

    verify(userDetailsService).loadUserByUsername(USERNAME);
  }
}
