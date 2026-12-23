package com.lcsalvess.dovaryn.unit.service.audit.recording.pseudonymization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.properties.audit.AuditPseudonymizationProperties;
import com.lcsalvess.dovaryn.service.audit.recording.pseudonymization.AuditUsernamePseudonymizer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Audit Username Pseudonymizer")
class UsernamePseudonymizerTests {

  private static final String TEST_KEY =
      "MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE=";

  private AuditUsernamePseudonymizer pseudonymizer;

  @BeforeEach
  void setUp() {
    pseudonymizer = new AuditUsernamePseudonymizer(
        new AuditPseudonymizationProperties(TEST_KEY)
    );
  }

  @Test
  @DisplayName("Should generate the same pseudonym for the same username")
  void shouldGenerateDeterministicPseudonym() {
    String first = pseudonymizer.pseudonymize("lucas123");
    String second = pseudonymizer.pseudonymize("lucas123");

    assertEquals(first, second);
  }

  @Test
  @DisplayName("Should normalize usernames before pseudonymization")
  void shouldNormalizeUsername() {
    String first = pseudonymizer.pseudonymize("Lucas123");
    String second = pseudonymizer.pseudonymize("LUCAS123");
    String third = pseudonymizer.pseudonymize(" lucas123 ");

    assertEquals(first, second);
    assertEquals(first, third);
  }

  @Test
  @DisplayName("Should generate different pseudonyms for different usernames")
  void shouldGenerateDifferentPseudonyms() {
    String first = pseudonymizer.pseudonymize("lucas123");
    String second = pseudonymizer.pseudonymize("admin123");

    assertNotEquals(first, second);
  }

  @Test
  @DisplayName("Should not expose the original username")
  void shouldNotExposeOriginalUsername() {
    String pseudonym = pseudonymizer.pseudonymize("lucas123");

    assertFalse(pseudonym.contains("lucas123"));
    assertTrue(pseudonym.startsWith("hmac-sha256:v1:"));
  }

  @Test
  @DisplayName("Should return the unknown identifier for a null username")
  void shouldHandleNullUsername() {
    assertEquals(
        "UNKNOWN",
        pseudonymizer.pseudonymize(null)
    );
  }

  @Test
  @DisplayName("Should return the unknown identifier for a blank username")
  void shouldHandleBlankUsername() {
    assertEquals(
        "UNKNOWN",
        pseudonymizer.pseudonymize("   ")
    );
  }
}
