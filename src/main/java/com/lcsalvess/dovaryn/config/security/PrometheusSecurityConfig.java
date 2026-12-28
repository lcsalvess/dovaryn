package com.lcsalvess.dovaryn.config.security;

import com.lcsalvess.dovaryn.api.ApiRouteCatalog;
import com.lcsalvess.dovaryn.properties.security.PrometheusProperties;
import java.util.Base64;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.util.Assert;

/**
 * Configures dedicated authentication for Prometheus metric scraping.
 *
 * <p>Uses HTTP Basic authentication with an independent technical identity,
 * isolated from the application's users and JWT authentication mechanism.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
    prefix = "core.security.prometheus",
    name = "enabled",
    havingValue = "true"
)
public class PrometheusSecurityConfig {

  /**
   * BCrypt cost for the scraping credential.
   *
   * <p>Kept low because the credential is expected to be 32 random bytes and
   * is verified on every scrape. The endpoint must remain restricted
   * to the trusted observability network.
   */
  private static final int SCRAPE_BCRYPT_STRENGTH = 4;

  /**
   * Required size of the cryptographically generated scraping secret.
   */
  private static final int SCRAPE_SECRET_BYTES = 32;

  /**
   * Configures the isolated security filter chain for Prometheus.
   *
   * <p>Uses dedicated technical credentials and stateless HTTP Basic
   * authentication, without involving the application's JWT filter chain.
   *
   * @param http       the HTTP security configuration
   * @param properties the Prometheus scraping configuration
   * @return the configured Prometheus security filter chain
   * @throws Exception if the security filter chain cannot be configured
   */
  @Bean
  @Order(1)
  public SecurityFilterChain prometheusScrapeSecurityFilterChain(
      HttpSecurity http,
      PrometheusProperties properties
  ) throws Exception {

    Assert.hasText(
        properties.username(),
        "Prometheus scraping username is required."
    );

    Assert.hasText(
        properties.password(),
        "Prometheus scraping password is required."
    );

    Assert.isTrue(
        isValidScrapeSecret(properties.password()),
        "Prometheus scraping password must be an unpadded URL-safe "
            + "Base64 encoding of exactly 32 bytes."
    );

    PasswordEncoder passwordEncoder =
        new BCryptPasswordEncoder(SCRAPE_BCRYPT_STRENGTH);

    UserDetails scrapeUser = User.withUsername(properties.username())
        .password(passwordEncoder.encode(properties.password()))
        .roles("PROMETHEUS")
        .build();

    DaoAuthenticationProvider authenticationProvider =
        new DaoAuthenticationProvider(new InMemoryUserDetailsManager(scrapeUser));

    authenticationProvider.setPasswordEncoder(passwordEncoder);

    return http
        .securityMatcher(ApiRouteCatalog.ACTUATOR_PROMETHEUS_PATH)
        // No parent manager: application users must never be tried here.
        .authenticationManager(new ProviderManager(authenticationProvider))
        .authorizeHttpRequests(auth -> auth
            .anyRequest().hasRole("PROMETHEUS")
        )
        .httpBasic(Customizer.withDefaults())
        .csrf(AbstractHttpConfigurer::disable)
        .sessionManagement(session ->
            session.sessionCreationPolicy(SessionCreationPolicy.STATELESS)
        )
        .build();
  }

  /**
   * Checks whether the scraping secret is a canonical, unpadded
   * URL-safe Base64 representation of exactly 32 bytes.
   *
   * <p>This validates the required format and size, but does not prove
   * that the secret was generated using a cryptographically secure source.
   *
   * @param secret the configured scraping secret
   * @return {@code true} when the secret has the required format and size
   */
  private static boolean isValidScrapeSecret(String secret) {
    try {
      byte[] decodedSecret = Base64.getUrlDecoder().decode(secret);

      return decodedSecret.length == SCRAPE_SECRET_BYTES
          && Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString(decodedSecret)
          .equals(secret);

    } catch (IllegalArgumentException exception) {
      return false;
    }
  }
}
