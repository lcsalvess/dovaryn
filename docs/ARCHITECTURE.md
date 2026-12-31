# Architecture

The application follows a modular layered architecture. Responsibilities are separated into packages for HTTP handling, application services, persistence, integrations, configuration, and shared infrastructure. Domain-specific components are grouped by responsibility within those layers.

---

## Package Structure

The tree highlights the main architectural boundaries. Internal implementation packages are intentionally omitted where they do not add useful context at this level.

```text
src/main/java/com/lcsalvess/dovaryn
├── api/                    # Central API route catalog
├── bootstrap/              # Application startup and initial administrator creation
├── config/                 # Spring configuration and bean declarations
│   ├── audit/              # Audit recording and web configuration
│   └── security/           # JWT, HTTP, and Prometheus scraping security
├── context/                # Shared execution context
│   └── correlation/        # Correlation ID context management
├── dto/                    # API data-transfer objects
│   ├── request/            # Incoming request DTOs, organized by domain
│   └── response/           # Outgoing response DTOs, organized by domain
├── entity/                 # Persistence entities and domain enums
│   ├── account/
│   ├── address/
│   ├── audit/              # Audit events and query snapshots
│   ├── client/
│   ├── transaction/
│   └── user/
├── event/                  # Domain operation events and event listeners
├── exception/              # Business, persistence, security, and validation exceptions
├── external/               # Integrations with external systems
│   └── address/            # Address-provider adapters and lookup orchestration
├── pagination/             # Pagination, sort whitelisting, and tie-breakers
├── properties/             # Typed application configuration properties
│   ├── audit/
│   └── security/
├── repository/             # Persistence repositories and query support
│   ├── audit/              # Audit event and audit snapshot repositories
│   ├── idempotency/        # Transaction idempotency persistence
│   ├── operations/         # Job execution history (JDBC)
│   ├── specification/      # Dynamic query specifications and filters
│   └── transaction/
│       └── reconciliation/ # Balance reconciliation repository and projections
├── serialization/          # Custom JSON serialization
├── service/                # Application services and business logic
│   ├── account/            # Account operations and locking
│   ├── address/            # Address-resolution application logic
│   ├── audit/              # Audit recording, queries, policies, and snapshots
│   │   ├── query/          # Audit query dispatching and snapshots
│   │   └── recording/      # Detached audit recording and supporting components
│   ├── client/             # Client operations and persistence orchestration
│   ├── operations/         # Job execution recording and startup recovery
│   ├── security/           # Authentication, JWT, password changes, and rate limiting
│   │   ├── authentication/
│   │   ├── jwt/
│   │   └── ratelimit/
│   ├── transaction/        # Financial operations
│   │   ├── idempotency/    # Idempotency coordination and cleanup
│   │   ├── query/          # Transaction history queries
│   │   ├── reconciliation/ # Balance reconciliation and startup recovery
│   │   └── yield/          # Daily savings yield processing
│   └── user/               # User administration and employee ID generation
├── util/                   # Shared cross-cutting utilities
├── validation/             # Custom Bean Validation constraints and validators
└── web/                    # HTTP entry points and web infrastructure
    ├── audit/              # HTTP audit filter and request/failure support
    ├── controller/         # REST endpoints and HTTP request mapping
    │   ├── account/
    │   ├── audit/
    │   ├── authentication/
    │   ├── client/
    │   ├── transaction/
    │   └── user/
    ├── filter/             # General-purpose HTTP filters, including correlation ID propagation
    ├── handler/            # Global HTTP exception handling and error response mapping
    └── security/           # JWT authentication and HTTP security handlers
```

The tree above describes production code under `src/main/java`. Tests are organized separately under `src/test/java/com/lcsalvess/dovaryn` into `architecture`, `integration`, `support`, and `unit` packages. The isolated `com.lcsalvess.securityprobetest` package contains test-only security probe code and is not part of the application runtime packages.

---

## Background Execution

Startup recovery tasks for daily yield processing, transaction idempotency cleanup, and balance reconciliation use the dedicated `startupRecoveryExecutor`. This keeps startup recovery separate from the `applicationTaskExecutor`, which is used for Spring MVC asynchronous request handling.

The `startupRecoveryExecutor` has one worker thread and a queue capacity of two tasks. Recovery tasks are submitted asynchronously after `ApplicationReadyEvent` and are disabled in the `test` profile.

---

## Observability

The API publishes metrics through Micrometer. Prometheus and Grafana are optional external services defined in `compose.yaml`, with their configuration under `monitoring/`. The application does not depend on them to run.

```mermaid
flowchart LR
    api["Dovaryn API<br/>/actuator/prometheus"]
    prometheus["Prometheus<br/>Scraping and alert rules"]
    grafana["Grafana<br/>Provisioned dashboard"]
    prometheus -- "HTTP Basic scrape" --> api
    grafana -- "PromQL queries" --> prometheus
```

`/actuator/prometheus` is handled by a dedicated Spring Security filter chain, ordered before the application chain and enabled only when `core.security.prometheus.enabled=true`.

---

## Request Flow

The diagram below shows the simplified request/response path, from the servlet filter layer and Spring Security through controller and service execution to persistence, external integrations, and response generation.

```mermaid
flowchart TB
    client["Client<br/>HTTP request"]
    auditFilter["AuditTrailFilter<br/>Servlet filter outside the Spring Security chain"]
    security["Spring Security filter chain<br/>Correlation ID, JWT authentication, and authorization"]
    controller["REST Controller<br/>Request binding and validation"]
    service["Service Layer<br/>Business rules and transaction management"]
    repositories["Persistence<br/>Repositories"]
    database[("PostgreSQL")]
    integration["Address Integration"]
    providers["ViaCEP / BrasilAPI"]
    events["Application Events<br/>Audit and post-commit listeners"]
    result["Business operation result"]
    response["HTTP response"]

    client --> auditFilter --> security --> controller --> service
    service --> repositories --> database
    service --> integration --> providers
    service --> events
    service --> result --> controller --> response
```

On successful execution, the service returns the operation result to the controller. The controller maps it to a response DTO and produces the HTTP response.

---

## Audit Recording

Audit events follow two recording paths, depending on whether the event belongs to the business operation's transaction.

### Recording Paths

| Recording path                    | Transaction behavior                                                                                                        | Failure behavior                                                              | Main components                                                                              |
| --------------------------------- | --------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------- |
| In-transaction business events    | `AuditService#recordSuccess` uses `Propagation.MANDATORY`; the audit event participates in the active business transaction. | A failure to write the event prevents the business operation from committing. | `AuditService`, the in-transaction audit event listener, and the audit repository.           |
| Detached security and HTTP events | `AuditService#recordDetached` uses `REQUIRES_NEW` for a separate transaction.                                               | Best-effort. A recording failure does not change the original HTTP response.  | `AuditTrailRecorder`, `AuditEventFactory`, `AuditEventDeduplicator`, and `AuditEventWriter`. |

`AuditTrailRecorder` orchestrates detached recording of login events and HTTP outcomes. Its supporting components have separate responsibilities:

- `AuditEventFactory` builds the audit records.
- `AuditEventDeduplicator` suppresses repeated events within the configured window.
- `AuditEventWriter` persists the records and pauses writes after database availability failures.

> [!WARNING]
> `AuditTrailRecorder` must not be called from inside an active business transaction.

### Audit Trail Filter

`AuditTrailFilter` is registered as a servlet filter with `Ordered.HIGHEST_PRECEDENCE + 10`, outside the Spring Security filter chain. It records the request outcome in a `finally` block, allowing it to observe the final status of 401 and 403 responses produced by the security handlers, as well as requests whose filter chain throws an exception.

The filter delegates specific decisions to supporting components:

- `AuditRequestSelectionPolicy` decides whether a request should be recorded.
- `AuditEndpointPathSanitizer` resolves the sanitized path stored in the audit event.
- `AuditFailureReasonMapper` resolves the failure reason.

Three details connect the filter to the rest of the request lifecycle:

1. **Authenticated user information:** the `SecurityContext` has already been cleared when the audit filter records the outcome. Therefore, `JwtAuthenticationFilter` stores the authenticated user in a request attribute (`AuditRequestAttributes`).
2. **Exception information:** `AuditExceptionCaptureResolver` is registered as the first `HandlerExceptionResolver`. It stores the exception in a request attribute and returns `null`, allowing `GlobalExceptionHandler` to build the HTTP response.
3. **Correlation ID:** `CorrelationIdFilter` runs inside the Spring Security chain. The outer audit filter therefore reads the correlation ID from the response header rather than from the MDC.

---

## Audit Queries

`AuditEventQueryService` is a deliberately non-transactional dispatcher:

- Without an `X-Audit-Snapshot` header, it calls `AuditEventQuerySnapshotService#createSnapshot`.
- With an `X-Audit-Snapshot` header, it calls `AuditEventQuerySnapshotService#findPage`.

Keeping this branch in the dispatcher allows each operation to run through its Spring proxy, so its own transaction settings (`REQUIRES_NEW` and `REPEATABLE_READ`) apply. Calling one method from another inside the same class would bypass the proxy and its transaction interception.

Creating a snapshot reads only the matching event IDs, up to 10,001, so the service can detect a result larger than the supported 10,000-event limit. It removes the oldest active snapshots for the auditor when necessary, then stores the snapshot metadata and one item for each result position.

Subsequent page requests read the stored IDs by position and load the corresponding audit events. The snapshot is bound to the auditor and to hashes of the filters and sort order. The page number and page size may change between requests.

### Snapshot Cleanup

The scheduled `SnapshotCleanupJob` delegates expired snapshot cleanup to `SnapshotCleanupService`, which coordinates execution and metrics publication. `SnapshotCleanupOperation` performs the deletion within a transaction. PostgreSQL removes dependent snapshot items through the `ON DELETE CASCADE` foreign key.

The cleanup schedule is configurable through `core.audit.snapshot.cleanup-cron` and defaults to every five minutes. Snapshot limits are defined in `AuditEventQueryPolicy`.

---

## Error Handling

The diagram below summarizes how authentication, authorization, request validation, and application errors are converted into HTTP error responses.

```mermaid
flowchart TB
    security["Filters and Spring Security"]
    controller["REST Controller"]
    service["Service Layer"]
    securityHandlers["RestAuthenticationEntryPoint<br/>401 Unauthorized<br/><br/>RestAccessDeniedHandler<br/>403 Forbidden"]
    exceptionHandler["GlobalExceptionHandler"]
    response["Structured HTTP error response"]

    security --> securityHandlers --> response
    controller --> exceptionHandler
    service --> exceptionHandler
    exceptionHandler --> response
```

Authentication and authorization failures are handled by the Spring Security handlers. Exceptions raised during controller processing or service execution are handled by `GlobalExceptionHandler`, which maps them to the API's structured HTTP error response.
