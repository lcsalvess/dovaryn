package com.lcsalvess.dovaryn.integration.audit;

import static com.jayway.jsonpath.JsonPath.read;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.properties.security.LoginRateLimitProperties;
import com.lcsalvess.dovaryn.repository.UserRepository;
import com.lcsalvess.dovaryn.service.audit.recording.pseudonymization.AuditUsernamePseudonymizer;
import com.lcsalvess.dovaryn.support.factory.UserTestFactory;
import com.lcsalvess.dovaryn.support.security.PasswordTestSupport;
import com.lcsalvess.dovaryn.web.filter.CorrelationIdFilter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * End-to-end tests (HTTP, filters, services, and PostgreSQL) verifying
 * authentication events and HTTP request outcomes.
 *
 * <p>Business authentication events and HTTP completion events are
 * independent records linked by the same correlation ID.
 *
 * <p>Since the audit table is immutable, each test uses a unique username
 * and queries only its own records.
 */
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("Audit Security Events Integration")
class SecurityAuditEventsTests {

  // Documentation range (RFC 5737): rate-limit bucket reserved for this test.
  private static final String CLIENT_IP = "198.51.100.77";

  private static final String LOGIN_PATH = "/api/v1/auth/login";

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private UserRepository userRepository;

  @Autowired
  private PasswordEncoder passwordEncoder;

  @Autowired
  private LoginRateLimitProperties loginRateLimitProperties;

  @Autowired
  private JdbcTemplate jdbcTemplate;

  @Autowired
  private AuditUsernamePseudonymizer usernamePseudonymizer;

  private String username;
  private Long userId;

  private String currentPassword;
  private String newPassword;
  private String wrongPassword;

  @BeforeEach
  void setUp() {
    currentPassword = PasswordTestSupport.newValidPassword();
    newPassword = PasswordTestSupport.newValidPassword();
    wrongPassword = PasswordTestSupport.newValidPassword();

    final User user = userRepository.save(
        UserTestFactory.userBuilder("it")
            .withPassword(currentPassword, passwordEncoder)
            .build()
    );

    username = user.getUsername();
    userId = user.getId();
  }

  @Test
  @DisplayName("Should record failed login and its actual HTTP response")
  void shouldRecordFailedLogin() throws Exception {
    final ResultActions result = login(wrongPassword)
        .andExpect(status().isUnauthorized());

    final UUID correlationId = correlationIdOf(result);

    final Map<String, Object> loginRow = single("LOGIN_FAILURE");

    assertEquals("FAILURE", loginRow.get("outcome"));
    assertEquals("ANONYMOUS", loginRow.get("actor_type"));
    assertNull(loginRow.get("actor_user_id"));
    assertNull(loginRow.get("actor_username"));
    assertEquals("AUTHENTICATION", loginRow.get("entity_type"));
    assertEquals(
        usernamePseudonymizer.pseudonymize(username),
        loginRow.get("entity_id")
    );
    assertEquals("INVALID_CREDENTIALS", loginRow.get("reason"));
    assertEquals(CLIENT_IP, loginRow.get("ip_address_text"));

    final Map<String, Object> httpRow =
        singleHttpRequest(correlationId);

    assertEquals(
        "HTTP_REQUEST_COMPLETED",
        httpRow.get("event_type")
    );
    assertEquals("DENIED", httpRow.get("outcome"));
    assertEquals("ANONYMOUS", httpRow.get("actor_type"));
    assertEquals("ENDPOINT", httpRow.get("entity_type"));
    assertEquals(
        "POST " + LOGIN_PATH,
        httpRow.get("entity_id")
    );
    assertEquals("UNAUTHORIZED", httpRow.get("reason"));
    assertEquals(401, httpRow.get("http_status"));
    assertEquals(CLIENT_IP, httpRow.get("ip_address_text"));
    assertEquals(correlationId, httpRow.get("correlation_id"));

    assertEquals(
        loginRow.get("correlation_id"),
        httpRow.get("correlation_id")
    );
  }

  @Test
  @DisplayName("Should record successful login and its actual HTTP response")
  void shouldRecordSuccessfulLogin() throws Exception {
    final ResultActions result = login(currentPassword)
        .andExpect(status().isOk());

    final UUID correlationId = correlationIdOf(result);

    final Map<String, Object> loginRow = single("LOGIN_SUCCESS");

    assertEquals("SUCCESS", loginRow.get("outcome"));
    assertEquals("USER", loginRow.get("actor_type"));
    assertEquals(
        userId,
        ((Number) loginRow.get("actor_user_id")).longValue()
    );
    assertEquals(username, loginRow.get("actor_username"));
    assertEquals(username, loginRow.get("entity_id"));
    assertEquals(CLIENT_IP, loginRow.get("ip_address_text"));
    assertNull(loginRow.get("reason"));

    final Map<String, Object> httpRow =
        singleHttpRequest(correlationId);

    assertEquals(
        "HTTP_REQUEST_COMPLETED",
        httpRow.get("event_type")
    );
    assertEquals("SUCCESS", httpRow.get("outcome"));
    assertEquals("ANONYMOUS", httpRow.get("actor_type"));
    assertEquals("ENDPOINT", httpRow.get("entity_type"));
    assertEquals(
        "POST " + LOGIN_PATH,
        httpRow.get("entity_id")
    );
    assertEquals(200, httpRow.get("http_status"));
    assertEquals(CLIENT_IP, httpRow.get("ip_address_text"));
    assertNull(httpRow.get("reason"));
    assertEquals(correlationId, httpRow.get("correlation_id"));

    assertEquals(
        loginRow.get("correlation_id"),
        httpRow.get("correlation_id")
    );
  }

  @Test
  @DisplayName("Should record URL authorization denial as an HTTP request outcome")
  void shouldRecordAccessDenied() throws Exception {
    final String token = loginAndGetToken();

    mockMvc.perform(get("/api/v1/audit-events")
            .header(
                HttpHeaders.AUTHORIZATION,
                "Bearer " + token
            )
            .with(request -> {
              request.setRemoteAddr(CLIENT_IP);
              return request;
            }))
        .andExpect(status().isForbidden());

    final Map<String, Object> row =
        single("HTTP_REQUEST_COMPLETED");

    assertEquals("DENIED", row.get("outcome"));
    assertEquals("USER", row.get("actor_type"));
    assertEquals("ENDPOINT", row.get("entity_type"));
    assertEquals(
        "GET /api/v1/audit-events",
        row.get("entity_id")
    );
    assertEquals("FORBIDDEN", row.get("reason"));
    assertEquals(403, row.get("http_status"));
    assertEquals(CLIENT_IP, row.get("ip_address_text"));
    assertNotNull(row.get("correlation_id"));
  }

  @Test
  @DisplayName("Should record business failure as an HTTP request outcome")
  void shouldRecordFailedOperation() throws Exception {
    final String token = loginAndGetToken();

    mockMvc.perform(patch("/api/v1/auth/password")
            .header(
                HttpHeaders.AUTHORIZATION,
                "Bearer " + token
            )
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                """
                {
                    "currentPassword": "%s",
                    "newPassword": "%s"
                }
                """.formatted(wrongPassword, newPassword)
            )
            .with(request -> {
              request.setRemoteAddr(CLIENT_IP);
              return request;
            }))
        .andExpect(status().isBadRequest());

    final Map<String, Object> row =
        single("HTTP_REQUEST_COMPLETED");

    assertEquals("FAILURE", row.get("outcome"));
    assertEquals("USER", row.get("actor_type"));
    assertEquals("ENDPOINT", row.get("entity_type"));
    assertEquals(
        "PATCH /api/v1/auth/password",
        row.get("entity_id")
    );
    assertEquals(
        "INVALID_CURRENT_PASSWORD",
        row.get("reason")
    );
    assertEquals(400, row.get("http_status"));
    assertEquals(CLIENT_IP, row.get("ip_address_text"));
    assertNotNull(row.get("correlation_id"));
  }

  @Test
  @DisplayName("Should not record HTTP outcomes for rejected anonymous requests outside login")
  void shouldNotRecordAnonymousRejections() throws Exception {
    final int before = countHttpRequestEvents();

    mockMvc.perform(get("/api/v1/clients")
            .with(request -> {
              request.setRemoteAddr(CLIENT_IP);
              return request;
            }))
        .andExpect(status().isUnauthorized());

    assertEquals(before, countHttpRequestEvents());
  }

  @Test
  @DisplayName("Should persist the IP address column using PostgreSQL INET")
  void ipAddressColumnShouldUseInet() {
    final String columnType = jdbcTemplate.queryForObject(
        """
        SELECT udt_name
        FROM information_schema.columns
        WHERE table_schema = 'audit'
          AND table_name = 'audit_events'
          AND column_name = 'ip_address'
        """,
        String.class
    );

    assertEquals("inet", columnType);
  }

  @Test
  @DisplayName("Database should reject invalid or missing reasons and non-host IP addresses")
  void databaseShouldRejectInvalidAuditData() {
    // Reason must follow the expected uppercase code format.
    assertThrows(
        DataIntegrityViolationException.class,
        () -> insert("FAILURE", "not a valid reason", null)
    );

    // Every non-success event must specify a reason.
    assertThrows(
        DataIntegrityViolationException.class,
        () -> insert("FAILURE", null, null)
    );

    // INET accepts network addresses, but the audit trail only permits hosts.
    assertThrows(
        DataIntegrityViolationException.class,
        () -> insert("DENIED", "FORBIDDEN", "1.2.3.4/24")
    );
  }

  @Test
  @DisplayName("Should deduplicate repeated rate-limited login audit events")
  void shouldDeduplicateRepeatedLoginBlocks() throws Exception {
    final int maxFailedAttempts =
        loginRateLimitProperties.maxFailedAttempts();

    for (int i = 0; i < maxFailedAttempts; i++) {
      login(wrongPassword)
          .andExpect(status().isUnauthorized());
    }

    final ResultActions firstBlocked = login(wrongPassword)
        .andExpect(status().isTooManyRequests());

    final UUID firstCorrelationId = correlationIdOf(firstBlocked);

    final ResultActions repeatedBlocked = login(wrongPassword)
        .andExpect(status().isTooManyRequests());

    final UUID repeatedCorrelationId = correlationIdOf(repeatedBlocked);

    final Map<String, Object> row = single("LOGIN_BLOCKED");

    assertEquals("DENIED", row.get("outcome"));
    assertEquals("ANONYMOUS", row.get("actor_type"));
    assertNull(row.get("actor_user_id"));
    assertNull(row.get("actor_username"));
    assertEquals("AUTHENTICATION", row.get("entity_type"));
    assertEquals(
        usernamePseudonymizer.pseudonymize(username),
        row.get("entity_id")
    );
    assertEquals("RATE_LIMIT_USERNAME_AND_IP", row.get("reason"));
    assertEquals(429, row.get("http_status"));
    assertEquals(CLIENT_IP, row.get("ip_address_text"));
    assertEquals(firstCorrelationId, row.get("correlation_id"));

    assertEquals(
        1,
        countLoginBlockedEventsForCurrentUser()
    );

    assertEquals(0, countHttpRequestEvents(firstCorrelationId));
    assertEquals(0, countHttpRequestEvents(repeatedCorrelationId));
  }

  private void insert(
      String outcome,
      String reason,
      String ipAddress
  ) {
    jdbcTemplate.update(
        """
        INSERT INTO audit.audit_events
            (event_type, outcome, actor_type, entity_type, entity_id,
             reason, ip_address)
        VALUES (
            'OPERATION_FAILED',
            ?,
            'ANONYMOUS',
            'ENDPOINT',
            ?,
            ?,
            ?::inet
        )
        """,
        outcome,
        "constraint-test-" + UUID.randomUUID(),
        reason,
        ipAddress
    );
  }

  /**
   * Finds an event associated with the current test user.
   *
   * <p>Failed and blocked login events are located using their HMAC
   * pseudonym. Other events retain their existing username lookup behavior.
   *
   * @param eventType event type to search for
   * @return the matching audit event
   */
  private Map<String, Object> single(String eventType) {
    final List<Map<String, Object>> rows;

    if (isPseudonymizedLoginEvent(eventType)) {
      rows = jdbcTemplate.queryForList(
          """
          SELECT audit_events.*,
                 host(ip_address) AS ip_address_text
          FROM audit.audit_events
          WHERE event_type = ?
            AND actor_username IS NULL
            AND entity_id = ?
          """,
          eventType,
          usernamePseudonymizer.pseudonymize(username)
      );
    } else {
      rows = jdbcTemplate.queryForList(
          """
          SELECT audit_events.*,
                 host(ip_address) AS ip_address_text
          FROM audit.audit_events
          WHERE event_type = ?
            AND (actor_username = ? OR entity_id = ?)
          """,
          eventType,
          username,
          username
      );
    }

    assertEquals(
        1,
        rows.size(),
        "Rows for " + eventType + ": " + rows
    );

    return rows.getFirst();
  }

  private boolean isPseudonymizedLoginEvent(String eventType) {
    return "LOGIN_FAILURE".equals(eventType)
        || "LOGIN_BLOCKED".equals(eventType);
  }

  /**
   * Finds the HTTP completion event using its correlation ID.
   *
   * <p>Login requests are anonymous at the HTTP layer, so their completion
   * event is located using the correlation ID returned by the API.
   *
   * @param correlationId correlation ID returned by the API
   * @return the matching HTTP request event
   */
  private Map<String, Object> singleHttpRequest(UUID correlationId) {
    final List<Map<String, Object>> rows = jdbcTemplate.queryForList(
        """
        SELECT audit_events.*,
               host(ip_address) AS ip_address_text
        FROM audit.audit_events
        WHERE event_type = 'HTTP_REQUEST_COMPLETED'
          AND correlation_id = ?
        """,
        correlationId
    );

    assertEquals(
        1,
        rows.size(),
        "HTTP request events for correlation ID "
            + correlationId + ": " + rows
    );

    return rows.getFirst();
  }

  private int countHttpRequestEvents(UUID correlationId) {
    final Integer count = jdbcTemplate.queryForObject(
        """
        SELECT count(*)
        FROM audit.audit_events
        WHERE event_type = 'HTTP_REQUEST_COMPLETED'
          AND correlation_id = ?
        """,
        Integer.class,
        correlationId
    );

    return count == null ? 0 : count;
  }

  private int countHttpRequestEvents() {
    final Integer count = jdbcTemplate.queryForObject(
        """
        SELECT count(*)
        FROM audit.audit_events
        WHERE event_type = 'HTTP_REQUEST_COMPLETED'
        """,
        Integer.class
    );

    return count == null ? 0 : count;
  }

  private int countLoginBlockedEventsForCurrentUser() {
    final Integer count = jdbcTemplate.queryForObject(
        """
        SELECT count(*)
        FROM audit.audit_events
        WHERE event_type = 'LOGIN_BLOCKED'
          AND actor_username IS NULL
          AND entity_id = ?
        """,
        Integer.class,
        usernamePseudonymizer.pseudonymize(username)
    );

    return count == null ? 0 : count;
  }

  private UUID correlationIdOf(ResultActions result) throws Exception {
    final String header = result.andReturn()
        .getResponse()
        .getHeader(CorrelationIdFilter.CORRELATION_ID_HEADER);

    assertNotNull(header, "Correlation ID response header is missing");

    return UUID.fromString(header);
  }

  private ResultActions login(String password) throws Exception {
    return mockMvc.perform(post(LOGIN_PATH)
        .contentType(MediaType.APPLICATION_JSON)
        .content(
            """
            {
                "username": "%s",
                "password": "%s"
            }
            """.formatted(username, password)
        )
        .with(request -> {
          request.setRemoteAddr(CLIENT_IP);
          return request;
        }));
  }

  private String loginAndGetToken() throws Exception {
    final String json = login(currentPassword)
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();

    return read(json, "$.token");
  }
}
