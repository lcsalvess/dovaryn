package com.lcsalvess.dovaryn.integration.bootstrap;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import com.lcsalvess.dovaryn.bootstrap.AdminBootstrapService;
import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.entity.user.User;
import com.lcsalvess.dovaryn.repository.UserRepository;
import com.lcsalvess.dovaryn.repository.audit.AuditEventRepository;
import com.lcsalvess.dovaryn.support.factory.UserTestFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Verifies that administrator creation is rolled back when its audit record
 * cannot be persisted.
 */
@ActiveProfiles("test")
@SpringBootTest
@DisplayName("Admin Bootstrap Integration")
class AdminBootstrapTests {

  @Autowired
  private AdminBootstrapService adminBootstrapService;

  @Autowired
  private UserRepository userRepository;

  @MockitoBean
  private AuditEventRepository auditEventRepository;

  @Test
  @DisplayName("Should roll back administrator creation when audit persistence fails")
  void shouldRollBackAdministratorCreationWhenAuditPersistenceFails() {
    User administrator = UserTestFactory.userBuilder("bootstrap")
        .withRole(Role.ADMIN)
        .build();

    String username = administrator.getUsername();

    doThrow(new IllegalStateException("Simulated audit persistence failure."))
        .when(auditEventRepository)
        .save(any());

    assertThrows(
        IllegalStateException.class,
        () -> adminBootstrapService.create(administrator)
    );

    assertFalse(userRepository.existsByUsernameIgnoreCase(username));
  }
}
