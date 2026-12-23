package com.lcsalvess.dovaryn.unit.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.api.ApiRouteCatalog;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayName("API route catalog contracts")
class RouteCatalogContractTests {

  private static final String API_PREFIX =
      ApiRouteCatalog.API_BASE_PATH + "/";

  @Nested
  @DisplayName("Resource definitions")
  class ResourceDefinitionsTests {

    @Test
    @DisplayName("Should contain every declared API resource")
    void shouldContainEveryDeclaredResource()
        throws IllegalAccessException {

      assertEquals(
          declaredStringConstants("_RESOURCE"),
          ApiRouteCatalog.KNOWN_RESOURCES,
          "Known resources must match the declared API resources"
      );
    }
  }

  @Nested
  @DisplayName("Action definitions")
  class ActionDefinitionsTests {

    @Test
    @DisplayName("Should contain every declared API action")
    void shouldContainEveryDeclaredAction()
        throws IllegalAccessException {

      Set<String> declaredActions =
          declaredStringConstants("_ACTION");

      // These resource segments are also valid in nested API paths.
      declaredActions.add(ApiRouteCatalog.ACCOUNTS_RESOURCE);
      declaredActions.add(ApiRouteCatalog.TRANSACTIONS_RESOURCE);

      assertEquals(
          declaredActions,
          ApiRouteCatalog.KNOWN_ACTIONS,
          "Known actions must match the declared API actions"
      );
    }
  }

  @Nested
  @DisplayName("Route definitions")
  class RouteDefinitionsTests {

    @Test
    @DisplayName("Should use known resources and actions in every API route")
    void shouldUseKnownSegmentsInEveryApiRoute()
        throws IllegalAccessException {

      int apiRouteCount = 0;

      for (Field field : ApiRouteCatalog.class.getDeclaredFields()) {
        if (!isApiRouteDefinition(field)) {
          continue;
        }

        String path = (String) field.get(null);

        // The base path is configuration, not a resource route.
        if (path.equals(ApiRouteCatalog.API_BASE_PATH)) {
          continue;
        }

        apiRouteCount++;

        assertTrue(
            path.startsWith(API_PREFIX),
            "API route must use the configured base path: "
                + field.getName()
        );

        String[] segments =
            path.substring(API_PREFIX.length()).split("/", -1);

        assertTrue(
            ApiRouteCatalog.KNOWN_RESOURCES.contains(segments[0]),
            "Unknown resource '" + segments[0]
                + "' in " + field.getName()
        );

        for (int i = 1; i < segments.length; i++) {
          String segment = segments[i];

          if ("**".equals(segment)) {
            continue;
          }

          assertTrue(
              ApiRouteCatalog.KNOWN_ACTIONS.contains(segment),
              "Unknown action '" + segment
                  + "' in " + field.getName()
          );
        }
      }

      assertTrue(
          apiRouteCount > 0,
          "The API route catalog must declare at least one API route"
      );
    }
  }

  private static Set<String> declaredStringConstants(String suffix)
      throws IllegalAccessException {

    Set<String> values = new HashSet<>();

    for (Field field : ApiRouteCatalog.class.getDeclaredFields()) {
      if (Modifier.isStatic(field.getModifiers())
          && field.getType().equals(String.class)
          && field.getName().endsWith(suffix)) {
        values.add((String) field.get(null));
      }
    }

    return values;
  }

  private static boolean isApiRouteDefinition(Field field) {
    return isRouteDefinition(field)
        && !field.getName().startsWith("API_DOCS_")
        && !field.getName().startsWith("SWAGGER_")
        && !field.getName().startsWith("ACTUATOR_");
  }

  private static boolean isRouteDefinition(Field field) {
    return Modifier.isStatic(field.getModifiers())
        && field.getType().equals(String.class)
        && (
        field.getName().endsWith("_PATH")
            || field.getName().endsWith("_PATTERN"));
  }
}
