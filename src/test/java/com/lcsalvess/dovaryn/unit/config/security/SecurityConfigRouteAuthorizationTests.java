package com.lcsalvess.dovaryn.unit.config.security;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lcsalvess.dovaryn.api.ApiRouteCatalog;
import com.lcsalvess.dovaryn.config.security.JwtServiceConfiguration;
import com.lcsalvess.dovaryn.config.security.SecurityConfig;
import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.properties.security.JwtProperties;
import com.lcsalvess.dovaryn.service.security.authentication.CustomUserDetailsService;
import com.lcsalvess.dovaryn.service.security.jwt.JwtService;
import com.lcsalvess.dovaryn.support.config.ExceptionHandlersConfig;
import com.lcsalvess.dovaryn.support.factory.UserTestFactory;
import com.lcsalvess.dovaryn.web.security.handler.RestAccessDeniedHandler;
import com.lcsalvess.dovaryn.web.security.handler.RestAuthenticationEntryPoint;
import com.lcsalvess.support.security.SecurityProbeController;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;

/**
 * Tests the authorization matrix configured by {@link SecurityConfig}.
 *
 * <p>Uses the real Spring Security filter chain and JWT authentication.
 * Only the user details service is replaced with a mock. Each rule below
 * declares the roles allowed on a group of routes; every other role is
 * expected to be forbidden, and anonymous requests unauthorized.
 */
@WebMvcTest(controllers = SecurityProbeController.class)
@EnableWebSecurity
@EnableConfigurationProperties(JwtProperties.class)
@Import({
    SecurityConfig.class,
    JwtServiceConfiguration.class,
    RestAuthenticationEntryPoint.class,
    RestAccessDeniedHandler.class,
    ExceptionHandlersConfig.class,
    SecurityProbeController.class
})
@ActiveProfiles("test")
@TestPropertySource(properties = {
    "spring.flyway.enabled=false",

    "springdoc.api-docs.enabled=true",
    "springdoc.swagger-ui.enabled=true",

    "core.security.jwt.secret=" + SecurityConfigRouteAuthorizationTests.SECRET,
    "core.security.jwt.expiration=3600"
})
@DisplayName("Security route authorization")
class SecurityConfigRouteAuthorizationTests {

  static final String SECRET =
      "dW1hLWNoYXZlLXNlY3JldGEtY29tLXBlbG8tbWVub3MtMzItYnl0ZXM=";

  private static final String USERNAME = "security.route.test";

  private static final String ADMIN_PROBE_PATH =
      ApiRouteCatalog.USERS_PATH + "/security-probe";

  private static final String UNLISTED_PATH =
      ApiRouteCatalog.API_BASE_PATH + "/unlisted-probe";

  private static final Set<Role> ALL_ROLES = EnumSet.allOf(Role.class);
  private static final Set<Role> NO_ROLES = Set.of();

  /** Routes that require authentication, with the roles allowed on them. */
  private static final List<Rule> PROTECTED_RULES = List.of(
      rule(Set.of(Role.EMPLOYEE),
          route("POST", ApiRouteCatalog.CLIENTS_PATH),
          route("GET", ApiRouteCatalog.CLIENTS_PATH),
          route("GET", ApiRouteCatalog.CLIENTS_PATH + "/probe"),
          route("PATCH", ApiRouteCatalog.CLIENTS_PATH + "/probe"),
          route("POST", ApiRouteCatalog.ACCOUNTS_PATH),
          route("GET", ApiRouteCatalog.ACCOUNTS_PATH),
          route(
              "GET",
              ApiRouteCatalog.ACCOUNTS_PATH + "/probe/transactions"
          ),
          route("PATCH", ApiRouteCatalog.ACCOUNTS_PATH + "/probe"),
          route("POST", ApiRouteCatalog.TRANSACTION_DEPOSITS_PATH),
          route("POST", ApiRouteCatalog.TRANSACTION_WITHDRAWALS_PATH),
          route("POST", ApiRouteCatalog.TRANSACTION_TRANSFERS_PATH),
          route("GET", ApiRouteCatalog.TRANSACTIONS_PATH),
          route("GET", ApiRouteCatalog.TRANSACTIONS_PATH + "/probe")
      ),
      rule(Set.of(Role.AUDITOR),
          route("GET", ApiRouteCatalog.AUDIT_EVENTS_PATH),
          route("GET", ApiRouteCatalog.AUDIT_EVENTS_PATH + "/probe")
      ),
      rule(Set.of(Role.ADMIN),
          route("GET", ApiRouteCatalog.USERS_PATH),
          route("GET", ADMIN_PROBE_PATH),
          route("GET", ApiRouteCatalog.ACTUATOR_METRICS_PATH),
          route("GET", ApiRouteCatalog.ACTUATOR_METRICS_PATH + "/probe")
      ),
      rule(Set.of(Role.EMPLOYEE, Role.ADMIN),
          route("GET", ApiRouteCatalog.ACTUATOR_HEALTH_PATH),
          route("GET", ApiRouteCatalog.ACTUATOR_INFO_PATH)
      ),
      rule(ALL_ROLES,
          route("POST", ApiRouteCatalog.AUTH_LOGOUT_PATH),
          route("PATCH", ApiRouteCatalog.AUTH_PASSWORD_PATH),
          route("GET", ApiRouteCatalog.USERS_ME_PATH)
      ),
      // Anything not explicitly authorized is denied, and OpenAPI
      // documentation is never exposed outside the local profile.
      rule(NO_ROLES,
          route("GET", UNLISTED_PATH),
          route("GET", ApiRouteCatalog.SWAGGER_UI_HTML_PATH),
          route("GET", ApiRouteCatalog.API_DOCS_PATH)
      )
  );

  private static final List<Route> PUBLIC_ROUTES = List.of(
      route("GET", ApiRouteCatalog.ACTUATOR_HEALTH_LIVENESS_PATH),
      route("GET", ApiRouteCatalog.ACTUATOR_HEALTH_READINESS_PATH)
  );

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private JwtService jwtService;

  @MockitoBean
  private CustomUserDetailsService userDetailsService;

  @ParameterizedTest(name = "{0} {1} {2}")
  @MethodSource("allowedCases")
  @DisplayName("Should allow authorized roles")
  void shouldAllowAuthorizedRoles(
      Role role,
      String method,
      String path
  ) throws Exception {
    performAs(role, method, path, status().isOk());
  }

  @ParameterizedTest(name = "{0} {1} {2}")
  @MethodSource("forbiddenCases")
  @DisplayName("Should deny unauthorized roles")
  void shouldDenyUnauthorizedRoles(
      Role role,
      String method,
      String path
  ) throws Exception {
    performAs(role, method, path, status().isForbidden());
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("protectedRoutes")
  @DisplayName("Should require authentication on protected routes")
  void shouldRequireAuthentication(
      String method,
      String path
  ) throws Exception {
    mockMvc.perform(request(HttpMethod.valueOf(method), path))
        .andExpect(status().isUnauthorized());
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("publicRoutes")
  @DisplayName("Should permit anonymous access on public routes")
  void shouldPermitAnonymousOnPublicRoutes(
      String method,
      String path
  ) throws Exception {
    mockMvc.perform(request(HttpMethod.valueOf(method), path))
        .andExpect(status().isOk());
  }

  static Stream<Arguments> allowedCases() {
    return PROTECTED_RULES.stream().flatMap(rule ->
        rule.allowedRoles().stream().flatMap(role ->
            rule.routes().stream().map(route ->
                Arguments.of(role, route.method(), route.path()))));
  }

  static Stream<Arguments> forbiddenCases() {
    return PROTECTED_RULES.stream().flatMap(rule ->
        Arrays.stream(Role.values())
            .filter(role -> !rule.allowedRoles().contains(role))
            .flatMap(role ->
                rule.routes().stream().map(route ->
                    Arguments.of(role, route.method(), route.path()))));
  }

  static Stream<Arguments> protectedRoutes() {
    return PROTECTED_RULES.stream().flatMap(rule ->
        rule.routes().stream().map(route ->
            Arguments.of(route.method(), route.path())));
  }

  static Stream<Arguments> publicRoutes() {
    return PUBLIC_ROUTES.stream().map(route ->
        Arguments.of(route.method(), route.path()));
  }

  private void performAs(
      Role role,
      String method,
      String path,
      ResultMatcher expected
  ) throws Exception {
    User user = createUser(role);

    when(userDetailsService.loadUserByUsername(USERNAME))
        .thenReturn(user);

    mockMvc.perform(
            request(HttpMethod.valueOf(method), path)
                .header(HttpHeaders.AUTHORIZATION, bearer(user))
        )
        .andExpect(expected);
  }

  private String bearer(User user) {
    return "Bearer " + jwtService.generateToken(user);
  }

  private static User createUser(Role role) {
    return UserTestFactory.userBuilder()
        .withUsername(USERNAME)
        .withRole(role)
        .build();
  }

  private static Route route(String method, String path) {
    return new Route(method, path);
  }

  private static Rule rule(Set<Role> allowedRoles, Route... routes) {
    return new Rule(allowedRoles, List.of(routes));
  }

  private record Route(String method, String path) {
  }

  private record Rule(Set<Role> allowedRoles, List<Route> routes) {
  }
}
