package com.lcsalvess.dovaryn.integration.security.config.support;

import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.PROMETHEUS_TEST_PASSWORD;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.PROMETHEUS_TEST_USERNAME;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.SECRET;
import static com.lcsalvess.dovaryn.integration.security.config.support.SecurityConfigTestConstants.USERNAME;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lcsalvess.dovaryn.config.security.JwtServiceConfiguration;
import com.lcsalvess.dovaryn.config.security.PrometheusSecurityConfig;
import com.lcsalvess.dovaryn.config.security.SecurityConfig;
import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.exception.messages.ApiErrorMessages;
import com.lcsalvess.dovaryn.properties.security.JwtProperties;
import com.lcsalvess.dovaryn.properties.security.PrometheusProperties;
import com.lcsalvess.dovaryn.service.security.authentication.CustomUserDetailsService;
import com.lcsalvess.dovaryn.service.security.jwt.JwtService;
import com.lcsalvess.dovaryn.support.config.ExceptionHandlersConfig;
import com.lcsalvess.dovaryn.support.factory.UserTestFactory;
import com.lcsalvess.dovaryn.support.security.PasswordTestSupport;
import com.lcsalvess.dovaryn.web.filter.CorrelationIdFilter;
import com.lcsalvess.dovaryn.web.security.handler.RestAccessDeniedHandler;
import com.lcsalvess.dovaryn.web.security.handler.RestAuthenticationEntryPoint;
import com.lcsalvess.support.security.SecurityProbeController;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.Filter;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * Shared Spring MVC test configuration for security configuration tests.
 *
 * <p>Uses the real Spring Security filter chains, including the dedicated
 * Prometheus scraping chain, and the actual JWT configuration.
 * Only {@link CustomUserDetailsService} is replaced with a mock to avoid
 * database access.
 *
 * <p>MockMvc is built explicitly with the actual
 * {@code springSecurityFilterChain}, preserving the configured filter order.
 */
@WebMvcTest(controllers = SecurityProbeController.class)
@AutoConfigureMockMvc(addFilters = false)
@EnableWebSecurity
@EnableConfigurationProperties({
    JwtProperties.class,
    PrometheusProperties.class
})
@Import({
    JwtServiceConfiguration.class,
    PrometheusSecurityConfig.class,
    SecurityConfig.class,
    RestAuthenticationEntryPoint.class,
    RestAccessDeniedHandler.class,
    ExceptionHandlersConfig.class,
    SecurityProbeController.class
})
@TestPropertySource(properties = {
    "spring.flyway.enabled=false",

    "springdoc.api-docs.enabled=true",
    "springdoc.swagger-ui.enabled=true",

    "core.security.jwt.secret=" + SecurityConfigTestConstants.SECRET,
    "core.security.jwt.expiration=3600",

    "core.security.prometheus.enabled=true",
    "core.security.prometheus.username=" + PROMETHEUS_TEST_USERNAME,
    "core.security.prometheus.password=" + PROMETHEUS_TEST_PASSWORD
})
public abstract class AbstractSecurityConfigWebMvcTest {

  @Value("${core.security.jwt.issuer}")
  protected String jwtIssuer;

  @Autowired
  protected WebApplicationContext context;

  protected MockMvc mockMvc;

  protected String testPassword;

  @Autowired
  protected JwtService jwtService;

  @Autowired
  protected PasswordEncoder passwordEncoder;

  @Autowired
  protected AuthenticationManager authenticationManager;

  @Autowired
  protected FilterRegistrationBean<CorrelationIdFilter>
      correlationIdFilterRegistration;

  @MockitoBean
  protected CustomUserDetailsService userDetailsService;

  @BeforeEach
  protected void setUpMockMvc() {
    testPassword = PasswordTestSupport.newValidPassword();

    Filter springSecurityFilterChain =
        context.getBean("springSecurityFilterChain", Filter.class);

    mockMvc = MockMvcBuilders
        .webAppContextSetup(context)
        .addFilters(springSecurityFilterChain)
        .build();
  }

  protected void expectUnauthorized(ResultActions actions) throws Exception {
    actions.andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.status").value(401))
        .andExpect(jsonPath("$.message").value(ApiErrorMessages.AUTHENTICATION_FAILED))
        .andExpect(jsonPath("$.timestamp").exists());
  }

  protected void expectServiceUnavailable(ResultActions actions) throws Exception {
    actions.andExpect(status().isServiceUnavailable())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.status").value(503))
        .andExpect(jsonPath("$.message").value(
            ApiErrorMessages.DATABASE_TEMPORARILY_UNAVAILABLE
        ))
        .andExpect(jsonPath("$.timestamp").exists());
  }

  /**
   * Builds a signed token without the required "tv" claim.
   */
  protected String tokenWithoutVersion() {
    return Jwts.builder()
        .subject(USERNAME)
        .issuer(jwtIssuer)
        .issuedAt(Date.from(Instant.now()))
        .expiration(Date.from(Instant.now().plusSeconds(3600)))
        .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(SECRET)))
        .compact();
  }

  protected String bearer(User user) {
    return "Bearer " + jwtService.generateToken(user);
  }

  protected static JwtService serviceOf(
      String secret,
      long expirationInSeconds,
      String issuer
  ) {
    return JwtService.create(
        new JwtProperties(secret, expirationInSeconds, issuer),
        Clock.systemUTC()
    );
  }

  protected static User createUser(Role role) {
    return UserTestFactory.userBuilder()
        .withUsername(USERNAME)
        .withRole(role)
        .build();
  }

  protected static User createUser(String encodedPassword) {
    return UserTestFactory.userBuilder()
        .withUsername(USERNAME)
        .withEncodedPassword(encodedPassword)
        .withRole(Role.EMPLOYEE)
        .build();
  }

  protected User createUserWithEncodedPassword() {
    return createUser(passwordEncoder.encode(testPassword));
  }
}
