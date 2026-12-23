package com.lcsalvess.dovaryn.unit.properties.audit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.properties.audit.AuditPseudonymizationProperties;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("Audit Pseudonymization Properties")
class PseudonymizationPropertiesTests {

  private static String keyOfSize(int bytes) {
    byte[] raw = new byte[bytes];
    for (int i = 0; i < bytes; i++) {
      raw[i] = (byte) (i + 1);
    }
    return Base64.getEncoder().encodeToString(raw);
  }

  @Test
  @DisplayName("Should accept a key with exactly 32 decoded bytes")
  void shouldAcceptMinimumLengthKey() {
    String key = keyOfSize(32);

    AuditPseudonymizationProperties properties =
        assertDoesNotThrow(() -> new AuditPseudonymizationProperties(key));

    assertEquals(key, properties.key());
  }

  @Test
  @DisplayName("Should accept a key longer than 32 decoded bytes")
  void shouldAcceptLongerKey() {
    assertDoesNotThrow(() -> new AuditPseudonymizationProperties(keyOfSize(64)));
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" ", "   "})
  @DisplayName("Should reject a missing or blank key")
  void shouldRejectMissingKey(String key) {
    IllegalArgumentException exception = assertThrows(
        IllegalArgumentException.class,
        () -> new AuditPseudonymizationProperties(key)
    );

    assertEquals(
        "The audit pseudonymization key is required.",
        exception.getMessage()
    );
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "${AUDIT_TEST_HMAC_KEY}",
      "${AUDIT_TEST_HMAC_KEY:}"
  })
  @DisplayName("Should reject an unresolved placeholder with a clear message")
  void shouldRejectUnresolvedPlaceholder(String key) {
    IllegalArgumentException exception = assertThrows(
        IllegalArgumentException.class,
        () -> new AuditPseudonymizationProperties(key)
    );

    assertTrue(exception.getMessage().contains("unresolved placeholder"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"not base64!", "abc$def", "@@@@"})
  @DisplayName("Should reject a key that is not valid Base64")
  void shouldRejectInvalidBase64(String key) {
    IllegalArgumentException exception = assertThrows(
        IllegalArgumentException.class,
        () -> new AuditPseudonymizationProperties(key)
    );

    assertEquals(
        "The audit pseudonymization key must be valid Base64.",
        exception.getMessage()
    );
  }

  @Test
  @DisplayName("Should not expose the invalid key through the exception cause")
  void shouldNotChainDecoderException() {
    IllegalArgumentException exception = assertThrows(
        IllegalArgumentException.class,
        () -> new AuditPseudonymizationProperties("secret$value")
    );

    assertNull(exception.getCause());
    assertFalse(exception.getMessage().contains("secret"));
  }

  @Test
  @DisplayName("Should reject a key shorter than 32 decoded bytes")
  void shouldRejectShortKey() {
    IllegalArgumentException exception = assertThrows(
        IllegalArgumentException.class,
        () -> new AuditPseudonymizationProperties(keyOfSize(31))
    );

    assertEquals(
        "The audit pseudonymization key must contain at least 256 bits.",
        exception.getMessage()
    );
  }

  @Test
  @DisplayName("Should redact the key in toString")
  void shouldRedactKeyInToString() {
    String key = keyOfSize(32);

    String text = new AuditPseudonymizationProperties(key).toString();

    assertFalse(text.contains(key));
    assertEquals("AuditPseudonymizationProperties[key=[REDACTED]]", text);
  }
}
