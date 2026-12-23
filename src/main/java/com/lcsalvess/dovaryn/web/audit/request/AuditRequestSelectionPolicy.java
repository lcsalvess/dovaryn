package com.lcsalvess.dovaryn.web.audit.request;

import com.lcsalvess.dovaryn.api.ApiRouteCatalog;
import java.util.Set;

/**
 * Decides which HTTP outcomes are recorded in the audit trail.
 *
 * <p>Successful state-changing requests, authenticated request failures,
 * and login requests are recorded. Successful read-only requests, requests
 * outside the API, and anonymous rejections outside the login endpoint are
 * ignored.
 */
public final class AuditRequestSelectionPolicy {

  private static final int TOO_MANY_REQUESTS = 429;

  private static final Set<String> STATE_CHANGING_METHODS =
      Set.of("POST", "PUT", "PATCH", "DELETE");

  private AuditRequestSelectionPolicy() {
  }

  /**
   * Returns whether the outcome of a request must be recorded.
   *
   * <p>Anonymous requests are only recorded for the login endpoint.
   * Repeated client errors are additionally deduplicated by
   * {@code AuditTrailRecorder}, so neither anonymous nor authenticated
   * clients can control the growth of the append-only table.
   *
   * @param method        the normalized HTTP method
   * @param path          the sanitized endpoint path
   * @param status        the HTTP status of the response
   * @param authenticated whether the request has an authenticated user
   * @return {@code true} when the outcome must be recorded
   */
  public static boolean shouldRecord(
      String method,
      String path,
      int status,
      boolean authenticated
  ) {
    if (AuditEndpointPathSanitizer.isOutsideApi(path)) {
      return false;
    }

    if ("POST".equals(method)
        && ApiRouteCatalog.AUTH_LOGIN_PATH.equals(path)) {
      /*
       * LOGIN_BLOCKED is already deduplicated by AuditTrailRecorder.
       * Recording every HTTP 429 here would bypass that protection.
       */
      return status != TOO_MANY_REQUESTS;
    }

    return authenticated
        && (STATE_CHANGING_METHODS.contains(method) || status >= 400);
  }
}
