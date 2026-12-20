package com.lcsalvess.dovaryn.integration.user;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.exception.user.LastAdminCannotBeDeactivatedException;
import com.lcsalvess.dovaryn.repository.UserRepository;
import com.lcsalvess.dovaryn.service.user.UserService;
import com.lcsalvess.dovaryn.support.LedgerTestCleaner;
import com.lcsalvess.dovaryn.support.UserTestCleaner;
import com.lcsalvess.dovaryn.support.UserTestFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;

@ActiveProfiles("test")
@SpringBootTest
class UserDeactivationConcurrencyTests {

  private static final int TIMEOUT_SECONDS = 30;

  private static final String REPETITION_NAME =
      "{displayName} [{currentRepetition}/{totalRepetitions}]";

  @Autowired
  private UserRepository userRepository;

  @Autowired
  private UserTestCleaner userTestCleaner;

  @Autowired
  private UserService userService;

  @Autowired
  private LedgerTestCleaner ledgerTestCleaner;

  @BeforeEach
  void setUp() {
    ledgerTestCleaner.deleteAllTransactions();
    userTestCleaner.deleteHumanUsers();
  }

  @Nested
  @DisplayName("Concurrent administrator deactivation")
  class ConcurrentAdminDeactivation {

    @RepeatedTest(value = 20, name = REPETITION_NAME)
    @DisplayName("Should preserve one active administrator when two are deactivated concurrently")
    void shouldPreserveOneActiveAdminWhenTwoAreDeactivatedConcurrently()
        throws Exception {

      List<User> admins = createAdmins(2);

      List<Boolean> results = runConcurrently(List.of(
          deactivation(admins.get(1), admins.get(0)),
          deactivation(admins.get(0), admins.get(1))
      ));

      assertEquals(1L, countSucceeded(results));

      assertEquals(1L, countActiveAdmins());
    }

    @RepeatedTest(value = 20, name = REPETITION_NAME)
    @DisplayName("Should preserve one active administrator when three are deactivated concurrently")
    void shouldPreserveOneActiveAdminWhenThreeAreDeactivatedConcurrently()
        throws Exception {

      List<User> admins = createAdmins(3);

      List<Boolean> results = runConcurrently(List.of(
          deactivation(admins.get(1), admins.get(0)),
          deactivation(admins.get(2), admins.get(1)),
          deactivation(admins.get(0), admins.get(2))
      ));

      assertEquals(2L, countSucceeded(results));

      assertEquals(1L, countActiveAdmins());
    }

    @RepeatedTest(value = 20, name = REPETITION_NAME)
    @DisplayName("Should be idempotent when the same administrator is deactivated concurrently")
    void shouldBeIdempotentWhenSameAdminIsDeactivatedConcurrently()
        throws Exception {

      List<User> admins = createAdmins(2);

      User target = admins.get(0);
      User other = admins.get(1);

      List<Boolean> results = runConcurrently(List.of(
          deactivation(other, target),
          deactivation(other, target)
      ));

      // Both calls should succeed: the second sees the target
      // already deactivated and returns without throwing 409.
      assertEquals(2L, countSucceeded(results));

      assertFalse(isActive(target));
      assertTrue(isActive(other));
      assertEquals(1L, countActiveAdmins());
    }
  }

  @Nested
  @DisplayName("Non-administrator deactivation")
  class NonAdminDeactivation {

    @Test
    @DisplayName("Should deactivate an employee even when only one administrator exists")
    void shouldDeactivateEmployeeWhenOnlyOneAdminExists() {

      User admin = createAdmins(1).getFirst();

      User employee = createUser(
          "employee-1",
          Role.EMPLOYEE
      );

      assertTrue(deactivateAs(admin, employee));

      assertFalse(isActive(employee));
      assertEquals(1L, countActiveAdmins());
    }
  }

  // ---------------------------------------------------------------------
  // Tasks
  // ---------------------------------------------------------------------

  private Callable<Boolean> deactivation(User actor, User target) {
    return () -> deactivateAs(actor, target);
  }

  private boolean deactivateAs(User actor, User target) {
    SecurityContext context = SecurityContextHolder.createEmptyContext();

    context.setAuthentication(
        new UsernamePasswordAuthenticationToken(
            actor,
            null,
            actor.getAuthorities()
        )
    );

    SecurityContextHolder.setContext(context);

    try {
      userService.deactivate(target.getEmployeeId());
      return true;
    } catch (LastAdminCannotBeDeactivatedException exception) {
      return false;
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  // ---------------------------------------------------------------------
  // Concurrency helpers
  // ---------------------------------------------------------------------

  /**
   * Starts all tasks together using a readiness barrier and a start latch.
   * Unexpected exceptions, lock timeouts, and deadlocks fail the test.
   */
  private List<Boolean> runConcurrently(List<Callable<Boolean>> tasks)
      throws Exception {

    ExecutorService executor =
        Executors.newFixedThreadPool(tasks.size());

    CountDownLatch ready = new CountDownLatch(tasks.size());
    CountDownLatch start = new CountDownLatch(1);

    try {
      List<Future<Boolean>> futures = tasks.stream()
          .map(task -> executor.submit(() -> {
            ready.countDown();
            start.await();
            return task.call();
          }))
          .toList();

      assertTrue(
          ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS),
          "Threads did not become ready in time"
      );

      start.countDown();

      List<Boolean> results = new ArrayList<>();

      for (Future<Boolean> future : futures) {
        results.add(
            future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        );
      }

      return results;

    } finally {
      start.countDown();
      executor.shutdownNow();
    }
  }

  private long countSucceeded(List<Boolean> results) {
    return results.stream()
        .filter(Boolean::booleanValue)
        .count();
  }

  // ---------------------------------------------------------------------
  // Fixtures and assertions
  // ---------------------------------------------------------------------

  private List<User> createAdmins(int quantity) {
    return Stream.generate(() -> createUser("adm", Role.ADMIN))
        .limit(quantity)
        .toList();
  }

  private User createUser(String label, Role role) {
    return userRepository.saveAndFlush(
        UserTestFactory.userBuilder(label)
            .withRole(role)
            .build()
    );
  }

  private boolean isActive(User user) {
    return userRepository.findById(user.getId())
        .orElseThrow()
        .isActive();
  }

  private long countActiveAdmins() {
    return userRepository.findAll()
        .stream()
        .filter(user -> user.getRole() == Role.ADMIN)
        .filter(User::isActive)
        .count();
  }
}
