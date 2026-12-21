package com.lcsalvess.dovaryn.unit.web.security.filter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.service.security.authentication.CustomUserDetailsService;
import com.lcsalvess.dovaryn.service.security.jwt.JwtClaims;
import com.lcsalvess.dovaryn.service.security.jwt.JwtService;
import com.lcsalvess.dovaryn.support.factory.UserTestFactory;
import com.lcsalvess.dovaryn.web.audit.request.AuditRequestAttributes;
import com.lcsalvess.dovaryn.web.security.filter.JwtAuthenticationFilter;
import com.lcsalvess.dovaryn.web.security.handler.RestAuthenticationEntryPoint;
import io.jsonwebtoken.MalformedJwtException;
import jakarta.servlet.FilterChain;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.transaction.TransactionSystemException;

@ExtendWith(MockitoExtension.class)
@DisplayName("JwtAuthenticationFilter")
class JwtAuthenticationFilterTests {

  private static final String TOKEN = "valid.jwt.token";
  private static final String AUTHORIZATION_HEADER = "Authorization";
  private static final String BEARER_TOKEN = "Bearer " + TOKEN;

  private static final String SENSITIVE_DATABASE_DETAILS =
      "Database connection failed at internal-db, port 5432, database banking";

  private static final String SENSITIVE_TRANSACTION_DETAILS =
      "Transaction rollback failed because of an internal database constraint";

  @Mock
  private JwtService jwtService;

  @Mock
  private CustomUserDetailsService userDetailsService;

  @Mock
  private RestAuthenticationEntryPoint authenticationEntryPoint;

  @Mock
  private FilterChain filterChain;

  private JwtAuthenticationFilter filter;

  private MockHttpServletRequest request;
  private MockHttpServletResponse response;

  private Logger logger;
  private Level previousLogLevel;
  private ListAppender<ILoggingEvent> logAppender;

  @BeforeEach
  void setUp() {
    SecurityContextHolder.clearContext();

    filter = new JwtAuthenticationFilter(
        jwtService,
        userDetailsService,
        authenticationEntryPoint
    );

    request = new MockHttpServletRequest();
    response = new MockHttpServletResponse();

    logger = (Logger) LoggerFactory.getLogger(
        JwtAuthenticationFilter.class
    );

    previousLogLevel = logger.getLevel();
    logger.setLevel(Level.ERROR);

    logAppender = new ListAppender<>();
    logAppender.setContext((LoggerContext) LoggerFactory.getILoggerFactory());
    logAppender.start();

    logger.addAppender(logAppender);
  }

  @AfterEach
  void tearDown() {
    logger.detachAppender(logAppender);
    logAppender.stop();
    logger.setLevel(previousLogLevel);

    SecurityContextHolder.clearContext();
  }

  @Nested
  @DisplayName("Request filtering")
  class RequestFilteringTests {

    @Test
    @DisplayName("Should continue the filter chain when the authorization header is missing")
    void shouldContinueFilterChainWhenAuthorizationHeaderIsMissing()
        throws Exception {

      filter.doFilter(request, response, filterChain);

      verify(filterChain).doFilter(request, response);

      verifyNoInteractions(
          jwtService,
          userDetailsService,
          authenticationEntryPoint
      );

      assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    @DisplayName("Should continue the filter chain when the authorization scheme is not Bearer")
    void shouldContinueFilterChainWhenAuthorizationSchemeIsNotBearer()
        throws Exception {

      request.addHeader(AUTHORIZATION_HEADER, "Basic dXNlcjpwYXNz");

      filter.doFilter(request, response, filterChain);

      verify(filterChain).doFilter(request, response);

      verifyNoInteractions(
          jwtService,
          userDetailsService,
          authenticationEntryPoint
      );

      assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    @DisplayName("Should continue the filter chain when the Bearer token is empty")
    void shouldContinueFilterChainWhenBearerTokenIsEmpty()
        throws Exception {

      request.addHeader(AUTHORIZATION_HEADER, "Bearer    ");

      filter.doFilter(request, response, filterChain);

      verify(filterChain).doFilter(request, response);

      verifyNoInteractions(
          jwtService,
          userDetailsService,
          authenticationEntryPoint
      );

      assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    @DisplayName("Should skip JWT authentication for the login endpoint")
    void shouldSkipFilterForLoginEndpoint() throws Exception {
      request = new MockHttpServletRequest(
          "POST",
          "/api/v1/auth/login"
      );
      request.addHeader(AUTHORIZATION_HEADER, BEARER_TOKEN);

      filter.doFilter(request, response, filterChain);

      verify(filterChain).doFilter(request, response);

      verifyNoInteractions(
          jwtService,
          userDetailsService,
          authenticationEntryPoint
      );

      assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    @DisplayName("Should not skip JWT authentication for GET requests to the login endpoint")
    void shouldNotSkipFilterForGetRequestToLoginEndpoint()
        throws Exception {

      request = new MockHttpServletRequest(
          "GET",
          "/api/v1/auth/login"
      );
      request.addHeader(AUTHORIZATION_HEADER, BEARER_TOKEN);

      doThrow(new MalformedJwtException("Invalid token"))
          .when(jwtService)
          .parse(TOKEN);

      filter.doFilter(request, response, filterChain);

      verify(jwtService).parse(TOKEN);

      verify(authenticationEntryPoint).commence(
          eq(request),
          eq(response),
          any(BadCredentialsException.class)
      );

      verify(filterChain, never()).doFilter(request, response);
    }
  }

  @Nested
  @DisplayName("Successful authentication")
  class SuccessfulAuthenticationTests {

    @Test
    @DisplayName("Should authenticate the user when the JWT and token version are valid")
    void shouldAuthenticateUserWhenTokenIsValid() throws Exception {
      User user = UserTestFactory.userBuilder().build();

      when(jwtService.parse(TOKEN))
          .thenReturn(
              new JwtClaims(user.getUsername(), user.getTokenVersion())
          );

      when(userDetailsService.loadUserByUsername(user.getUsername()))
          .thenReturn(user);

      request.addHeader(AUTHORIZATION_HEADER, BEARER_TOKEN);

      filter.doFilter(request, response, filterChain);

      verify(jwtService).parse(TOKEN);

      verify(userDetailsService).loadUserByUsername(user.getUsername());

      verify(filterChain).doFilter(request, response);

      Authentication authentication =
          SecurityContextHolder.getContext().getAuthentication();

      assertSame(user, authentication.getPrincipal());
      assertTrue(authentication.isAuthenticated());
      assertEquals(
          user.getAuthorities(),
          authentication.getAuthorities()
      );

      assertSame(
          user,
          request.getAttribute(
              AuditRequestAttributes.AUTHENTICATED_USER
          )
      );

      verifyNoInteractions(authenticationEntryPoint);
    }
  }

  @Nested
  @DisplayName("Authentication failures")
  class AuthenticationFailureTests {

    @Test
    @DisplayName("Should reject authentication when the user is disabled")
    void shouldRejectAuthenticationWhenUserIsDisabled()
        throws Exception {

      User user = UserTestFactory.userBuilder()
          .inactive()
          .build();

      when(jwtService.parse(TOKEN))
          .thenReturn(
              new JwtClaims(user.getUsername(), user.getTokenVersion())
          );

      when(userDetailsService.loadUserByUsername(user.getUsername()))
          .thenReturn(user);

      request.addHeader(AUTHORIZATION_HEADER, BEARER_TOKEN);

      filter.doFilter(request, response, filterChain);

      verify(authenticationEntryPoint).commence(
          eq(request),
          eq(response),
          any(DisabledException.class)
      );

      verify(filterChain, never()).doFilter(request, response);

      assertNull(SecurityContextHolder.getContext().getAuthentication());

      assertNull(
          request.getAttribute(
              AuditRequestAttributes.AUTHENTICATED_USER
          )
      );
    }

    @Test
    @DisplayName("Should reject authentication when UserDetails is not a User entity")
    void shouldRejectAuthenticationWhenUserDetailsIsNotUserEntity()
        throws Exception {

      UserDetails userDetails = org.mockito.Mockito.mock(UserDetails.class);

      when(userDetails.isEnabled()).thenReturn(true);

      when(jwtService.parse(TOKEN))
          .thenReturn(new JwtClaims("test-user", 0));

      when(userDetailsService.loadUserByUsername("test-user"))
          .thenReturn(userDetails);

      request.addHeader(AUTHORIZATION_HEADER, BEARER_TOKEN);

      filter.doFilter(request, response, filterChain);

      verify(authenticationEntryPoint).commence(
          eq(request),
          eq(response),
          any(BadCredentialsException.class)
      );

      verify(filterChain, never()).doFilter(request, response);

      assertNull(SecurityContextHolder.getContext().getAuthentication());

      assertNull(
          request.getAttribute(
              AuditRequestAttributes.AUTHENTICATED_USER
          )
      );
    }

    @Test
    @DisplayName("Should reject authentication when the token version does not match")
    void shouldRejectAuthenticationWhenTokenVersionDoesNotMatch()
        throws Exception {

      User user = UserTestFactory.userBuilder().build();

      user.changePassword("new-encoded-password");

      when(jwtService.parse(TOKEN))
          .thenReturn(new JwtClaims(user.getUsername(), 0));

      when(userDetailsService.loadUserByUsername(user.getUsername()))
          .thenReturn(user);

      request.addHeader(AUTHORIZATION_HEADER, BEARER_TOKEN);

      filter.doFilter(request, response, filterChain);

      verify(authenticationEntryPoint).commence(
          eq(request),
          eq(response),
          any(BadCredentialsException.class)
      );

      verify(filterChain, never()).doFilter(request, response);

      assertNull(SecurityContextHolder.getContext().getAuthentication());

      assertNull(
          request.getAttribute(
              AuditRequestAttributes.AUTHENTICATED_USER
          )
      );
    }

    @Test
    @DisplayName("Should reject authentication when JWT parsing fails")
    void shouldRejectAuthenticationWhenJwtParsingFails()
        throws Exception {

      doThrow(new MalformedJwtException("Malformed JWT"))
          .when(jwtService)
          .parse(TOKEN);

      request.addHeader(AUTHORIZATION_HEADER, BEARER_TOKEN);

      filter.doFilter(request, response, filterChain);

      verify(authenticationEntryPoint).commence(
          eq(request),
          eq(response),
          any(BadCredentialsException.class)
      );

      verifyNoInteractions(userDetailsService);

      verify(filterChain, never()).doFilter(request, response);

      assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    @DisplayName("Should reject authentication when the user does not exist")
    void shouldRejectAuthenticationWhenUserDoesNotExist()
        throws Exception {

      when(jwtService.parse(TOKEN))
          .thenReturn(new JwtClaims("non-existent-user", 0));

      when(userDetailsService.loadUserByUsername("non-existent-user"))
          .thenThrow(new UsernameNotFoundException("User not found"));

      request.addHeader(AUTHORIZATION_HEADER, BEARER_TOKEN);

      filter.doFilter(request, response, filterChain);

      verify(authenticationEntryPoint).commence(
          eq(request),
          eq(response),
          any(BadCredentialsException.class)
      );

      verify(filterChain, never()).doFilter(request, response);

      assertNull(SecurityContextHolder.getContext().getAuthentication());
    }
  }

  @Nested
  @DisplayName("Infrastructure failures")
  class InfrastructureFailureTests {

    @Test
    @DisplayName("Should return service unavailable when database access fails")
    void shouldReturnServiceUnavailableWhenDatabaseAccessFails()
        throws Exception {

      User user = UserTestFactory.userBuilder().build();

      when(jwtService.parse(TOKEN))
          .thenReturn(
              new JwtClaims(user.getUsername(), user.getTokenVersion())
          );

      when(userDetailsService.loadUserByUsername(user.getUsername()))
          .thenThrow(
              new DataAccessResourceFailureException(
                  SENSITIVE_DATABASE_DETAILS
              )
          );

      request.addHeader(AUTHORIZATION_HEADER, BEARER_TOKEN);

      filter.doFilter(request, response, filterChain);

      verify(authenticationEntryPoint).commenceServiceUnavailable(response);

      verify(authenticationEntryPoint, never()).commence(
          eq(request),
          eq(response),
          any()
      );

      verify(filterChain, never()).doFilter(request, response);

      assertNull(SecurityContextHolder.getContext().getAuthentication());

      assertSanitizedInfrastructureFailureLog(
          DataAccessResourceFailureException.class.getSimpleName(),
          SENSITIVE_DATABASE_DETAILS
      );
    }

    @Test
    @DisplayName("Should return service unavailable when a transaction fails")
    void shouldReturnServiceUnavailableWhenTransactionFails()
        throws Exception {

      doThrow(
          new TransactionSystemException(SENSITIVE_TRANSACTION_DETAILS)
      )
          .when(jwtService)
          .parse(TOKEN);

      request.addHeader(AUTHORIZATION_HEADER, BEARER_TOKEN);

      filter.doFilter(request, response, filterChain);

      verify(authenticationEntryPoint).commenceServiceUnavailable(response);

      verify(authenticationEntryPoint, never()).commence(
          eq(request),
          eq(response),
          any()
      );

      verifyNoInteractions(userDetailsService);

      verify(filterChain, never()).doFilter(request, response);

      assertNull(SecurityContextHolder.getContext().getAuthentication());

      assertSanitizedInfrastructureFailureLog(
          TransactionSystemException.class.getSimpleName(),
          SENSITIVE_TRANSACTION_DETAILS
      );
    }
  }

  private void assertSanitizedInfrastructureFailureLog(
      String expectedExceptionType,
      String sensitiveDetails
  ) {
    final ILoggingEvent event = lastErrorEvent();
    final String message = event.getFormattedMessage();

    assertTrue(
        message.contains(
            "Could not load the user while authenticating the request."
        )
    );
    assertTrue(
        message.contains("exceptionType=" + expectedExceptionType)
    );
    assertFalse(message.contains(sensitiveDetails));
    assertNull(event.getThrowableProxy());
  }

  private ILoggingEvent lastErrorEvent() {
    List<ILoggingEvent> errorEvents = logAppender.list.stream()
        .filter(event -> event.getLevel().equals(Level.ERROR))
        .toList();

    assertEquals(1, errorEvents.size());

    return errorEvents.getFirst();
  }
}
