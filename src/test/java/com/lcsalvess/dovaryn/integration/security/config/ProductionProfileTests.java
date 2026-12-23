package com.lcsalvess.dovaryn.integration.security.config;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lcsalvess.dovaryn.integration.security.config.support.AbstractSecurityConfigWebMvcTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

@DisplayName("Production profile security")
@ActiveProfiles("prod")
@TestPropertySource(properties = {
    "spring.datasource.url=${DB_TEST_URL}",
    "spring.datasource.username=${DB_TEST_USERNAME}",
    "spring.datasource.password=${DB_TEST_PASSWORD}"
})
class ProductionProfileTests extends AbstractSecurityConfigWebMvcTest {

  @ParameterizedTest(name = "GET {0}")
  @ValueSource(strings = {
      "/swagger-ui/index.html",
      "/swagger-ui.html",
      "/v3/api-docs",
      "/v3/api-docs/swagger-config"
  })
  @DisplayName("Should deny OpenAPI routes without authentication")
  void shouldDenyOpenApiRoutesWithoutAuthentication(String path)
      throws Exception {

    mockMvc.perform(get(path))
        .andExpect(status().isUnauthorized());

    verifyNoInteractions(userDetailsService);
  }
}
