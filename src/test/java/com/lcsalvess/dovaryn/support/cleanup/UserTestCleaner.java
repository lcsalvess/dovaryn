package com.lcsalvess.dovaryn.support.cleanup;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class UserTestCleaner {

  private final JdbcTemplate jdbcTemplate;

  public UserTestCleaner(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  public void deleteHumanUsers() {
    jdbcTemplate.update(
        """
        DELETE FROM dovaryn_core.users
        WHERE user_type = 'HUMAN'
        """
    );
  }
}
