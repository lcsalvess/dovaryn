package com.lcsalvess.support.security;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Test-only endpoints for exercising the real SecurityConfig filter chain.
 *
 * <p>Kept outside the application's component-scan package so full
 * application tests do not register duplicate mappings.
 */
@RestController
public class SecurityProbeController {

  @GetMapping("/api/v1/transactions")
  public String transactions() {
    return "transactions";
  }

  @GetMapping("/api/v1/transactions/probe")
  public String whoAmI(Authentication authentication) {
    return authentication.getName();
  }

  @GetMapping("/api/v1/accounts/probe/transactions")
  public String accountTransactions(Authentication authentication) {
    return authentication.getName();
  }

  @PostMapping("/api/v1/transactions/deposits")
  public String createDeposit() {
    return "created";
  }

  @PostMapping("/api/v1/transactions/withdrawals")
  public String createWithdrawal() {
    return "created";
  }

  @PostMapping("/api/v1/transactions/transfers")
  public String createTransfer() {
    return "created";
  }

  @PostMapping("/api/v1/clients")
  public String createClient() {
    return "client-created";
  }

  @GetMapping("/api/v1/clients")
  public String clients() {
    return "clients";
  }

  @GetMapping("/api/v1/clients/probe")
  public String client() {
    return "client";
  }

  @PatchMapping("/api/v1/clients/probe")
  public String updateClient() {
    return "client-updated";
  }

  @PostMapping("/api/v1/accounts")
  public String createAccount() {
    return "account-created";
  }

  @GetMapping("/api/v1/accounts")
  public String accounts() {
    return "accounts";
  }

  @PatchMapping("/api/v1/accounts/probe")
  public String updateAccount() {
    return "account-updated";
  }

  @PostMapping("/api/v1/auth/logout")
  public String logout() {
    return "logout";
  }

  // Deliberately without @PreAuthorize: tests the HTTP security rule directly.
  @GetMapping("/api/v1/users")
  public String users() {
    return "users";
  }

  // Deliberately without @PreAuthorize: tests the HTTP security rule directly.
  @GetMapping("/api/v1/users/security-probe")
  public String userManagementProbe() {
    return "user-management";
  }

  @PreAuthorize("hasRole('ADMIN')")
  @GetMapping("/api/v1/users/test-probe")
  public String adminOnly() {
    return "admin";
  }

  @PreAuthorize("isAuthenticated()")
  @GetMapping("/api/v1/users/me")
  public String currentUserProfile(Authentication authentication) {
    return authentication.getName();
  }

  @PostMapping("/api/v1/auth/probe")
  public String protectedAuthRoute() {
    return "auth-probe";
  }

  @PatchMapping("/api/v1/auth/password")
  public String passwordRoute() {
    return "password-probe";
  }

  // Deliberately without @PreAuthorize: tests the HTTP security rule directly.
  @GetMapping("/api/v1/audit-events")
  public String auditEventsList() {
    return "audit-events";
  }

  @PreAuthorize("hasRole('AUDITOR')")
  @GetMapping("/api/v1/audit-events/probe")
  public String auditEvents() {
    return "audit-events";
  }

  // Actuator stand-ins: the real endpoints are not available in @WebMvcTest.
  @GetMapping("/actuator/health")
  public String health() {
    return "health";
  }

  @GetMapping("/actuator/health/liveness")
  public String liveness() {
    return "liveness";
  }

  @GetMapping("/actuator/health/readiness")
  public String readiness() {
    return "readiness";
  }

  @GetMapping("/actuator/info")
  public String info() {
    return "info";
  }

  @GetMapping("/actuator/metrics")
  public String metrics() {
    return "metrics";
  }

  @GetMapping("/actuator/metrics/probe")
  public String metric() {
    return "metric";
  }

  @GetMapping("/actuator/prometheus")
  public String prometheus() {
    return "prometheus";
  }
}
