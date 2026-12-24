package com.lcsalvess.dovaryn.integration.audit.snapshot;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.integration.audit.snapshot.support.SnapshotTestSupport;
import com.lcsalvess.dovaryn.support.factory.UserTestFactory;
import com.lcsalvess.dovaryn.support.security.PasswordTestSupport;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * End-to-end tests (HTTP, security, services, and PostgreSQL) for the
 * snapshot-based pagination of {@code GET /api/v1/audit-events}.
 *
 * <p>Audit events are immutable, so each test filters by an entity ID that
 * only its own events carry. The snapshots of the auditors created here are
 * removed after each test.
 */
@AutoConfigureMockMvc
@DisplayName("Audit event snapshot endpoint integration")
class SnapshotEndpointTests extends SnapshotTestSupport {

  // Documentation range (RFC 5737): rate-limit bucket reserved for this test.
  private static final String CLIENT_IP = "198.51.100.79";

  private static final String LOGIN_PATH = "/api/v1/auth/login";
  private static final String AUDIT_PATH = "/api/v1/audit-events";
  private static final String SNAPSHOT_HEADER = "X-Audit-Snapshot";

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private PasswordEncoder passwordEncoder;

  private String entityId;
  private String auditorPassword;

  @BeforeEach
  void setUp() {
    entityId = "snapshot-e2e-" + UUID.randomUUID();
    auditorPassword = PasswordTestSupport.newValidPassword();
  }

  @Test
  @DisplayName("Should keep the result set stable while new events arrive")
  void shouldKeepResultSetStable() throws Exception {
    final User auditor = createAuditor();
    final String token = login(auditor);

    final Instant baseTime = Instant.now().minusSeconds(120);
    persistEvents(auditor, entityId, baseTime, 3);

    final ResultActions first = search(token, null, 0, 2)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content.length()").value(2))
        .andExpect(jsonPath("$.page.totalElements").value(3));

    final String snapshot = snapshotOf(first);
    assertNotNull(snapshot);

    // A matching event committed after the snapshot was created.
    persistEvents(auditor, entityId, baseTime.plusSeconds(30), 1);

    search(token, snapshot, 1, 2)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content.length()").value(1))
        .andExpect(jsonPath("$.page.totalElements").value(3));

    // Without the header a new snapshot is taken and sees the new event.
    final ResultActions fresh = search(token, null, 1, 2)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content.length()").value(2))
        .andExpect(jsonPath("$.page.totalElements").value(4));

    assertNotEquals(snapshot, snapshotOf(fresh));
  }

  @Test
  @DisplayName("Should accept another page size with the same snapshot")
  void shouldAcceptAnotherPageSize() throws Exception {
    final User auditor = createAuditor();
    final String token = login(auditor);

    persistEvents(auditor, entityId, Instant.now().minusSeconds(120), 3);

    final String snapshot = snapshotOf(
        search(token, null, 0, 2).andExpect(status().isOk())
    );

    search(token, snapshot, 0, 3)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content.length()").value(3))
        .andExpect(jsonPath("$.page.totalElements").value(3));
  }

  @Test
  @DisplayName("Should reject a snapshot used with different filters")
  void shouldRejectChangedFilters() throws Exception {
    final User auditor = createAuditor();
    final String token = login(auditor);

    persistEvents(auditor, entityId, Instant.now().minusSeconds(120), 2);

    final String snapshot = snapshotOf(
        search(token, null, 0, 2).andExpect(status().isOk())
    );

    mockMvc.perform(get(AUDIT_PATH)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
            .header(SNAPSHOT_HEADER, snapshot)
            .param("entityType", "USER")
            .param("entityId", entityId + "-other")
            .param("sort", "createdAt,asc"))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("Should reject a snapshot that belongs to another auditor")
  void shouldRejectSnapshotOfAnotherAuditor() throws Exception {
    final User owner = createAuditor();
    final User other = createAuditor();

    final String ownerToken = login(owner);
    final String otherToken = login(other);

    persistEvents(owner, entityId, Instant.now().minusSeconds(120), 2);

    final String snapshot = snapshotOf(
        search(ownerToken, null, 0, 2).andExpect(status().isOk())
    );

    search(otherToken, snapshot, 0, 2)
        .andExpect(status().isBadRequest());

    search(ownerToken, snapshot, 0, 2)
        .andExpect(status().isOk());
  }

  @Test
  @DisplayName("Should reject blank and malformed snapshot headers")
  void shouldRejectBlankAndMalformedSnapshotHeaders() throws Exception {
    final User auditor = createAuditor();
    final String token = login(auditor);

    search(token, " ", 0, 2).andExpect(status().isBadRequest());
    search(token, "not-a-uuid", 0, 2).andExpect(status().isBadRequest());
  }

  private ResultActions search(
      String token,
      String snapshot,
      int page,
      int size
  ) throws Exception {
    final var request = get(AUDIT_PATH)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .param("entityType", "USER")
        .param("entityId", entityId)
        .param("page", String.valueOf(page))
        .param("size", String.valueOf(size))
        .param("sort", "createdAt,asc");

    if (snapshot != null) {
      request.header(SNAPSHOT_HEADER, snapshot);
    }

    return mockMvc.perform(request);
  }

  private static String snapshotOf(ResultActions result) {
    return result.andReturn().getResponse().getHeader(SNAPSHOT_HEADER);
  }

  @Override
  protected User createAuditor() {
    return saveAuditor(
        UserTestFactory.userBuilder("e2e")
            .withFullName("End-to-End Test Auditor")
            .withPassword(auditorPassword, passwordEncoder)
            .withRole(Role.AUDITOR)
            .build()
    );
  }

  private String login(User user) throws Exception {
    final String json = mockMvc.perform(post(LOGIN_PATH)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                """
                {
                    "username": "%s",
                    "password": "%s"
                }
                """.formatted(user.getUsername(), auditorPassword))
            .with(request -> {
              request.setRemoteAddr(CLIENT_IP);
              return request;
            }))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();

    return JsonPath.read(json, "$.token");
  }
}
