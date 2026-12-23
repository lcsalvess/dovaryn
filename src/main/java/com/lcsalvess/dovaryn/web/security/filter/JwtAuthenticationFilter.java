package com.lcsalvess.dovaryn.web.security.filter;

import com.lcsalvess.dovaryn.api.ApiRouteCatalog;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.service.security.authentication.CustomUserDetailsService;
import com.lcsalvess.dovaryn.service.security.jwt.JwtClaims;
import com.lcsalvess.dovaryn.service.security.jwt.JwtService;
import com.lcsalvess.dovaryn.web.audit.request.AuditRequestAttributes;
import com.lcsalvess.dovaryn.web.security.handler.RestAuthenticationEntryPoint;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates HTTP requests using JWT bearer tokens.
 *
 * <p>Validates token signatures, expiration, issuer, and token version,
 * loads the associated user, and establishes the Spring Security context.
 *
 * <p>Delegates authentication failures and infrastructure errors to the
 * configured authentication entry point.
 */
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

  private static final Logger log =
      LoggerFactory.getLogger(JwtAuthenticationFilter.class);

  private static final String BEARER_PREFIX = "Bearer ";

  /**
   * The only route excluded by this filter: it must match the route permitted
   * by {@code permitAll} in {@code SecurityConfig}. This ensures that an
   * expired token resent with a login request does not prevent new
   * authentication, while all other authentication endpoints continue to
   * pass through the filter.
   */
  private static final PathPatternRequestMatcher LOGIN_REQUEST_MATCHER =
      PathPatternRequestMatcher.withDefaults()
          .matcher(HttpMethod.POST, ApiRouteCatalog.AUTH_LOGIN_PATH);

  private final JwtService jwtService;
  private final CustomUserDetailsService userDetailsService;
  private final RestAuthenticationEntryPoint authenticationEntryPoint;

  public JwtAuthenticationFilter(
      JwtService jwtService,
      CustomUserDetailsService userDetailsService,
      RestAuthenticationEntryPoint authenticationEntryPoint
  ) {
    this.jwtService = jwtService;
    this.userDetailsService = userDetailsService;
    this.authenticationEntryPoint = authenticationEntryPoint;
  }

  @Override
  protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
    return LOGIN_REQUEST_MATCHER.matches(request);
  }

  @Override
  protected void doFilterInternal(
      @NonNull HttpServletRequest request,
      @NonNull HttpServletResponse response,
      @NonNull FilterChain filterChain
  ) throws ServletException, IOException {

    String authHeader = request.getHeader("Authorization");

    if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
      filterChain.doFilter(request, response);
      return;
    }

    String jwt = authHeader.substring(BEARER_PREFIX.length()).trim();

    // "Bearer" without a token is equivalent to missing credentials:
    // the request proceeds unauthenticated, and protected routes respond
    // with 401 as usual.
    if (jwt.isEmpty()) {
      filterChain.doFilter(request, response);
      return;
    }

    try {
      JwtClaims claims = jwtService.parse(jwt);

      UserDetails userDetails =
          userDetailsService.loadUserByUsername(claims.username());

      if (!userDetails.isEnabled()) {
        authenticationEntryPoint.commence(
            request,
            response,
            new DisabledException("User is disabled")
        );
        return;
      }

      // A token issued before the most recent password change is no
      // longer valid.
      if (!(userDetails instanceof User user)
          || user.getTokenVersion() != claims.tokenVersion()) {
        authenticationEntryPoint.commence(
            request,
            response,
            new BadCredentialsException("Invalid authentication")
        );
        return;
      }

      UsernamePasswordAuthenticationToken authentication =
          new UsernamePasswordAuthenticationToken(
              userDetails,
              null,
              userDetails.getAuthorities()
          );

      SecurityContextHolder.getContext()
          .setAuthentication(authentication);

      // The audit filter runs outside the security filter chain, after
      // the SecurityContext has already been cleared: the actor is
      // therefore carried through the request.
      request.setAttribute(
          AuditRequestAttributes.AUTHENTICATED_USER,
          userDetails
      );

    } catch (JwtException | UsernameNotFoundException exception) {
      authenticationEntryPoint.commence(
          request,
          response,
          new BadCredentialsException("Invalid authentication")
      );
      return;
    } catch (DataAccessException | TransactionException exception) {
      // An infrastructure failure is not an invalid credential: returning
      // 401 would cause the client to discard a valid token and
      // unnecessarily reauthenticate.
      log.error(
          "Could not load the user while authenticating the request. "
              + "exceptionType={}",
          exception.getClass().getSimpleName()
      );

      authenticationEntryPoint.commenceServiceUnavailable(response);
      return;
    }

    filterChain.doFilter(request, response);
  }
}
