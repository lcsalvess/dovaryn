package com.lcsalvess.dovaryn.integration.security.config.support;

/**
 * Shared constants for the security configuration tests.
 */
public final class SecurityConfigTestConstants {

  private SecurityConfigTestConstants() {
  }

  public static final String SECRET =
      "aGFuZGxldGlnaHRseWtub3dsZWRnZXNheWZlYXRoZXJzZWFzdHNldHRsZXJzaW1tZWQ=";

  public static final String OTHER_SECRET =
      "ZW5kZGlhZ3JhbWVhZ2VybWl4Z3JlZW5kdXJpbmd2YWxsZXlsYW1wYnV0ZmluZ2VydGE=";

  public static final String USERNAME = "security.user.test";

  public static final String PROMETHEUS_TEST_USERNAME =
      "prometheus-test";

  public static final String PROMETHEUS_TEST_PASSWORD =
      "cHJvbWV0aGV1cy10ZXN0LXNlY3JldC0zMi1ieXRlcyE";

  public static final String PROTECTED_URL =
      "/api/v1/transactions/probe";

  public static final String POST_PROTECTED_URL =
      "/api/v1/transactions/deposits";

  public static final String ACCOUNT_TRANSACTIONS_URL =
      "/api/v1/accounts/probe/transactions";

  public static final String ADMIN_URL =
      "/api/v1/users/test-probe";

  public static final String CURRENT_USER_URL =
      "/api/v1/users/me";

  public static final String LOGIN_URL =
      "/api/v1/auth/login";

  public static final String AUTH_PROBE_URL =
      "/api/v1/auth/probe";

  public static final String PASSWORD_URL =
      "/api/v1/auth/password";

  public static final String AUDIT_EVENTS_URL =
      "/api/v1/audit-events/probe";

  public static final String CORRELATION_ID_HEADER =
      "X-Correlation-ID";
}
