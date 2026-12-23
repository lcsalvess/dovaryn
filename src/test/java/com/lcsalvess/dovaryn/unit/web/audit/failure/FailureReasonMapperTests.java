package com.lcsalvess.dovaryn.unit.web.audit.failure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.lcsalvess.dovaryn.exception.address.AddressProviderUnavailableException;
import com.lcsalvess.dovaryn.exception.base.BusinessException;
import com.lcsalvess.dovaryn.exception.transaction.InsufficientBalanceException;
import com.lcsalvess.dovaryn.web.audit.failure.AuditFailureReasonMapper;
import java.io.Serial;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.CannotCreateTransactionException;

@DisplayName("Audit Failure Reason Mapper")
class FailureReasonMapperTests {

  @Nested
  @DisplayName("Fixed HTTP status reasons")
  class FixedHttpStatusReasonTests {

    @Test
    @DisplayName("Should map unauthorized responses to UNAUTHORIZED")
    void shouldMapUnauthorizedStatus() {
      assertEquals(
          "UNAUTHORIZED",
          AuditFailureReasonMapper.reasonOf(
              HttpStatus.UNAUTHORIZED.value(),
              null
          )
      );
    }

    @Test
    @DisplayName("Should map forbidden responses to FORBIDDEN")
    void shouldMapForbiddenStatus() {
      assertEquals(
          "FORBIDDEN",
          AuditFailureReasonMapper.reasonOf(
              HttpStatus.FORBIDDEN.value(),
              null
          )
      );
    }

    @Test
    @DisplayName("Should map too many requests to RATE_LIMIT_EXCEEDED")
    void shouldMapTooManyRequestsStatus() {
      assertEquals(
          "RATE_LIMIT_EXCEEDED",
          AuditFailureReasonMapper.reasonOf(
              HttpStatus.TOO_MANY_REQUESTS.value(),
              null
          )
      );
    }

    @Test
    @DisplayName("Should prioritize the HTTP status over the exception type")
    void shouldPrioritizeFixedStatusReason() {
      assertEquals(
          "FORBIDDEN",
          AuditFailureReasonMapper.reasonOf(
              HttpStatus.FORBIDDEN.value(),
              new InsufficientBalanceException("insufficient")
          )
      );
    }
  }

  @Nested
  @DisplayName("Business exception reasons")
  class BusinessExceptionReasonTests {

    @Test
    @DisplayName("Should use the explicit audit reason code")
    void shouldMapBusinessException() {
      assertEquals(
          "INSUFFICIENT_BALANCE",
          AuditFailureReasonMapper.reasonOf(
              HttpStatus.CONFLICT.value(),
              new InsufficientBalanceException("insufficient")
          )
      );
    }

    @Test
    @DisplayName("Should use the explicit code instead of the exception class name")
    void shouldUseExplicitCodeInsteadOfExceptionClassName() {
      assertEquals(
          "CUSTOM_STABLE_REASON",
          AuditFailureReasonMapper.reasonOf(
              HttpStatus.CONFLICT.value(),
              new CustomBusinessException()
          )
      );
    }

    @Test
    @DisplayName("Should preserve a known business reason for server errors")
    void shouldMapBusinessExceptionOnServerError() {
      assertEquals(
          "INSUFFICIENT_BALANCE",
          AuditFailureReasonMapper.reasonOf(
              HttpStatus.INTERNAL_SERVER_ERROR.value(),
              new InsufficientBalanceException("insufficient")
          )
      );
    }
  }

  @Nested
  @DisplayName("Database failure reasons")
  class DatabaseFailureReasonTests {

    @Test
    @DisplayName("Should map data integrity violations")
    void shouldMapDataIntegrityViolation() {
      assertEquals(
          "DATA_INTEGRITY_VIOLATION",
          AuditFailureReasonMapper.reasonOf(
              HttpStatus.INTERNAL_SERVER_ERROR.value(),
              new DataIntegrityViolationException("integrity violation")
          )
      );
    }

    @Test
    @DisplayName("Should map pessimistic locking failures")
    void shouldMapPessimisticLockingFailure() {
      assertEquals(
          "DATABASE_LOCK_FAILURE",
          AuditFailureReasonMapper.reasonOf(
              HttpStatus.SERVICE_UNAVAILABLE.value(),
              new PessimisticLockingFailureException("lock failure")
          )
      );
    }

    @Test
    @DisplayName("Should map query timeouts")
    void shouldMapQueryTimeout() {
      assertEquals(
          "DATABASE_QUERY_TIMEOUT",
          AuditFailureReasonMapper.reasonOf(
              HttpStatus.SERVICE_UNAVAILABLE.value(),
              new QueryTimeoutException("query timeout")
          )
      );
    }

    @Test
    @DisplayName("Should map database resource failures")
    void shouldMapDataAccessResourceFailure() {
      assertEquals(
          "DATABASE_UNAVAILABLE",
          AuditFailureReasonMapper.reasonOf(
              HttpStatus.SERVICE_UNAVAILABLE.value(),
              new DataAccessResourceFailureException("resource unavailable")
          )
      );
    }

    @Test
    @DisplayName("Should map transaction creation failures")
    void shouldMapCannotCreateTransaction() {
      assertEquals(
          "DATABASE_UNAVAILABLE",
          AuditFailureReasonMapper.reasonOf(
              HttpStatus.SERVICE_UNAVAILABLE.value(),
              new CannotCreateTransactionException("transaction unavailable")
          )
      );
    }
  }

  @Nested
  @DisplayName("External provider failure reasons")
  class ExternalProviderFailureReasonTests {

    @Test
    @DisplayName("Should map unavailable address providers")
    void shouldMapAddressProviderUnavailable() {
      assertEquals(
          "EXTERNAL_PROVIDER_UNAVAILABLE",
          AuditFailureReasonMapper.reasonOf(
              HttpStatus.SERVICE_UNAVAILABLE.value(),
              new AddressProviderUnavailableException("provider unavailable")
          )
      );
    }
  }

  @Nested
  @DisplayName("Fallback reasons")
  class FallbackReasonTests {

    @Test
    @DisplayName("Should map unknown server failures to INTERNAL_ERROR")
    void shouldMapUnknownServerFailure() {
      assertEquals(
          "INTERNAL_ERROR",
          AuditFailureReasonMapper.reasonOf(
              HttpStatus.INTERNAL_SERVER_ERROR.value(),
              new IllegalStateException("internal failure")
          )
      );
    }

    @Test
    @DisplayName("Should return null for unknown client failures")
    void shouldReturnNullForUnknownClientFailure() {
      assertNull(
          AuditFailureReasonMapper.reasonOf(
              HttpStatus.BAD_REQUEST.value(),
              new IllegalArgumentException("invalid request")
          )
      );
    }

    @Test
    @DisplayName("Should return null for server errors without a captured exception")
    void shouldReturnNullForServerErrorWithoutException() {
      assertNull(
          AuditFailureReasonMapper.reasonOf(
              HttpStatus.INTERNAL_SERVER_ERROR.value(),
              null
          )
      );
    }

    @Test
    @DisplayName("Should return null for unclassified statuses without an exception")
    void shouldReturnNullForUnclassifiedStatus() {
      assertNull(
          AuditFailureReasonMapper.reasonOf(
              HttpStatus.BAD_REQUEST.value(),
              null
          )
      );
    }
  }

  private static final class CustomBusinessException extends BusinessException {

    @Serial
    private static final long serialVersionUID = 1L;

    private CustomBusinessException() {
      super(
          "custom business failure",
          HttpStatus.CONFLICT,
          "CUSTOM_STABLE_REASON"
      );
    }
  }
}
