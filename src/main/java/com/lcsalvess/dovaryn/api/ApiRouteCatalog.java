package com.lcsalvess.dovaryn.api;

import java.util.Set;

/**
 * Central catalog of API route paths and known path segments.
 *
 * <p>Provides a shared source for security matchers and audit endpoint
 * sanitization, avoiding duplicated route definitions.
 */
public final class ApiRouteCatalog {

  public static final String API_BASE_PATH = "/api/v1";

  // API resources

  public static final String AUTH_RESOURCE = "auth";
  public static final String USERS_RESOURCE = "users";
  public static final String CLIENTS_RESOURCE = "clients";
  public static final String ACCOUNTS_RESOURCE = "accounts";
  public static final String TRANSACTIONS_RESOURCE = "transactions";
  public static final String AUDIT_EVENTS_RESOURCE = "audit-events";

  // API actions

  public static final String LOGIN_ACTION = "login";
  public static final String LOGOUT_ACTION = "logout";
  public static final String PASSWORD_ACTION = "password";
  public static final String DEPOSITS_ACTION = "deposits";
  public static final String WITHDRAWALS_ACTION = "withdrawals";
  public static final String TRANSFERS_ACTION = "transfers";
  public static final String DEACTIVATE_ACTION = "deactivate";
  public static final String REACTIVATE_ACTION = "reactivate";
  public static final String ROLE_ACTION = "role";
  public static final String ME_ACTION = "me";

  /**
   * API resources accepted by the unmatched-path sanitizer.
   *
   * <p>Used only when a request was rejected before MVC dispatch (no route
   * pattern available), so that client-controlled path text never reaches
   * the append-only audit table. An unlisted resource degrades safely to
   * {@code {unmatched}}.
   */
  public static final Set<String> KNOWN_RESOURCES = Set.of(
      AUTH_RESOURCE,
      USERS_RESOURCE,
      CLIENTS_RESOURCE,
      ACCOUNTS_RESOURCE,
      TRANSACTIONS_RESOURCE,
      AUDIT_EVENTS_RESOURCE
  );

  /**
   * Literal action segments accepted by the unmatched-path sanitizer.
   *
   * <p>Same safety guarantee as {@link #KNOWN_RESOURCES}: an unlisted
   * literal degrades safely to {@code {id}}. The resource segments
   * {@code accounts} and {@code transactions} are included because they
   * also appear in nested API paths.
   */
  public static final Set<String> KNOWN_ACTIONS = Set.of(
      LOGIN_ACTION,
      LOGOUT_ACTION,
      PASSWORD_ACTION,
      DEPOSITS_ACTION,
      WITHDRAWALS_ACTION,
      TRANSFERS_ACTION,
      ACCOUNTS_RESOURCE,
      TRANSACTIONS_RESOURCE,
      DEACTIVATE_ACTION,
      REACTIVATE_ACTION,
      ROLE_ACTION,
      ME_ACTION
  );

  // Authentication routes

  public static final String AUTH_LOGIN_PATH =
      API_BASE_PATH + "/" + AUTH_RESOURCE + "/" + LOGIN_ACTION;

  public static final String AUTH_LOGOUT_PATH =
      API_BASE_PATH + "/" + AUTH_RESOURCE + "/" + LOGOUT_ACTION;

  public static final String AUTH_PASSWORD_PATH =
      API_BASE_PATH + "/" + AUTH_RESOURCE + "/" + PASSWORD_ACTION;

  // User routes

  public static final String USERS_PATH =
      API_BASE_PATH + "/" + USERS_RESOURCE;

  public static final String USERS_PATTERN =
      USERS_PATH + "/**";

  public static final String USERS_ME_PATH =
      USERS_PATH + "/" + ME_ACTION;

  // Client routes

  public static final String CLIENTS_PATH =
      API_BASE_PATH + "/" + CLIENTS_RESOURCE;

  public static final String CLIENTS_PATTERN =
      CLIENTS_PATH + "/**";

  // Account routes

  public static final String ACCOUNTS_PATH =
      API_BASE_PATH + "/" + ACCOUNTS_RESOURCE;

  public static final String ACCOUNTS_PATTERN =
      ACCOUNTS_PATH + "/**";

  // Transaction routes

  public static final String TRANSACTIONS_PATH =
      API_BASE_PATH + "/" + TRANSACTIONS_RESOURCE;

  public static final String TRANSACTIONS_PATTERN =
      TRANSACTIONS_PATH + "/**";

  public static final String TRANSACTION_DEPOSITS_PATH =
      TRANSACTIONS_PATH + "/" + DEPOSITS_ACTION;

  public static final String TRANSACTION_WITHDRAWALS_PATH =
      TRANSACTIONS_PATH + "/" + WITHDRAWALS_ACTION;

  public static final String TRANSACTION_TRANSFERS_PATH =
      TRANSACTIONS_PATH + "/" + TRANSFERS_ACTION;

  // Audit routes

  public static final String AUDIT_EVENTS_PATH =
      API_BASE_PATH + "/" + AUDIT_EVENTS_RESOURCE;

  public static final String AUDIT_EVENTS_PATTERN =
      AUDIT_EVENTS_PATH + "/**";

  // OpenAPI routes

  public static final String SWAGGER_UI_PATTERN = "/swagger-ui/**";
  public static final String SWAGGER_UI_HTML_PATH = "/swagger-ui.html";
  public static final String API_DOCS_PATH = "/v3/api-docs";
  public static final String API_DOCS_PATTERN = API_DOCS_PATH + "/**";

  // Actuator routes

  public static final String ACTUATOR_HEALTH_LIVENESS_PATH =
      "/actuator/health/liveness";

  public static final String ACTUATOR_HEALTH_READINESS_PATH =
      "/actuator/health/readiness";

  public static final String ACTUATOR_HEALTH_PATH =
      "/actuator/health";

  public static final String ACTUATOR_INFO_PATH =
      "/actuator/info";

  public static final String ACTUATOR_METRICS_PATH =
      "/actuator/metrics";

  public static final String ACTUATOR_METRICS_PATTERN =
      ACTUATOR_METRICS_PATH + "/**";

  public static final String ACTUATOR_PROMETHEUS_PATH =
      "/actuator/prometheus";

  private ApiRouteCatalog() {
  }
}
