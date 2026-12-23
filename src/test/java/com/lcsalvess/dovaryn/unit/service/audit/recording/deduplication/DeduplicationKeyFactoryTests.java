package com.lcsalvess.dovaryn.unit.service.audit.recording.deduplication;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.exception.security.RateLimitScope;
import com.lcsalvess.dovaryn.service.audit.recording.deduplication.AuditEventDeduplicationKeyFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayName("Audit event deduplication key factory")
class DeduplicationKeyFactoryTests {

  private static final String USERNAME_PSEUDONYM = "username-pseudonym";
  private static final String CLIENT_IP = "192.0.2.10";

  @Nested
  @DisplayName("Block key")
  class BlockKeyTests {

    @Test
    @DisplayName("Should create key using client IP scope")
    void shouldCreateKeyUsingClientIpScope() {
      String key = AuditEventDeduplicationKeyFactory.blockKey(
          USERNAME_PSEUDONYM,
          CLIENT_IP,
          RateLimitScope.CLIENT_IP
      );

      assertEquals("CLIENT_IP|" + CLIENT_IP, key);
    }

    @Test
    @DisplayName("Should create key using username scope")
    void shouldCreateKeyUsingUsernameScope() {
      String key = AuditEventDeduplicationKeyFactory.blockKey(
          USERNAME_PSEUDONYM,
          CLIENT_IP,
          RateLimitScope.USERNAME
      );

      assertEquals("USERNAME|" + USERNAME_PSEUDONYM, key);
    }

    @Test
    @DisplayName("Should create key using username and IP scope")
    void shouldCreateKeyUsingUsernameAndIpScope() {
      String key = AuditEventDeduplicationKeyFactory.blockKey(
          USERNAME_PSEUDONYM,
          CLIENT_IP,
          RateLimitScope.USERNAME_AND_IP
      );

      assertEquals(
          "USERNAME_AND_IP|" + USERNAME_PSEUDONYM + "|" + CLIENT_IP,
          key
      );
    }

    @Test
    @DisplayName("Should create key using user ID scope")
    void shouldCreateKeyUsingUserIdScope() {
      String key = AuditEventDeduplicationKeyFactory.blockKey(
          USERNAME_PSEUDONYM,
          CLIENT_IP,
          RateLimitScope.USER_ID
      );

      assertEquals(
          "USER_ID|" + USERNAME_PSEUDONYM + "|" + CLIENT_IP,
          key
      );
    }
  }

  @Nested
  @DisplayName("HTTP failure key")
  class HttpFailureKeyTests {

    @Test
    @DisplayName("Should create key for anonymous actor")
    void shouldCreateKeyForAnonymousActor() {
      String key = AuditEventDeduplicationKeyFactory.httpFailureKey(
          null,
          CLIENT_IP,
          "GET",
          "/api/v1/accounts",
          403,
          "FORBIDDEN"
      );

      assertEquals(
          "anonymous|" + CLIENT_IP
              + "|GET|/api/v1/accounts|403|FORBIDDEN",
          key
      );
    }

    @Test
    @DisplayName("Should create key using authenticated actor ID")
    void shouldCreateKeyUsingAuthenticatedActorId() {
      User actor = mock(User.class);
      when(actor.getId()).thenReturn(42L);

      String key = AuditEventDeduplicationKeyFactory.httpFailureKey(
          actor,
          CLIENT_IP,
          "POST",
          "/api/v1/accounts",
          403,
          "FORBIDDEN"
      );

      assertEquals(
          "user:42|" + CLIENT_IP
              + "|POST|/api/v1/accounts|403|FORBIDDEN",
          key
      );
    }

    @Test
    @DisplayName("Should use unknown subject when actor has no ID")
    void shouldUseUnknownSubjectWhenActorHasNoId() {
      User actor = mock(User.class);
      when(actor.getId()).thenReturn(null);

      String key = AuditEventDeduplicationKeyFactory.httpFailureKey(
          actor,
          CLIENT_IP,
          "GET",
          "/api/v1/users",
          403,
          "FORBIDDEN"
      );

      assertEquals(
          "unknown|" + CLIENT_IP
              + "|GET|/api/v1/users|403|FORBIDDEN",
          key
      );
    }

    @Test
    @DisplayName("Should use unknown subject when actor ID is invalid")
    void shouldUseUnknownSubjectWhenActorIdIsInvalid() {
      User actor = mock(User.class);
      when(actor.getId()).thenReturn(0L);

      String key = AuditEventDeduplicationKeyFactory.httpFailureKey(
          actor,
          CLIENT_IP,
          "GET",
          "/api/v1/users",
          403,
          "FORBIDDEN"
      );

      assertEquals(
          "unknown|" + CLIENT_IP
              + "|GET|/api/v1/users|403|FORBIDDEN",
          key
      );
    }
  }
}
