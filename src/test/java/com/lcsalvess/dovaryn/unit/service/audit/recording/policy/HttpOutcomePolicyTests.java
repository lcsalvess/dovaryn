package com.lcsalvess.dovaryn.unit.service.audit.recording.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.lcsalvess.dovaryn.entity.audit.AuditOutcome;
import com.lcsalvess.dovaryn.service.audit.recording.policy.AuditHttpOutcomePolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayName("Audit HTTP outcome policy")
class HttpOutcomePolicyTests {

  @Nested
  @DisplayName("Fixed failure reasons")
  class FixedFailureReasonTests {

    @ParameterizedTest
    @CsvSource({
        "401, UNAUTHORIZED",
        "403, FORBIDDEN",
        "429, RATE_LIMIT_EXCEEDED"
    })
    @DisplayName("Should resolve fixed HTTP failure reasons")
    void shouldResolveFixedFailureReasons(
        int httpStatus,
        String expectedReason
    ) {
      assertEquals(
          expectedReason,
          AuditHttpOutcomePolicy.fixedFailureReasonOf(httpStatus)
      );
    }

    @Test
    @DisplayName("Should return null when no fixed reason applies")
    void shouldReturnNullWhenNoFixedReasonApplies() {
      assertNull(AuditHttpOutcomePolicy.fixedFailureReasonOf(400));
    }
  }

  @Nested
  @DisplayName("HTTP reason resolution")
  class HttpReasonTests {

    @ParameterizedTest
    @CsvSource({
        "200",
        "201",
        "302",
        "399"
    })
    @DisplayName("Should return null for successful responses")
    void shouldReturnNullForSuccessfulResponses(int httpStatus) {
      assertNull(
          AuditHttpOutcomePolicy.httpReasonOf(
              httpStatus,
              "INVALID_CREDENTIALS"
          )
      );
    }

    @ParameterizedTest
    @CsvSource({
        "401, UNAUTHORIZED",
        "403, FORBIDDEN",
        "429, RATE_LIMIT_EXCEEDED",
        "400, HTTP_CLIENT_ERROR",
        "500, HTTP_SERVER_ERROR",
        "100, HTTP_UNEXPECTED_STATUS"
    })
    @DisplayName("Should resolve default failure reasons")
    void shouldResolveDefaultFailureReasons(
        int httpStatus,
        String expectedReason
    ) {
      assertEquals(
          expectedReason,
          AuditHttpOutcomePolicy.httpReasonOf(httpStatus, null)
      );
    }

    @Test
    @DisplayName("Should preserve a supplied failure reason")
    void shouldPreserveSuppliedFailureReason() {
      assertEquals(
          "INVALID_CREDENTIALS",
          AuditHttpOutcomePolicy.httpReasonOf(
              400,
              "INVALID_CREDENTIALS"
          )
      );
    }

    @Test
    @DisplayName("Should use the fixed reason when supplied reason is blank")
    void shouldUseFixedReasonWhenSuppliedReasonIsBlank() {
      assertEquals(
          "FORBIDDEN",
          AuditHttpOutcomePolicy.httpReasonOf(403, " ")
      );
    }
  }

  @Nested
  @DisplayName("HTTP outcome classification")
  class OutcomeClassificationTests {

    @ParameterizedTest
    @CsvSource({
        "200, SUCCESS",
        "302, SUCCESS",
        "399, SUCCESS",
        "400, FAILURE",
        "401, DENIED",
        "403, DENIED",
        "429, DENIED",
        "500, FAILURE"
    })
    @DisplayName("Should classify HTTP response outcomes")
    void shouldClassifyHttpResponseOutcomes(
        int httpStatus,
        AuditOutcome expectedOutcome
    ) {
      assertEquals(
          expectedOutcome,
          AuditHttpOutcomePolicy.outcomeOf(httpStatus)
      );
    }
  }

  @Nested
  @DisplayName("Deduplication eligibility")
  class DeduplicationEligibilityTests {

    @ParameterizedTest
    @CsvSource({
        "399, false",
        "400, true",
        "401, false",
        "402, true",
        "403, true",
        "429, true",
        "499, true",
        "500, false",
        "599, false"
    })
    @DisplayName("Should identify HTTP failures eligible for deduplication")
    void shouldIdentifyHttpFailuresEligibleForDeduplication(
        int httpStatus,
        boolean expected
    ) {
      assertEquals(
          expected,
          AuditHttpOutcomePolicy.isDeduplicableFailure(httpStatus)
      );
    }
  }
}
