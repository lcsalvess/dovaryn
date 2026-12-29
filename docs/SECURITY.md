# Security

## Authentication and Authorization

The API is stateless. Clients authenticate through `POST /api/v1/auth/login` and send the returned token in every request:

```http
Authorization: Bearer <token>
```

| Aspect                  | Behavior                                                                                                                                                                                                                              |
| ----------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Token                   | JWT signed with HMAC (key of at least 256 bits), valid for 1 hour by default                                                                                                                                                          |
| Token validation        | When a non-empty Bearer token is supplied, its signature, expiration, and issuer (`core.security.jwt.issuer`) are verified on every request, except for the login endpoint and, when scraping is enabled, `/actuator/prometheus`.     |
| Token version           | The `tv` claim is required and must be a non-negative integer within the supported integer range. It must match the user's `token_version` in the database. Missing, malformed, or mismatched versions result in `401 Unauthorized`.  |
| Token revocation        | Password changes, user deactivation, role changes, and logout increment `token_version`, invalidating all previously issued tokens.                                                                                                   |
| User status             | The user is loaded from the database whenever a Bearer token is validated. A deactivated user is rejected with `401 Unauthorized`.                                                                                                    |
| Login of inactive users | Same `401 Unauthorized` status and message as wrong credentials, with a password check against a dummy hash to keep the response time similar.                                                                                        |
| Startup check           | The application does not start if `JWT_SECRET` is missing, is not valid Base64, or is too short.                                                                                                                                      |
| Public routes           | `POST /api/v1/auth/login`, `/actuator/health/liveness`, `/actuator/health/readiness`, and OpenAPI routes only when enabled in the `local` profile and `prod` is not active (`/swagger-ui/**`, `/swagger-ui.html`, `/v3/api-docs/**`). |
| Metrics scraping        | `/actuator/prometheus` accepts only the dedicated HTTP Basic credential, and only when scraping is enabled. See [Prometheus Metrics Scraping](#prometheus-metrics-scraping).                                                          |
| Authenticated routes    | `GET /api/v1/users/me`, `PATCH /api/v1/auth/password`, and `POST /api/v1/auth/logout` are available to any authenticated user, regardless of role.                                                                                    |
| Protected routes        | Endpoints explicitly configured with authorization rules require a valid token and the role assigned to the endpoint. Unmatched routes are denied by default.                                                                         |
| Invalid token           | `401 Unauthorized` (invalid, expired, revoked, or malformed token).                                                                                                                                                                   |
| Infrastructure failure  | `503 Service Unavailable` when the user cannot be loaded because the database is unavailable, so a valid token is not reported as invalid.                                                                                            |
| Insufficient role       | `403 Forbidden`, returned as JSON by `RestAccessDeniedHandler`.                                                                                                                                                                       |

### Access by Role

| Role       | Allowed operations                                                                                                                                                                                                          |
| ---------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `ADMIN`    | Create, list, deactivate, and reactivate other users, and change their roles; `/actuator/health`, `/actuator/info`, and `/actuator/metrics`. An administrator cannot deactivate their own account or change their own role. |
| `EMPLOYEE` | Client and account management, deposits, withdrawals, transfers, and transaction history; `/actuator/health` and `/actuator/info`.                                                                                          |
| `AUDITOR`  | Read-only access to the audit trail through `GET /api/v1/audit-events`, including filtering, pagination, and sorting. No user administration, financial operations, or transaction history access.                          |

Roles are not hierarchical: `ADMIN`, `EMPLOYEE`, and `AUDITOR` have separate permissions.

`ADMIN` is responsible for user administration and cannot perform business operations or access transaction history. An administrator cannot deactivate their own account or change their own role, but may change their own password.

`EMPLOYEE` performs business operations and may access transaction history, but cannot administer users or read the audit trail.

`AUDITOR` can read the audit trail through the dedicated audit endpoint, but cannot perform business operations, access transaction history, or administer users.

The liveness and readiness endpoints are publicly accessible for infrastructure health probes. The aggregate `/actuator/health` endpoint and `/actuator/info` require `ADMIN` or `EMPLOYEE` access, while `/actuator/metrics` requires `ADMIN`. Health details are exposed only to authorized requests. No application role grants access to `/actuator/prometheus`.

Changing one's own password is available to every authenticated user. The current user profile endpoint is available to all authenticated roles. The audit API is read-only, and the database enforces the append-only nature of audit records. All requests without an explicit authorization rule are denied by default.

---

## Prometheus Metrics Scraping

`/actuator/prometheus` exposes the application metrics in the Prometheus format. It has its own security filter chain, isolated from JWT authentication and from the application users.

| Aspect            | Behavior                                                                                                               |
| ----------------- | ---------------------------------------------------------------------------------------------------------------------- |
| Default           | Disabled. No request can read the metrics: anonymous requests receive `401` and authenticated users `403`.             |
| Authentication    | HTTP Basic with a single technical credential, held in memory as a BCrypt hash. It is not a database user.             |
| Isolation         | Application users and JWTs are not accepted, and the scraping credential does not authenticate on any API route.       |
| Rejected requests | `401 Unauthorized` for missing or wrong credentials.                                                                   |
| Startup check     | When enabled, the application does not start if the scraping password is missing or does not have the required format. |

### Configuration

| Environment variable         | Default | Description                                         |
| ---------------------------- | ------- | --------------------------------------------------- |
| `PROMETHEUS_SCRAPE_ENABLED`  | `false` | Enables the scraping endpoint                       |
| `PROMETHEUS_SCRAPE_PASSWORD` | —       | 32 random bytes encoded as unpadded URL-safe Base64 |

The technical username is fixed as `prometheus` in `PrometheusSecurityConfig`.
The scraping password is configurable through an environment variable.

Generate a different password for each environment.

**Windows (PowerShell):**

```powershell
$bytes = [byte[]]::new(32)
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()

try {
    $rng.GetBytes($bytes)
}
finally {
    $rng.Dispose()
}

$encodedPassword = [Convert]::ToBase64String($bytes)

$env:PROMETHEUS_SCRAPE_ENABLED = "true"
$env:PROMETHEUS_SCRAPE_PASSWORD = $encodedPassword.TrimEnd([char]'=').Replace('+', '-').Replace('/', '_')

[Array]::Clear($bytes, 0, $bytes.Length)
```

**Linux / macOS:**

```bash
export PROMETHEUS_SCRAPE_ENABLED=true
export PROMETHEUS_SCRAPE_PASSWORD="$(openssl rand -base64 32 | tr '+/' '-_' | tr -d '=')"
```

Prometheus must use the fixed username `prometheus` and the same password in the `basic_auth` section of its scrape configuration. To rotate the password, update both sides and restart them.

The application validates the format and size of the password, not how it was generated. Always use a cryptographically secure generator.

### Design Trade-offs

- **Low BCrypt cost.** The credential is verified on every authenticated scrape. Credentialed authentication attempts also require password verification. A cost of 4 limits the CPU spent per attempt, which is acceptable only because the password is expected to have 256 bits of entropy.
- **No rate limit or audit.** Attempts on this endpoint are neither limited nor recorded in `audit_events`. Restrict it to the trusted observability network.
- **Transport.** HTTP Basic only encodes the credential. Use TLS whenever the traffic leaves the local machine or a trusted network.

### Local Observability Stack

- Prometheus and Grafana publish their ports on `127.0.0.1` only. Prometheus has no authentication of its own.
- Grafana disables anonymous access and self-registration.
- Passwords are mounted as Compose secrets from `.secrets`, which is ignored by Git. They are stored in plain text on the host.
- Container images are pinned by digest.

> [!WARNING]
> Never commit the scraping password to the repository, and do not expose `/actuator/prometheus` to the public internet.

---

## Audit of Security Events

Authentication and access outcomes are recorded in the append-only `audit_events` table, in addition to the business events described in [Audit Trail](BUSINESS_RULES.md#audit-trail).

| Event                    | Recorded when                                      | Outcome                                                         | Reason                                                                                                  |
| ------------------------ | -------------------------------------------------- | --------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------- |
| `LOGIN_SUCCESS`          | Credentials are valid                              | `SUCCESS`                                                       | —                                                                                                       |
| `LOGIN_FAILURE`          | Credentials are invalid or the account is disabled | `FAILURE`                                                       | `INVALID_CREDENTIALS` or `ACCOUNT_NOT_ENABLED`                                                          |
| `LOGIN_BLOCKED`          | A login rate limit rejects the request             | `DENIED`                                                        | `RATE_LIMIT_CLIENT_IP`, `RATE_LIMIT_USERNAME_AND_IP`, `RATE_LIMIT_USERNAME`, or `RATE_LIMIT_USER_ID`    |
| `HTTP_REQUEST_COMPLETED` | A relevant request finishes (see the rules below)  | `SUCCESS` (2xx/3xx), `DENIED` (401/403/429), `FAILURE` (others) | `UNAUTHORIZED`, `FORBIDDEN`, `RATE_LIMIT_EXCEEDED`, a stable code for known failures, or a generic code |

- **Which requests.** Successful state-changing requests of authenticated users, every failed request of an authenticated user, and login requests except 429. Successful reads, anonymous rejections outside the login endpoint (including invalid or expired tokens), and requests outside `/api/v1` are not recorded.
- **Data minimization.** Records never contain request bodies, passwords, tokens, exception messages, or class names. The entity of an HTTP event is `<METHOD> <route pattern>`; path parameters are not stored. Failed and blocked login events do not persist the attempted username in plaintext. Instead, the username is pseudonymized using HMAC-SHA-256 before being stored in `entity_id`.
- **Client IP.** The IP comes from `request.getRemoteAddr()`, like the login rate limiter. With `server.request.header.forwarded.strategy=none`, events recorded behind a reverse proxy show the proxy address unless forwarded headers are configured.
- **Access.** Only `AUDITOR` can read these events, through `GET /api/v1/audit-events`.

### Growth Control

The audit table is append-only, so client-controlled events must have bounded growth. Repeated HTTP client errors (4xx, except 401) are deduplicated by actor, IP, HTTP method, endpoint, status, and reason within a one-minute window. `LOGIN_BLOCKED` events are deduplicated using a key determined by the rate-limit scope.

Deduplication uses separate in-memory Caffeine caches for each category, each limited to 10,000 keys. Entries may be evicted before the end of the one-minute window under high cardinality. Deduplication state is local to each application instance and is cleared on restart.

Requests rejected before MVC dispatch keep only known resources and actions in the path (other segments become `{id}`, unknown resources `/api/v1/{unmatched}`), and unknown HTTP methods are stored as `OTHER`. Failed logins are bounded by the login rate limiter, and `LOGIN_BLOCKED` is recorded once per deduplication key within the configured window.

API route definitions are centralized in `ApiRouteCatalog`, which is shared by `SecurityConfig` and `AuditEndpointPathSanitizer`. New routes or route segments must be added or updated there to keep authorization and audit path sanitization consistent.

### Best-Effort Writes

These events are written in their own transaction and never change the response. A failed write is logged and counted in `audit.detached.write.failures`. After a database availability or timeout failure, writes are skipped for 5 seconds, so a database outage does not add a connection timeout to every request. Failures caused by the record itself do not start this pause.

Business events remain fail-closed and are written in the operation's transaction.

Failures to pseudonymize the attempted username in `LOGIN_FAILURE` and `LOGIN_BLOCKED` events do not change the response either. The event is still written with the `UNKNOWN` entity identifier, and the failure is counted in `audit.detached.pseudonymization.failures`, separately from `audit.detached.write.failures`. An increase in this counter indicates a key or cryptographic provider problem and should trigger an alert.

### Failed Login Username Pseudonymization

The attempted username in `LOGIN_FAILURE` and `LOGIN_BLOCKED` events is pseudonymized before the audit record is written. This prevents accidental disclosure when someone enters a password or another sensitive value in the username field.

These events use the following audit fields:

| Field            | Value                                                       |
| ---------------- | ----------------------------------------------------------- |
| `actor_type`     | `ANONYMOUS`                                                 |
| `actor_user_id`  | `NULL`                                                      |
| `actor_username` | `NULL`                                                      |
| `entity_type`    | `AUTHENTICATION`                                            |
| `entity_id`      | HMAC-SHA-256 pseudonym of the normalized attempted username |

The pseudonym is generated using HMAC-SHA-256 with a dedicated secret key. Before calculation, the username is normalized by trimming whitespace and converting it to lowercase using `Locale.ROOT`. A domain-separation prefix identifies this specific audit use.

The stored identifier follows this format:

```text
hmac-sha256:v1:<base64url-encoded-digest>
```

The Base64 URL-safe digest is stored without padding.

The properties of this approach are:

- **No plaintext username.** The original attempted username is not stored in `actor_username` or `entity_id` for failed or blocked login events.
- **Deterministic correlation.** The same normalized username produces the same pseudonym when calculated with the same key. This allows repeated attempts to be correlated in the audit trail without retaining the original value.
- **Non-reversible identifier.** The HMAC output does not provide a mechanism to recover the original username. However, this is pseudonymization, not anonymization: records containing the same pseudonym remain linkable.
- **Successful login behavior.** `LOGIN_SUCCESS` continues to record the authenticated user's real username and user ID because the identity has been verified.
- **Missing username.** If no usable username is available for pseudonymization, or if pseudonymization fails, the audit recorder uses the `UNKNOWN` entity identifier.

### Pseudonymization Key Management

The pseudonymization key is independent of `JWT_SECRET` and must be managed as a separate secret.

| Environment | Environment variable   |
| ----------- | ---------------------- |
| Local       | `AUDIT_LOCAL_HMAC_KEY` |
| Test        | `AUDIT_TEST_HMAC_KEY`  |
| Production  | `AUDIT_PROD_HMAC_KEY`  |

Key requirements:

- The key must be Base64-encoded and decode to at least 32 bytes (256 bits).
- A different randomly generated key must be used for each environment.
- Local and production keys must be provided through their environment-specific secret-management mechanisms.
- The application must not start if the key is missing, invalid Base64, or shorter than 32 decoded bytes.
- The key must not be reused as the JWT signing secret or for unrelated cryptographic purposes.

> [!WARNING]
> Never commit local or production keys to the repository. In CI, the GitHub Actions workflow generates the test key ephemerally for each run, so no test key is stored in the repository.

To run the tests locally, generate your own test key as described in the [Development Guide](DEVELOPMENT.md#test-database-setup).

The key must remain stable for as long as consistent pseudonyms across audit records are required.

**Key rotation:** replacing the key changes the pseudonym generated for a given username. Consequently, records created before and after rotation will no longer share the same identifier. Existing append-only audit records are not rewritten. Key rotation should therefore be planned and documented, with the rotation date and operational reason recorded through the appropriate change-management process.

The key is a sensitive secret. Access must be restricted to the application environments that need it, and it must not appear in application logs, diagnostic output, or error messages.

---

## Login Rate Limiting

Each login request that reaches the authentication flow is evaluated by up to three independent controls, checked in this order. Processing stops at the first rejection. Any rejection returns `429 Too Many Requests` with a `Retry-After` header.

| Control           | Default                                                 | Key                    | Purpose                                             |
| ----------------- | ------------------------------------------------------- | ---------------------- | --------------------------------------------------- |
| IP bucket         | 20 tokens, refilled at 20 per minute                    | Client IP              | Limits the request rate of one client               |
| Username + IP     | 5 attempts per 15-minute window, then a 15-minute lock  | Username and client IP | Stops password guessing from one address            |
| Username (any IP) | 50 attempts per 15-minute window, then a 15-minute lock | Username               | Contains guessing distributed across many addresses |

How it behaves:

- **Atomic counting:** an attempt is counted *before* the password is checked, so parallel requests cannot exceed the limit while BCrypt is running. The attempt that reaches the limit is still evaluated; the next one is rejected.
- **What counts:** wrong passwords, unknown usernames, and inactive accounts, all with the same response. Unknown usernames are tracked like existing ones, so the limiter does not reveal which usernames exist.
- **What does not count:** an attempt that cannot be evaluated because of an infrastructure failure (for example, the database is down) is cancelled in the username/IP and username counters, rather than being counted as a failed credential attempt. The IP bucket token is not refunded.
- **Successful login:** clears the counters of that username, for that IP and across all IPs.
- **Requests that fail validation** (`400 Bad Request`, such as a blank username) never reach the limiter. The IP bucket, on the other hand, is consumed by every login request that reaches it, successful or not.
- **While locked,** even the correct password is rejected until the lock ends. A lock is never extended by further attempts.

### Design Trade-offs

- **Why the lock includes the IP.** A lock keyed only by username lets anyone who knows a username (for example `admin`) lock that user out indefinitely. Keyed by username and IP, a wrong-password attacker only locks their own address, and the legitimate user can still sign in from another one. The higher per-username limit still stops distributed guessing. An attacker with many addresses can reach it and lock a username for 15 minutes, which is the accepted cost; the `username` rejection metric makes this visible.
- **Client IP.** The limiter uses `request.getRemoteAddr()`. Behind a reverse proxy or load balancer, every client appears with the proxy's address and they all share one IP bucket (20 requests per minute in total). To use the original address, set `PROXY_IP_HEADER` (for example `X-Forwarded-For`) and `TRUSTED_PROXIES` (a regular expression with the proxy IPs). The header is only honored for requests coming from a trusted proxy; without `TRUSTED_PROXIES` it is ignored.
- **IPv6.** Each address is limited individually, so a client holding a whole IPv6 prefix can rotate addresses. The per-username limit still applies. The limiter checks an allowed-character pattern rather than fully parsing an IP address: blank values use the `unknown` bucket, while strings containing disallowed characters share the `invalid` bucket.
- **Memory and eviction.** State is kept in Caffeine caches limited to `core.security.login.maximum-tracked-keys` entries (100000 by default). When a cache is full, Caffeine may evict entries, which ends a lock earlier than expected. This needs a flood of distinct usernames or addresses; size the limit accordingly and rate-limit at the edge when the API is exposed to the internet.
- **Local state.** The state is not shared between application instances and is cleared when the application restarts.

> [!WARNING]
> Never trust the header without restricting the proxies, or any client can forge their address.

### Configuration

| Property                                               | Default  | Description                                                                              |
| ------------------------------------------------------ | -------- | ---------------------------------------------------------------------------------------- |
| `core.security.login.ip-capacity`                      | `20`     | Capacity of the IP bucket                                                                |
| `core.security.login.ip-refill-period`                 | `1m`     | Period in which the IP bucket is fully refilled                                          |
| `core.security.login.max-failed-attempts`              | `5`      | Attempts per username and IP before the lock                                             |
| `core.security.login.max-failed-attempts-per-username` | `50`     | Attempts per username, all IPs, before the lock (must be at least `max-failed-attempts`) |
| `core.security.login.failure-window`                   | `15m`    | Window in which attempts are added up                                                    |
| `core.security.login.lock-duration`                    | `15m`    | Duration of a lock                                                                       |
| `core.security.login.maximum-tracked-keys`             | `100000` | Maximum entries kept per cache                                                           |

Invalid values stop the application at startup.

### Monitoring

Each rejection increments the `security.rate_limit.rejected` counter, tagged by `operation` (`login` or `password_change`) and `scope` (`client_ip`, `username_ip`, `username`, or `user_id`), and logs a warning with the operation, the scope, and the subject (the client IP, or `user:<id>` for password changes). Usernames are not logged. A rise in `username` rejections indicates a distributed attack or a locked-out account; a rise in `password_change` rejections (scope `user_id`) indicates someone guessing the current password with a valid token.

This counter replaces the former `login.rate_limit.rejected`, which was tagged by `reason`. Update dashboards and alerts accordingly.

---

## Password Change Rate Limiting

`PATCH /api/v1/auth/password` confirms the current password, so a stolen or left-open token could otherwise be used to guess it without limit. The endpoint therefore reuses the login limiter with a separate counter per authenticated user.

- **Same limits as the login.** It uses `max-failed-attempts`, `failure-window`, and `lock-duration` from the table above: 5 wrong current passwords per 15-minute window, then a 15-minute lock answered with `429 Too Many Requests` and a `Retry-After` header.
- **Independent from the login.** The counter has its own key (`password-change:<user id>`). Wrong current passwords do not lock the user out of the login, and login failures do not block a password change.
- **Atomic counting.** As in the login, the attempt is counted *before* the password is checked, so parallel requests cannot exceed the limit while BCrypt is running. The attempt that reaches the limit is still evaluated; the next one is rejected.
- **Reset and cancellation.** A failed current-password verification remains counted. If the user lookup or current-password verification cannot be completed because of an exception, the reserved attempt is cancelled. Once the current password is confirmed, the counter is reset; a later transaction rollback does not restore the previous in-memory counter state.
- **Accepted cost.** Someone holding the token can lock the owner's password change for 15 minutes. The login is not affected.
- **Local state.** Like the login limiter, the state is in memory, is not shared between instances, and is cleared on restart.
