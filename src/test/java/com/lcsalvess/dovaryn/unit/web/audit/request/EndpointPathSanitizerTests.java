package com.lcsalvess.dovaryn.unit.web.audit.request;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.web.audit.request.AuditEndpointPathSanitizer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;

@DisplayName("Audit Endpoint Path Sanitizer")
class EndpointPathSanitizerTests {

  @Nested
  @DisplayName("MVC route pattern resolution")
  class MvcRoutePatternTests {

    @Test
    @DisplayName("Should use the MVC route pattern when available")
    void shouldUseMvcRoutePattern() {
      MockHttpServletRequest request = new MockHttpServletRequest(
          "GET",
          "/api/v1/users/12345"
      );

      request.setAttribute(
          HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,
          "/api/v1/users/{id}"
      );

      assertEquals(
          "/api/v1/users/{id}",
          AuditEndpointPathSanitizer.pathOf(request)
      );
    }

    @Test
    @DisplayName("Should prefer the MVC route pattern over the request URI")
    void shouldPreferMvcRoutePattern() {
      MockHttpServletRequest request = new MockHttpServletRequest(
          "GET",
          "/api/v1/users/12345"
      );

      request.setAttribute(
          HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,
          "/api/v1/users/{id}/deactivate"
      );

      assertEquals(
          "/api/v1/users/{id}/deactivate",
          AuditEndpointPathSanitizer.pathOf(request)
      );
    }
  }

  @Nested
  @DisplayName("Context path handling")
  class ContextPathHandlingTests {

    @Test
    @DisplayName("Should remove the context path before sanitizing")
    void shouldRemoveContextPath() {
      MockHttpServletRequest request = new MockHttpServletRequest(
          "GET",
          "/app/api/v1/users/12345"
      );

      request.setContextPath("/app");

      assertEquals(
          "/api/v1/users/{id}",
          AuditEndpointPathSanitizer.pathOf(request)
      );
    }

    @Test
    @DisplayName("Should preserve paths outside the API")
    void shouldPreservePathsOutsideApi() {
      MockHttpServletRequest request = new MockHttpServletRequest(
          "GET",
          "/actuator/health"
      );

      assertEquals(
          "/actuator/health",
          AuditEndpointPathSanitizer.pathOf(request)
      );
    }
  }

  @Nested
  @DisplayName("Known route sanitization")
  class KnownRouteSanitizationTests {

    @Test
    @DisplayName("Should preserve known resources and actions")
    void shouldPreserveKnownResourcesAndActions() {
      MockHttpServletRequest request = new MockHttpServletRequest(
          "PATCH",
          "/api/v1/users/12345/deactivate"
      );

      assertEquals(
          "/api/v1/users/{id}/deactivate",
          AuditEndpointPathSanitizer.pathOf(request)
      );
    }

    @Test
    @DisplayName("Should mask unknown segments of known resources")
    void shouldMaskUnknownSegmentsOfKnownResources() {
      MockHttpServletRequest request = new MockHttpServletRequest(
          "GET",
          "/api/v1/users/john.doe"
      );

      assertEquals(
          "/api/v1/users/{id}",
          AuditEndpointPathSanitizer.pathOf(request)
      );
    }

    @Test
    @DisplayName("Should collapse unknown resources into an unmatched path")
    void shouldCollapseUnknownResources() {
      MockHttpServletRequest request = new MockHttpServletRequest(
          "GET",
          "/api/v1/unknown-resource/12345"
      );

      assertEquals(
          "/api/v1/{unmatched}",
          AuditEndpointPathSanitizer.pathOf(request)
      );
    }

    @Test
    @DisplayName("Should enforce the maximum number of unmatched segments")
    void shouldEnforceMaximumSegments() {
      MockHttpServletRequest request = new MockHttpServletRequest(
          "GET",
          "/api/v1/users/123/accounts/456/deactivate"
      );

      assertEquals(
          "/api/v1/users/{id}/accounts/{id}",
          AuditEndpointPathSanitizer.pathOf(request)
      );
    }

    @Test
    @DisplayName("Should ignore empty path segments")
    void shouldIgnoreEmptyPathSegments() {
      MockHttpServletRequest request = new MockHttpServletRequest(
          "GET",
          "/api/v1/users//12345"
      );

      assertEquals(
          "/api/v1/users/{id}",
          AuditEndpointPathSanitizer.pathOf(request)
      );
    }

    @Test
    @DisplayName("Should normalize a trailing slash")
    void shouldNormalizeTrailingSlash() {
      MockHttpServletRequest request = new MockHttpServletRequest(
          "GET",
          "/api/v1/users/"
      );

      assertEquals(
          "/api/v1/users",
          AuditEndpointPathSanitizer.pathOf(request)
      );
    }
  }

  @Nested
  @DisplayName("API boundary detection")
  class ApiBoundaryTests {

    @Test
    @DisplayName("Should recognize the API base path")
    void shouldRecognizeApiBasePath() {
      assertFalse(
          AuditEndpointPathSanitizer.isOutsideApi("/api/v1")
      );
    }

    @Test
    @DisplayName("Should recognize paths inside the API")
    void shouldRecognizePathsInsideApi() {
      assertFalse(
          AuditEndpointPathSanitizer.isOutsideApi(
              "/api/v1/users/123"
          )
      );
    }

    @Test
    @DisplayName("Should reject paths outside the API")
    void shouldRejectPathsOutsideApi() {
      assertTrue(
          AuditEndpointPathSanitizer.isOutsideApi(
              "/actuator/health"
          )
      );
    }

    @Test
    @DisplayName("Should reject paths with a similar API prefix")
    void shouldRejectSimilarApiPrefixes() {
      assertTrue(
          AuditEndpointPathSanitizer.isOutsideApi(
              "/api/v10/users"
          )
      );
    }
  }
}
