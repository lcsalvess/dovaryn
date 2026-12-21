package com.lcsalvess.dovaryn.unit.service.security.authentication;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.lcsalvess.dovaryn.dto.request.security.ChangePasswordRequestDto;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.event.user.UserOperationEvent;
import com.lcsalvess.dovaryn.event.user.UserOperationType;
import com.lcsalvess.dovaryn.exception.messages.ApiErrorMessages;
import com.lcsalvess.dovaryn.exception.security.RateLimitExceededException;
import com.lcsalvess.dovaryn.exception.security.RateLimitOperation;
import com.lcsalvess.dovaryn.exception.security.RateLimitScope;
import com.lcsalvess.dovaryn.exception.user.InvalidCurrentPasswordException;
import com.lcsalvess.dovaryn.exception.user.PasswordUnchangedException;
import com.lcsalvess.dovaryn.exception.user.UserNotFoundException;
import com.lcsalvess.dovaryn.properties.security.LoginRateLimitProperties;
import com.lcsalvess.dovaryn.repository.UserRepository;
import com.lcsalvess.dovaryn.service.security.CurrentUserService;
import com.lcsalvess.dovaryn.service.security.authentication.PasswordChangeService;
import com.lcsalvess.dovaryn.service.security.ratelimit.PasswordChangeAttempt;
import com.lcsalvess.dovaryn.service.security.ratelimit.RateLimitProtectionService;
import com.lcsalvess.dovaryn.support.factory.UserTestFactory;
import com.lcsalvess.dovaryn.support.security.PasswordTestSupport;
import com.lcsalvess.dovaryn.util.actor.ActorIds;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
class PasswordChangeServiceTests {

  private static final Long USER_ID = 1L;
  private static final String CURRENT_HASH = "current-hash";
  private static final String NEW_HASH = "new-hash";

  @Mock
  private UserRepository userRepository;

  @Mock
  private PasswordEncoder passwordEncoder;

  @Mock
  private CurrentUserService currentUserService;

  @Mock
  private ApplicationEventPublisher eventPublisher;

  @Mock
  private RateLimitProtectionService rateLimitProtectionService;

  private PasswordChangeService passwordChangeService;
  private PasswordChangeAttempt attempt;

  private User principal;
  private User persistedUser;

  private String currentPassword;
  private String newPassword;
  private String wrongCurrentPassword;

  @BeforeEach
  void setUp() {
    currentPassword = PasswordTestSupport.newValidPassword();
    newPassword = PasswordTestSupport.newValidPassword();
    wrongCurrentPassword = PasswordTestSupport.newValidPassword();

    passwordChangeService = new PasswordChangeService(
        userRepository,
        passwordEncoder,
        currentUserService,
        eventPublisher,
        rateLimitProtectionService
    );

    attempt = new PasswordChangeAttempt(
        "password-change:" + USER_ID,
        Instant.parse("2026-01-01T12:00:00Z")
    );

    lenient().when(rateLimitProtectionService.beginPasswordChangeAttempt(USER_ID))
        .thenReturn(attempt);

    principal = UserTestFactory.userBuilder()
        .withId(USER_ID)
        .withEncodedPassword("stale-hash")
        .build();

    persistedUser = UserTestFactory.userBuilder()
        .withId(USER_ID)
        .withEncodedPassword(CURRENT_HASH)
        .build();
  }

  @Nested
  @DisplayName("When changing the password")
  class ChangePasswordTests {

    @Test
    @DisplayName(
        "Should change the password, increment the credential version, and publish the event"
    )
    void shouldChangePassword() {
      mockCurrentUserFound();
      when(passwordEncoder.matches(currentPassword, CURRENT_HASH)).thenReturn(true);
      when(passwordEncoder.matches(newPassword, CURRENT_HASH)).thenReturn(false);
      when(passwordEncoder.encode(newPassword)).thenReturn(NEW_HASH);

      passwordChangeService.changePassword(request(currentPassword, newPassword));

      assertEquals(NEW_HASH, persistedUser.getPassword());
      assertEquals(1, persistedUser.getTokenVersion());

      verify(eventPublisher).publishEvent(
          new UserOperationEvent(
              UserOperationType.PASSWORD_CHANGED,
              USER_ID,
              ActorIds.forUser(USER_ID)
          )
      );
    }

    @Test
    @DisplayName(
        "Should verify the current password against the database hash "
            + "rather than the request principal hash"
    )
    void shouldCheckCurrentPasswordAgainstPersistedHash() {
      mockCurrentUserFound();
      when(passwordEncoder.matches(currentPassword, CURRENT_HASH)).thenReturn(true);
      when(passwordEncoder.matches(newPassword, CURRENT_HASH)).thenReturn(false);
      when(passwordEncoder.encode(newPassword)).thenReturn(NEW_HASH);

      passwordChangeService.changePassword(request(currentPassword, newPassword));

      verify(passwordEncoder, never()).matches(currentPassword, "stale-hash");
    }

    @Test
    @DisplayName("Should reject an incorrect current password")
    void shouldRejectWhenCurrentPasswordIsIncorrect() {
      mockCurrentUserFound();
      when(passwordEncoder.matches(wrongCurrentPassword, CURRENT_HASH))
          .thenReturn(false);

      InvalidCurrentPasswordException exception = assertThrows(
          InvalidCurrentPasswordException.class,
          () -> passwordChangeService.changePassword(
              request(wrongCurrentPassword, newPassword)
          )
      );

      assertEquals(ApiErrorMessages.INVALID_CURRENT_PASSWORD, exception.getMessage());
      assertEquals(CURRENT_HASH, persistedUser.getPassword());
      assertEquals(0, persistedUser.getTokenVersion());

      verify(passwordEncoder, never()).encode(org.mockito.ArgumentMatchers.anyString());
      verifyNoInteractions(eventPublisher);
    }

    @Test
    @DisplayName("Should reject when the new password matches the current password")
    void shouldRejectWhenNewPasswordEqualsCurrent() {
      mockCurrentUserFound();
      when(passwordEncoder.matches(currentPassword, CURRENT_HASH)).thenReturn(true);

      PasswordUnchangedException exception = assertThrows(
          PasswordUnchangedException.class,
          () -> passwordChangeService.changePassword(
              request(currentPassword, currentPassword)
          )
      );

      assertEquals(ApiErrorMessages.PASSWORD_UNCHANGED, exception.getMessage());
      assertEquals(CURRENT_HASH, persistedUser.getPassword());
      assertEquals(0, persistedUser.getTokenVersion());

      verify(passwordEncoder, never()).encode(org.mockito.ArgumentMatchers.anyString());
      verifyNoInteractions(eventPublisher);
    }

    @Test
    @DisplayName("Should throw an exception when the authenticated user no longer exists")
    void shouldThrowWhenAuthenticatedUserNoLongerExists() {
      when(currentUserService.getCurrentUser()).thenReturn(principal);
      when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.empty());

      UserNotFoundException exception = assertThrows(
          UserNotFoundException.class,
          () -> passwordChangeService.changePassword(
              request(currentPassword, newPassword)
          )
      );

      assertEquals(ApiErrorMessages.USER_NOT_FOUND, exception.getMessage());

      verifyNoInteractions(passwordEncoder, eventPublisher);
    }
  }

  @Nested
  @DisplayName("When tracking password change attempts")
  class AttemptTrackingTests {

    @Test
    @DisplayName("Should reset the counter when the current password is verified")
    void shouldRecordSuccessWhenCurrentPasswordIsConfirmed() {
      mockCurrentUserFound();
      when(passwordEncoder.matches(currentPassword, CURRENT_HASH)).thenReturn(true);
      when(passwordEncoder.matches(newPassword, CURRENT_HASH)).thenReturn(false);
      when(passwordEncoder.encode(newPassword)).thenReturn(NEW_HASH);

      passwordChangeService.changePassword(request(currentPassword, newPassword));

      verify(rateLimitProtectionService).beginPasswordChangeAttempt(USER_ID);
      verify(rateLimitProtectionService).recordSuccessfulCurrentPasswordVerification(attempt);
      verify(rateLimitProtectionService, never())
          .cancelPasswordChangeAttempt(attempt);
    }

    @Test
    @DisplayName("Should reset the counter even when the new password matches the current password")
    void shouldRecordSuccessWhenNewPasswordEqualsCurrent() {
      mockCurrentUserFound();
      when(passwordEncoder.matches(currentPassword, CURRENT_HASH)).thenReturn(true);

      assertThrows(
          PasswordUnchangedException.class,
          () -> passwordChangeService.changePassword(
              request(currentPassword, currentPassword)
          )
      );

      verify(rateLimitProtectionService).recordSuccessfulCurrentPasswordVerification(attempt);
      verify(rateLimitProtectionService, never())
          .cancelPasswordChangeAttempt(attempt);
    }

    @Test
    @DisplayName("Should keep the attempt counted when the current password is incorrect")
    void shouldKeepAttemptCountedWhenCurrentPasswordIsIncorrect() {
      mockCurrentUserFound();
      when(passwordEncoder.matches(wrongCurrentPassword, CURRENT_HASH))
          .thenReturn(false);

      assertThrows(
          InvalidCurrentPasswordException.class,
          () -> passwordChangeService.changePassword(
              request(wrongCurrentPassword, newPassword)
          )
      );

      verify(rateLimitProtectionService).beginPasswordChangeAttempt(USER_ID);
      verify(rateLimitProtectionService, never())
          .recordSuccessfulCurrentPasswordVerification(attempt);
      verify(rateLimitProtectionService, never())
          .cancelPasswordChangeAttempt(attempt);
    }

    @Test
    @DisplayName("Should cancel the attempt when the authenticated user no longer exists")
    void shouldCancelAttemptWhenUserNoLongerExists() {
      when(currentUserService.getCurrentUser()).thenReturn(principal);
      when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.empty());

      assertThrows(
          UserNotFoundException.class,
          () -> passwordChangeService.changePassword(
              request(currentPassword, newPassword)
          )
      );

      verify(rateLimitProtectionService).cancelPasswordChangeAttempt(attempt);
      verify(rateLimitProtectionService, never())
          .recordSuccessfulCurrentPasswordVerification(attempt);
    }

    @Test
    @DisplayName("Should cancel the attempt when an infrastructure failure occurs")
    void shouldCancelAttemptWhenInfrastructureFails() {
      when(currentUserService.getCurrentUser()).thenReturn(principal);
      when(userRepository.findByIdForUpdate(USER_ID))
          .thenThrow(new DataAccessResourceFailureException("database down"));

      assertThrows(
          DataAccessResourceFailureException.class,
          () -> passwordChangeService.changePassword(
              request(currentPassword, newPassword)
          )
      );

      verify(rateLimitProtectionService).cancelPasswordChangeAttempt(attempt);
      verify(rateLimitProtectionService, never())
          .recordSuccessfulCurrentPasswordVerification(attempt);
      verifyNoInteractions(passwordEncoder, eventPublisher);
    }

    @Test
    @DisplayName("Should propagate the rate limit without querying the user or running BCrypt")
    void shouldPropagateRateLimitWithoutCheckingPassword() {
      when(currentUserService.getCurrentUser()).thenReturn(principal);
      when(rateLimitProtectionService.beginPasswordChangeAttempt(USER_ID))
          .thenThrow(new RateLimitExceededException(
              60L,
              RateLimitOperation.PASSWORD_CHANGE,
              RateLimitScope.USER_ID
          ));

      RateLimitExceededException exception = assertThrows(
          RateLimitExceededException.class,
          () -> passwordChangeService.changePassword(
              request(currentPassword, newPassword)
          )
      );

      assertEquals(RateLimitOperation.PASSWORD_CHANGE, exception.getOperation());
      assertEquals(RateLimitScope.USER_ID, exception.getScope());

      verifyNoInteractions(userRepository, passwordEncoder, eventPublisher);
    }
  }

  @Nested
  @DisplayName("When enforcing the limit with the real rate limiter")
  class RealRateLimiterTests {

    private static final int MAX_FAILED_ATTEMPTS = 3;

    @BeforeEach
    void useRealRateLimiter() {
      LoginRateLimitProperties properties = new LoginRateLimitProperties(
          100,
          Duration.ofMinutes(1),
          MAX_FAILED_ATTEMPTS,
          MAX_FAILED_ATTEMPTS * 2,
          Duration.ofMinutes(10),
          Duration.ofMinutes(5),
          1000
      );

      RateLimitProtectionService realRateLimiter =
          new RateLimitProtectionService(
              properties,
              Clock.fixed(Instant.parse("2026-01-01T12:00:00Z"), ZoneOffset.UTC),
              new SimpleMeterRegistry()
          );

      passwordChangeService = new PasswordChangeService(
          userRepository,
          passwordEncoder,
          currentUserService,
          eventPublisher,
          realRateLimiter
      );
    }

    @Test
    @DisplayName(
        "Should block after the maximum number of incorrect current "
            + "passwords without running BCrypt"
    )
    void shouldBlockAfterMaxWrongCurrentPasswords() {
      mockCurrentUserFound();
      when(passwordEncoder.matches(wrongCurrentPassword, CURRENT_HASH))
          .thenReturn(false);

      for (int i = 0; i < MAX_FAILED_ATTEMPTS; i++) {
        assertThrows(
            InvalidCurrentPasswordException.class,
            () -> passwordChangeService.changePassword(
                request(wrongCurrentPassword, newPassword)
            )
        );
      }

      RateLimitExceededException exception = assertThrows(
          RateLimitExceededException.class,
          () -> passwordChangeService.changePassword(
              request(wrongCurrentPassword, newPassword)
          )
      );

      assertEquals(RateLimitOperation.PASSWORD_CHANGE, exception.getOperation());
      assertEquals(RateLimitScope.USER_ID, exception.getScope());

      verify(passwordEncoder, times(MAX_FAILED_ATTEMPTS))
          .matches(wrongCurrentPassword, CURRENT_HASH);
      verify(userRepository, times(MAX_FAILED_ATTEMPTS)).findByIdForUpdate(USER_ID);
    }

    @Test
    @DisplayName("Should not block when a correct current password resets the counter")
    void shouldNotBlockWhenCorrectCurrentPasswordResetsCounter() {
      mockCurrentUserFound();
      when(passwordEncoder.matches(wrongCurrentPassword, CURRENT_HASH))
          .thenReturn(false);
      when(passwordEncoder.matches(currentPassword, CURRENT_HASH)).thenReturn(true);

      for (int i = 0; i < MAX_FAILED_ATTEMPTS - 1; i++) {
        assertThrows(
            InvalidCurrentPasswordException.class,
            () -> passwordChangeService.changePassword(
                request(wrongCurrentPassword, newPassword)
            )
        );
      }

      // Verify the current password (the change is rejected because the new password is unchanged),
      // which resets the counter.
      assertThrows(
          PasswordUnchangedException.class,
          () -> passwordChangeService.changePassword(
              request(currentPassword, currentPassword)
          )
      );

      // Without the reset, this would be the fourth attempt and would be rejected with 429.
      assertThrows(
          InvalidCurrentPasswordException.class,
          () -> passwordChangeService.changePassword(
              request(wrongCurrentPassword, newPassword)
          )
      );
    }
  }

  private void mockCurrentUserFound() {
    when(currentUserService.getCurrentUser()).thenReturn(principal);
    when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(persistedUser));
  }

  private ChangePasswordRequestDto request(String currentPassword, String newPassword) {
    return new ChangePasswordRequestDto(currentPassword, newPassword);
  }
}
