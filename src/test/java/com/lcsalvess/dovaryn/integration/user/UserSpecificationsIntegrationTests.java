package com.lcsalvess.dovaryn.integration.user;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.repository.UserRepository;
import com.lcsalvess.dovaryn.repository.specification.UserSpecifications;
import com.lcsalvess.dovaryn.support.factory.UserTestFactory;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

/**
 * Each test generates a random marker and uses an email address
 * with the "...@{marker}.test" domain to identify its own users.
 * Results are filtered by this marker, ensuring that existing
 * test database users do not interfere with assertions.
 */
@ActiveProfiles("test")
@SpringBootTest
@Transactional
@DisplayName("UserSpecifications integration tests")
class UserSpecificationsIntegrationTests {

  private static final String EMPLOYEE_ID_PREFIX = "EMP-";

  @PersistenceContext
  private EntityManager entityManager;

  @Autowired
  private UserRepository userRepository;

  @Nested
  @DisplayName("Search filter")
  class SearchFilterTests {

    @Test
    @DisplayName("Should match the employee ID case-insensitively")
    void shouldMatchEmployeeIdIgnoringCase() {
      String marker = uniqueMarker();

      persistUsers(
          user(marker, "alice-" + marker, "u1", Role.EMPLOYEE),
          user(marker, "bob-" + marker, "u2", Role.EMPLOYEE)
      );

      Page<User> result = findUsers(
          (EMPLOYEE_ID_PREFIX + marker + "-u1").toLowerCase(Locale.ROOT),
          null,
          null
      );

      assertEquals(
          Set.of("alice-" + marker),
          ownedUsernames(result, marker)
      );
    }

    @Test
    @DisplayName("Should match the full name case-insensitively")
    void shouldMatchFullNameIgnoringCase() {
      String marker = uniqueMarker();

      persistUsers(
          userWithFullName(
              marker,
              "person-" + marker,
              "u1",
              "Alice Maria da Silva"
          ),
          userWithFullName(
              marker,
              "another-" + marker,
              "u2",
              "Beatriz Costa"
          )
      );

      Page<User> result = findUsers("MARIA", null, null);

      assertEquals(
          Set.of("person-" + marker),
          ownedUsernames(result, marker)
      );
    }

    @Test
    @DisplayName("Should match the username case-insensitively")
    void shouldMatchUsernameIgnoringCase() {
      String marker = uniqueMarker();

      persistUsers(
          user(marker, "alice-" + marker, "u1", Role.EMPLOYEE),
          user(marker, "bob-" + marker, "u2", Role.EMPLOYEE)
      );

      Page<User> result = findUsers("ALICE", null, null);

      assertEquals(
          Set.of("alice-" + marker),
          ownedUsernames(result, marker)
      );
    }

    @Test
    @DisplayName("Should match the email case-insensitively")
    void shouldMatchEmailIgnoringCase() {
      String marker = uniqueMarker();

      persistUsers(
          user(marker, "ua-" + marker, "john.mail", Role.EMPLOYEE),
          user(marker, "ub-" + marker, "other", Role.EMPLOYEE)
      );

      Page<User> result = findUsers("JOHN.MAIL", null, null);

      assertEquals(
          Set.of("ua-" + marker),
          ownedUsernames(result, marker)
      );
    }

    @Test
    @DisplayName("Should match the term at the beginning, in the middle and at the end")
    void shouldMatchTermAnywhereInTheUsername() {
      String marker = uniqueMarker();

      persistUsers(
          user(marker, "alice-" + marker, "u1", Role.EMPLOYEE),
          user(marker, "x-alice-" + marker, "u2", Role.EMPLOYEE),
          user(marker, marker + "-alice", "u3", Role.EMPLOYEE),
          user(marker, "bob-" + marker, "u4", Role.EMPLOYEE)
      );

      Page<User> result = findUsers("alice", null, null);

      assertEquals(
          Set.of(
              "alice-" + marker,
              "x-alice-" + marker,
              marker + "-alice"
          ),
          ownedUsernames(result, marker)
      );
    }

    @Test
    @DisplayName("Should match users by username or by email")
    void shouldMatchByUsernameOrEmail() {
      String marker = uniqueMarker();

      persistUsers(
          user(marker, "term-" + marker, "u1", Role.EMPLOYEE),
          user(marker, "u2-" + marker, "term-x", Role.EMPLOYEE),
          user(marker, "u3-" + marker, "u3", Role.EMPLOYEE)
      );

      Page<User> result = findUsers("term", null, null);

      assertEquals(
          Set.of("term-" + marker, "u2-" + marker),
          ownedUsernames(result, marker)
      );
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"%", "_", "_%", "a_%b"})
    @DisplayName("Should treat SQL LIKE wildcard characters as literal characters")
    void shouldEscapeLikeWildcardCharacters(String search) {
      String marker = uniqueMarker();

      persistUsers(
          user(marker, "a_%b-" + marker, "u1", Role.EMPLOYEE),
          user(marker, "axyb-" + marker, "u2", Role.EMPLOYEE),
          user(marker, "zz-" + marker, "u3", Role.EMPLOYEE)
      );

      Page<User> result = findUsers(search, null, null);

      assertEquals(
          Set.of("a_%b-" + marker),
          ownedUsernames(result, marker)
      );
    }

    @Test
    @DisplayName("Should treat a backslash as a literal character")
    void shouldEscapeBackslash() {
      String marker = uniqueMarker();

      persistUsers(
          user(marker, "p\\q-" + marker, "u1", Role.EMPLOYEE),
          user(marker, "pxq-" + marker, "u2", Role.EMPLOYEE)
      );

      Page<User> result = findUsers("p\\q", null, null);

      assertEquals(
          Set.of("p\\q-" + marker),
          ownedUsernames(result, marker)
      );
    }

    @Test
    @DisplayName("Should return nothing when no searchable field matches")
    void shouldReturnNothingWhenNothingMatches() {
      String marker = uniqueMarker();

      persistUsers(
          user(marker, "alice-" + marker, "u1", Role.EMPLOYEE)
      );

      Page<User> result = findUsers("no-such-term", null, null);

      assertEquals(Set.of(), ownedUsernames(result, marker));
    }
  }

  @Nested
  @DisplayName("Role filter")
  class RoleFilterTests {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Role.class)
    @DisplayName("Should return only users with the given role")
    void shouldReturnOnlyUsersWithTheGivenRole(Role role) {
      String marker = uniqueMarker();

      persistUsers(Stream.of(Role.values())
          .map(r -> user(marker, roleUsername(r, marker), "u-" + r.name(), r))
          .toArray(User[]::new));

      Page<User> result = findUsers(null, role, null);

      assertEquals(
          Set.of(roleUsername(role, marker)),
          ownedUsernames(result, marker)
      );
      assertTrue(result.getContent()
          .stream()
          .allMatch(user -> user.getRole() == role));
    }
  }

  @Nested
  @DisplayName("Active status filter")
  class ActiveFilterTests {

    @ParameterizedTest(name = "active = {0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("Should return only users with the given active status")
    void shouldReturnOnlyUsersWithTheGivenActiveStatus(boolean active) {
      String marker = uniqueMarker();

      persistUsers(
          user(marker, "act-" + marker, "u1", Role.EMPLOYEE),
          inactiveUser(marker, "ina-" + marker, "u2", Role.EMPLOYEE)
      );

      Page<User> result = findUsers(null, null, active);

      assertEquals(
          Set.of((active ? "act-" : "ina-") + marker),
          ownedUsernames(result, marker)
      );
      assertTrue(result.getContent()
          .stream()
          .allMatch(user -> user.isActive() == active));
    }
  }

  @Nested
  @DisplayName("Combined filters")
  class CombinedFiltersTests {

    @Test
    @DisplayName("Should combine search, role and active status using AND")
    void shouldCombineFiltersUsingAnd() {
      String marker = uniqueMarker();

      persistUsers(
          user(marker, "carol-" + marker, "u1", Role.AUDITOR),
          user(marker, "carol2-" + marker, "u2", Role.EMPLOYEE),
          inactiveUser(marker, "carol3-" + marker, "u3", Role.AUDITOR),
          user(marker, "dave-" + marker, "u4", Role.AUDITOR)
      );

      Page<User> result = findUsers("carol", Role.AUDITOR, true);

      assertEquals(
          Set.of("carol-" + marker),
          ownedUsernames(result, marker)
      );
    }

    @Test
    @DisplayName("Should not filter anything when every optional filter is null")
    void shouldNotFilterWhenEveryFilterIsNull() {
      String marker = uniqueMarker();

      persistUsers(
          user(marker, "carol-" + marker, "u1", Role.ADMIN),
          inactiveUser(marker, "dave-" + marker, "u2", Role.EMPLOYEE),
          user(marker, "erin-" + marker, "u3", Role.AUDITOR)
      );

      Page<User> result = findUsers(null, null, null);

      assertEquals(
          Set.of(
              "carol-" + marker,
              "dave-" + marker,
              "erin-" + marker
          ),
          ownedUsernames(result, marker)
      );
    }
  }

  @Nested
  @DisplayName("Pagination")
  class PaginationTests {

    @Test
    @DisplayName("Should count every match and honor the requested page and sort")
    void shouldHonorPageAndSort() {
      String marker = uniqueMarker();

      persistUsers(
          user(marker, "c-" + marker, "u1", Role.EMPLOYEE),
          user(marker, "a-" + marker, "u2", Role.EMPLOYEE),
          user(marker, "b-" + marker, "u3", Role.EMPLOYEE)
      );

      Sort sort = Sort.by("username").ascending();

      Page<User> firstPage = userRepository.findAll(
          UserSpecifications.byFilters(marker, null, null),
          PageRequest.of(0, 2, sort)
      );
      final Page<User> secondPage = userRepository.findAll(
          UserSpecifications.byFilters(marker, null, null),
          PageRequest.of(1, 2, sort)
      );

      assertEquals(3, firstPage.getTotalElements());
      assertEquals(2, firstPage.getTotalPages());
      assertEquals(
          List.of("a-" + marker, "b-" + marker),
          firstPage.getContent().stream().map(User::getUsername).toList()
      );
      assertEquals(
          List.of("c-" + marker),
          secondPage.getContent().stream().map(User::getUsername).toList()
      );
    }
  }

  private Page<User> findUsers(String search, Role role, Boolean active) {
    return userRepository.findAll(
        UserSpecifications.byFilters(search, role, active),
        Pageable.unpaged()
    );
  }

  private void persistUsers(User... users) {
    Stream.of(users).forEach(entityManager::persist);
    entityManager.flush();
    entityManager.clear();
  }

  private static User user(
      String marker,
      String username,
      String emailLocalPart,
      Role role
  ) {
    return buildUser(marker, username, emailLocalPart, null, role);
  }

  private static User userWithFullName(
      String marker,
      String username,
      String emailLocalPart,
      String fullName
  ) {
    return buildUser(
        marker,
        username,
        emailLocalPart,
        fullName,
        Role.EMPLOYEE
    );
  }

  private static User buildUser(
      String marker,
      String username,
      String emailLocalPart,
      String fullName,
      Role role
  ) {
    String employeeSuffix = emailLocalPart.toUpperCase(Locale.ROOT);

    if (employeeSuffix.length() > 6) {
      employeeSuffix = employeeSuffix.substring(0, 6);
    }

    String employeeId = EMPLOYEE_ID_PREFIX
        + marker
        + "-"
        + employeeSuffix;

    var builder = UserTestFactory.userBuilder()
        .withEmployeeId(employeeId)
        .withUsername(username)
        .withEmail(emailLocalPart + domain(marker))
        .withRole(role);

    if (fullName != null) {
      builder.withFullName(fullName);
    }

    return builder.build();
  }

  private static User inactiveUser(
      String marker,
      String username,
      String emailLocalPart,
      Role role
  ) {
    User user = user(marker, username, emailLocalPart, role);
    user.deactivate();
    return user;
  }

  private static String roleUsername(Role role, String marker) {
    return "r-" + role.name().substring(0, 3).toLowerCase(Locale.ROOT) + "-" + marker;
  }

  private static Set<String> ownedUsernames(Page<User> page, String marker) {
    return page.getContent()
        .stream()
        .filter(user -> user.getEmail().endsWith(domain(marker)))
        .map(User::getUsername)
        .collect(Collectors.toSet());
  }

  private static String domain(String marker) {
    return "@" + marker + ".test";
  }

  // 9 characters: fits the 20-character username limit, including prefixes and suffixes.
  private static String uniqueMarker() {
    return "m" + UUID.randomUUID().toString().substring(0, 8);
  }
}
