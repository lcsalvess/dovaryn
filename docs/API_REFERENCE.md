# API Reference

## Endpoints

Full request and response schemas are available in Swagger UI when the application is running with the `local` profile.

| Method  | Endpoint                                               | Description                                         | Access        |
| ------- | ------------------------------------------------------ | --------------------------------------------------- | ------------- |
| `POST`  | `/api/v1/auth/login`                                   | Authenticate and receive a JWT                      | Public        |
| `POST`  | `/api/v1/auth/logout`                                  | Log out and invalidate all previously issued tokens | Authenticated |
| `PATCH` | `/api/v1/auth/password`                                | Change the password of the authenticated user       | Authenticated |
| `GET`   | `/api/v1/users/me`                                     | Retrieve the authenticated user's profile           | Authenticated |
| `POST`  | `/api/v1/users`                                        | Create a user                                       | `ADMIN`       |
| `GET`   | `/api/v1/users`                                        | Retrieve a paginated list of users                  | `ADMIN`       |
| `PATCH` | `/api/v1/users/{employeeId}/deactivate`                | Deactivate a user account                           | `ADMIN`       |
| `PATCH` | `/api/v1/users/{employeeId}/reactivate`                | Reactivate a user account                           | `ADMIN`       |
| `PATCH` | `/api/v1/users/{employeeId}/role`                      | Change the role of a user                           | `ADMIN`       |
| `POST`  | `/api/v1/clients`                                      | Register a client                                   | `EMPLOYEE`    |
| `GET`   | `/api/v1/clients`                                      | Retrieve a paginated list of clients                | `EMPLOYEE`    |
| `GET`   | `/api/v1/clients/{clientId}`                           | Retrieve a client by ID                             | `EMPLOYEE`    |
| `PATCH` | `/api/v1/clients/{clientId}`                           | Partially update a client                           | `EMPLOYEE`    |
| `GET`   | `/api/v1/clients/{clientId}/accounts`                  | List a client's accounts (paginated)                | `EMPLOYEE`    |
| `POST`  | `/api/v1/accounts`                                     | Create a checking or savings account                | `EMPLOYEE`    |
| `GET`   | `/api/v1/accounts`                                     | Retrieve a paginated list of accounts               | `EMPLOYEE`    |
| `GET`   | `/api/v1/accounts/{accountNumber}?digit=`              | Retrieve an account                                 | `EMPLOYEE`    |
| `PATCH` | `/api/v1/accounts/{accountNumber}?digit=`              | Cancel an account                                   | `EMPLOYEE`    |
| `POST`  | `/api/v1/transactions/deposits`                        | Deposit funds                                       | `EMPLOYEE`    |
| `POST`  | `/api/v1/transactions/withdrawals`                     | Withdraw funds                                      | `EMPLOYEE`    |
| `POST`  | `/api/v1/transactions/transfers`                       | Transfer funds between accounts                     | `EMPLOYEE`    |
| `GET`   | `/api/v1/accounts/{accountNumber}/transactions?digit=` | Retrieve an account's transaction history           | `EMPLOYEE`    |
| `GET`   | `/api/v1/transactions/{transactionCode}`               | Retrieve a transaction by its public UUID           | `EMPLOYEE`    |
| `GET`   | `/api/v1/audit-events`                                 | Search the audit trail using filters and pagination | `AUDITOR`     |

`accountNumber` must contain between 5 and 20 digits, and `digit` must contain exactly 1 digit. These constraints apply whether the values are sent in URL parameters or in request bodies.

### Authentication

The `POST /api/v1/auth/login` endpoint returns `401 Unauthorized` with a generic message for invalid credentials, a disabled account, or an unknown username. The response does not reveal whether the account exists. Authentication outcomes are recorded in the audit trail (see [Audit Trail](BUSINESS_RULES.md#audit-trail)).

Login attempts are rate limited per client IP, per username and IP, and per username (see [Login Rate Limiting](SECURITY.md#login-rate-limiting)). When a limit is reached, the endpoint returns `429 Too Many Requests` with a `Retry-After` header containing the number of seconds to wait. For example:

```http
HTTP/1.1 429 Too Many Requests
Retry-After: 900
```

`POST /api/v1/auth/logout` invalidates every token issued to the authenticated user by incrementing their `token_version`. This includes tokens issued to other sessions and devices. The endpoint requires authentication and returns `204 No Content` on success. Previously issued tokens are rejected with `401 Unauthorized`, and the user must log in again.

`PATCH /api/v1/auth/password` is available to any authenticated user and returns `204 No Content` on success. A successful password change also invalidates previously issued tokens; the user must authenticate again.

### User Administration

An administrator can deactivate other users but cannot deactivate their own account; such a request returns `403 Forbidden`. The last active administrator also cannot be deactivated; that request returns `409 Conflict`.

`PATCH /api/v1/users/{employeeId}/role` accepts a body such as:

```json
{
  "role": "AUDITOR"
}
```

The supported roles are `ADMIN`, `EMPLOYEE`, and `AUDITOR`. An administrator cannot change their own role (`403 Forbidden`), and the role of the technical `system_migration` user cannot be changed (`409 Conflict`). Requesting the role the user already has returns the user unchanged. A successful role change revokes every token issued to that user, so they must authenticate again.

When creating a HUMAN user, `fullName` is required and must not be blank. The `employeeId` is generated automatically and must not be supplied by the client.

### Financial Operations and Request Validation

The deposit, withdrawal, and transfer endpoints require an `Idempotency-Key` header containing a UUID. The key is scoped to the authenticated user. Repeating a request with the same key, operation, and payload returns the original result without applying the operation again. Reusing the key with a different operation or payload returns `409 Conflict`.

Yield is not exposed as an endpoint. It is credited automatically (see [Savings Yield](BUSINESS_RULES.md#savings-yield)) and appears in the transaction history as a `YIELD` transaction.

Request bodies are strict about JSON types. Text fields reject numbers and booleans (for example, `"accountNumber": 99999` is rejected), and monetary amounts reject strings (for example, `"amount": "100.00"` is rejected; send `100.00` as a JSON number). These type errors return `400 Bad Request`.

---

## HTTP Errors

The following table summarizes the error conditions documented for the API. It does not define a single response-body format; consult Swagger UI for the endpoint-specific response schemas.

| Status                    | Meaning                                                                                                                             | Documented examples                                                                                                                                                                                                                         |
| ------------------------- | ----------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `400 Bad Request`         | The request is malformed or contains invalid parameters, or a supplied value fails a business validation.                           | Invalid JSON types, account number or check-digit format, date ranges, filters, pagination values, or sort properties; an incorrect current password or a new password equal to the current one.                                            |
| `401 Unauthorized`        | Authentication is missing or invalid, or login credentials cannot be accepted.                                                      | Invalid, expired, revoked, or malformed bearer token; invalid credentials; disabled account; unknown username. Login failures use a generic response.                                                                                       |
| `403 Forbidden`           | The authenticated user does not have permission to perform the operation.                                                           | Insufficient role; an administrator attempting to deactivate their own account or change their own role.                                                                                                                                    |
| `404 Not Found`           | The requested resource or postal code cannot be found.                                                                              | A client requested through the client-accounts endpoint does not exist; a transaction code does not identify a transaction; an address provider reports that a postal code was not found.                                                   |
| `409 Conflict`            | The request conflicts with the current state or an existing operation.                                                              | Reusing an idempotency key with a different operation or payload; a deposit or transfer exceeding the maximum account balance; attempting to deactivate the last active administrator; attempting to change the role of `system_migration`. |
| `429 Too Many Requests`   | A rate limit has been reached.                                                                                                      | Login rate limits or password-change rate limits. The response includes `Retry-After`.                                                                                                                                                      |
| `503 Service Unavailable` | A required dependency is temporarily unavailable or an operation cannot obtain a required database lock within the configured wait. | Address lookup providers fail and none can resolve the postal code; the database is unavailable while the authenticated user is being loaded; an account operation exceeds the configured row-lock wait.                                    |

---

## Pagination, Sorting, and Filtering

List endpoints accept `page`, `size`, and `sort` (for example, `sort=balance,desc`). The maximum page size is 100; larger values are capped at 100. Sorting by a property that is not supported by the endpoint returns `400 Bad Request`.

To keep pagination deterministic, each endpoint adds a stable, unique tie-breaker when the requested sort does not already contain one. The tie-breaker is endpoint-specific. The table lists the filters, supported sort properties, default ordering, tie-breaker, and default page size for each list endpoint.

| Endpoint                                                   | Filters                                                                                                  | Sortable fields                                                                                                                   | Default sort                                 | Tie-breaker            | Default size |
| ---------------------------------------------------------- | -------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------- | ---------------------- | -----------: |
| `GET /api/v1/users`                                        | `search`, `role`, `active`                                                                               | `employeeId`, `fullName`, `username`, `email`, `role`, `active`                                                                   | `employeeId` ascending                       | `employeeId` ascending | 20           |
| `GET /api/v1/clients`                                      | `name`                                                                                                   | `id`, `name`                                                                                                                      | `id` ascending                               | `id` ascending         | 10           |
| `GET /api/v1/accounts`                                     | None                                                                                                     | `accountNumber`, `balance`, `status`, `type`                                                                                      | `accountNumber` ascending                    | `id` ascending         | 10           |
| `GET /api/v1/clients/{clientId}/accounts`                  | `type`, `status`                                                                                         | `accountNumber`, `balance`, `status`, `type`                                                                                      | `accountNumber` ascending                    | `id` ascending         | 10           |
| `GET /api/v1/accounts/{accountNumber}/transactions?digit=` | `type`, `startDate`, `endDate`                                                                           | `createdAt`, `id`, `type`, `amount`                                                                                               | `createdAt` descending, then `id` descending | `id` ascending         | 10           |
| `GET /api/v1/audit-events`                                 | `startDate`, `endDate`, `eventType`, `outcome`, `actorUserId`, `actorUsername`, `entityType`, `entityId` | `id`, `eventType`, `outcome`, `actorType`, `actorUserId`, `actorUsername`, `entityType`, `entityId`, `correlationId`, `createdAt` | `createdAt` descending, then `id` descending | `id` ascending         | 20           |

For the users endpoint, `employeeId` is unique among HUMAN users and is used as the pagination key. The internal `id` is not exposed as a sortable field or used as the tie-breaker.

### Transaction History Filters

On the transaction history endpoint, `startDate` and `endDate` use the `yyyy-MM-dd` format and are inclusive. Dates are interpreted in the `America/Sao_Paulo` timezone: `startDate` includes transactions from the beginning of that local calendar day, and `endDate` includes the entire day. The implementation uses an exclusive upper bound at the beginning of the following day.

Both dates must be between `2020-01-01` and the current date in the application timezone, and `startDate` cannot be after `endDate`. Invalid date values or ranges return `400 Bad Request`.

### Client Account Filters

For `GET /api/v1/clients/{clientId}/accounts`, `type` accepts `CHECKING` or `SAVINGS`, and `status` accepts `ACTIVE` or `CANCELLED`. Cancelled accounts are included unless the `status` filter excludes them. A client that does not exist returns `404 Not Found`. An invalid filter value or sort property returns `400 Bad Request`.

### Audit Event Queries

`GET /api/v1/audit-events` is restricted to users with the `AUDITOR` role. It returns a paginated, read-only view of the audit trail.

The endpoint supports the following optional filters:

- `startDate` and `endDate`: inclusive dates in `yyyy-MM-dd` format, interpreted in the `America/Sao_Paulo` timezone. The start date includes the beginning of that local calendar day; the end date includes the entire day, using an exclusive upper bound at the beginning of the following local calendar day. Dates must be between `2020-01-01` and the current date in the application timezone, and the start date cannot be after the end date. When both dates are provided, the inclusive range cannot exceed 366 calendar days. The 366-day limit does not apply when only one date is provided.
- `eventType`: exact event type.
- `outcome`: recorded outcome (`SUCCESS`, `FAILURE`, or `DENIED`).
- `actorUserId`: positive numeric ID of the actor.
- `actorUsername`: case-insensitive search by the beginning of the username.
- `entityType`: exact type of the affected entity.
- `entityId`: exact affected entity ID.

Each event contains `id`, `eventType`, `outcome`, `actorType`, `actorUserId`, `actorUsername`, `entityType`, `entityId`, `correlationId`, and `createdAt`. Security and HTTP events also contain `ipAddress`, `reason`, and `httpStatus`. Fields without a value are omitted from the response.

The event types currently generated are:

- Business events: `USER_CREATED`, `USER_DEACTIVATED`, `USER_REACTIVATED`, `USER_PASSWORD_CHANGED`, `USER_ROLE_CHANGED`, `CLIENT_CREATED`, `CLIENT_UPDATED`, `ACCOUNT_CREATED`, `ACCOUNT_CANCELLED`, `DEPOSIT`, `WITHDRAWAL`, and `TRANSFER`.
- System-generated yield events: `YIELD` and `YIELD_RUN`.
- Security and HTTP events: `LOGIN_SUCCESS`, `LOGIN_FAILURE`, `LOGIN_BLOCKED`, and `HTTP_REQUEST_COMPLETED`.

A relevant request can produce a business or login event and a separate `HTTP_REQUEST_COMPLETED` event with the same `correlationId`.

The `USER_FULL_NAME_POPULATED` event may still appear in historical audit records. It is retained for backward compatibility but is no longer generated by the application.

Blank optional text filters are ignored. Invalid filters, dates, pagination, or sorting parameters return `400 Bad Request`.

The default page size is 20, and the maximum is 100. The response contains the event records in `content` and pagination metadata in `page`. Sorting uses `id` as a deterministic tie-breaker when it is not already included in the requested sort.

#### Stable Pagination with Audit Snapshots

Audit events are appended continuously, so paging through a live query could repeat or skip events. To avoid this, a request without the `X-Audit-Snapshot` header materializes the matching event IDs and their order as a snapshot and returns its identifier in the `X-Audit-Snapshot` response header.

Send that header with the same filters and sort to read other pages of the same result:

- The page number and page size can change between requests; the filters and sort cannot. A different filter or sort, an unknown, expired, or malformed identifier, or a snapshot created by another auditor returns `400 Bad Request` with the same message in every case.
- A snapshot expires 15 minutes after its creation. Events recorded after the snapshot was created are not part of it. Send the request again without the header to create a new snapshot.
- A query that matches more than 10,000 events returns `400 Bad Request`. Narrow the filters or date range.
- Each auditor keeps at most 5 active snapshots. Creating another one discards the oldest; its identifier then returns `400 Bad Request`.
- A page beyond the last one is valid and returns an empty `content` array.

### Transaction History Snapshots

The account transaction history endpoint (`GET /api/v1/accounts/{accountNumber}/transactions`) supports stable pagination through the `X-Transaction-Snapshot` header.

- **First request:** Send the request without the `X-Transaction-Snapshot` header. The response includes this header with a snapshot identifier that establishes the upper transaction ID boundary for subsequent pages.
- **Subsequent requests:** Send the same `X-Transaction-Snapshot` value when requesting other pages of the same transaction history. This keeps transactions created after the initial request out of subsequent pages.
- **New snapshot:** To establish a new transaction history boundary, send a request without the `X-Transaction-Snapshot` header.
- **Invalid snapshot:** An invalid snapshot identifier returns `400 Bad Request`.

The transaction history snapshot uses an upper transaction-ID boundary. The audit snapshot described above is different: it materializes the matching event IDs and their order.

---

## Address Lookup Integration

Address lookup is not exposed as a standalone endpoint. It is performed internally by `POST /api/v1/clients` and by `PATCH /api/v1/clients/{clientId}` when address data is included. These client operations can return:

- `404 Not Found` when the postal code is not found.
- `503 Service Unavailable` when the address providers fail and none can resolve the postal code.

---

## Actuator Endpoints

| Method | Endpoint                     | Description                  | Access                           |
| ------ | ---------------------------- | ---------------------------- | -------------------------------- |
| `GET`  | `/actuator/health/liveness`  | Liveness probe (no details)  | Public                           |
| `GET`  | `/actuator/health/readiness` | Readiness probe (no details) | Public                           |
| `GET`  | `/actuator/health`           | Application health           | `EMPLOYEE`, `ADMIN`              |
| `GET`  | `/actuator/info`             | Application information      | `EMPLOYEE`, `ADMIN`              |
| `GET`  | `/actuator/metrics`          | Micrometer metrics           | `ADMIN`                          |
| `GET`  | `/actuator/prometheus`       | Metrics in Prometheus format | Scraping credential (HTTP Basic) |

The scraping endpoint is disabled by default. See [Prometheus Metrics Scraping](SECURITY.md#prometheus-metrics-scraping).

---

## Examples

### Requests

The following examples illustrate the main API workflows. Replace placeholder credentials, tokens, and identifiers with values from your own environment and API responses. The initial administrator username and password must match the values configured through `ADMIN_USERNAME` and `ADMIN_PASSWORD`.

The examples use Bash syntax. In PowerShell, call `curl.exe` instead of `curl`, replace the `\` line continuation with a backtick, and adjust the quoting of JSON bodies.

```bash
# 1. Log in as the initial admin.
curl -X POST http://localhost:8080/api/v1/auth/login \
  -H "Content-Type: application/json" \
  -d '{"username": "<admin-username>", "password": "<admin-password>"}'

# 2. Create an employee (ADMIN only; use a password that meets the password policy).
curl -X POST http://localhost:8080/api/v1/users \
  -H "Authorization: Bearer <admin-token>" \
  -H "Content-Type: application/json" \
  -d '{"fullName": "Employee Name", "username": "employee", "email": "employee@example.com", "password": "<employee-password>", "role": "EMPLOYEE"}'

# 3. Log in as the employee.
curl -X POST http://localhost:8080/api/v1/auth/login \
  -H "Content-Type: application/json" \
  -d '{"username": "employee", "password": "<employee-password>"}'

# 4. Deposit into an account (each financial request requires an idempotency key).
curl -X POST http://localhost:8080/api/v1/transactions/deposits \
  -H "Authorization: Bearer <employee-token>" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: 8e26c4a1-2f5d-4b8a-9c31-7d6e5f4a3210" \
  -d '{"accountNumber": "00001", "digit": "<account-digit>", "amount": 150.00}'

# 5. Partially update a client (only the fields sent are changed).
curl -X PATCH http://localhost:8080/api/v1/clients/1 \
  -H "Authorization: Bearer <employee-token>" \
  -H "Content-Type: application/json" \
  -d '{"phoneNumber": "11987654321", "address": {"postalCode": "01001000", "streetNumber": "100"}}'

# 6. Look up a transaction by its public code.
curl 'http://localhost:8080/api/v1/transactions/<transaction-code>' \
  -H "Authorization: Bearer <employee-token>"

# 7. Change your own password (all previously issued tokens become invalid).
curl -X PATCH http://localhost:8080/api/v1/auth/password \
  -H "Authorization: Bearer <employee-token>" \
  -H "Content-Type: application/json" \
  -d '{"currentPassword": "<current-password>", "newPassword": "<new-password>"}'

# 8. Log out using a newly issued token from a fresh login after the password change.
curl -X POST http://localhost:8080/api/v1/auth/logout \
  -H "Authorization: Bearer <fresh-employee-token>"

# 9. Deactivate a user (ADMIN only).
curl -X PATCH 'http://localhost:8080/api/v1/users/<employee-id>/deactivate' \
  -H "Authorization: Bearer <admin-token>"

# 10. Change a user's role (ADMIN only; never your own role).
curl -X PATCH 'http://localhost:8080/api/v1/users/<employee-id>/role' \
  -H "Authorization: Bearer <admin-token>" \
  -H "Content-Type: application/json" \
  -d '{"role": "AUDITOR"}'

# 11. Search audit events (AUDITOR only).
curl 'http://localhost:8080/api/v1/audit-events?startDate=2026-10-01&endDate=2026-10-26&eventType=TRANSFER&outcome=SUCCESS&page=0&size=20&sort=createdAt,desc' \
  -H "Authorization: Bearer <auditor-token>"

# 12. List the active savings accounts of a client.
curl 'http://localhost:8080/api/v1/clients/1/accounts?type=SAVINGS&status=ACTIVE' \
  -H "Authorization: Bearer <employee-token>"
```

### Responses

Transactions are returned with their public identifier; the internal database ID is not exposed in the transaction response.

Timestamp fields such as `createdAt` represent instants and are returned in ISO 8601 format in UTC, using the `Z` suffix. Clients should convert these instants to the appropriate timezone for display.

```json
{
  "transactionCode": "3f6c1d52-8a0e-4b7d-9c41-2e5a7b9d0f13",
  "type": "DEPOSIT",
  "amount": 150.00,
  "createdAt": "2026-09-30T14:32:10Z",
  "balanceAfter": 150.00
}
```

The `type` field can be `DEPOSIT`, `WITHDRAWAL`, `TRANSFER_SENT`, `TRANSFER_RECEIVED`, or `YIELD`.

Transfer transactions also include the `transferCode` shared by both legs of the transfer. The field is omitted for other transaction types:

```json
{
  "transactionCode": "7b0e4a91-5c2d-4f38-8d16-a3c9e1f20b64",
  "transferCode": "c4d8f2a6-19b3-4e57-a0d2-6f81b5e3c790",
  "type": "TRANSFER_SENT",
  "amount": 100.00,
  "createdAt": "2026-10-09T14:20:45Z",
  "balanceAfter": 100.00
}
```
