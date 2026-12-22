package com.lcsalvess.dovaryn.integration.transaction.idempotency;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lcsalvess.dovaryn.integration.transaction.support.AbstractTransactionIntegrationTest;
import com.lcsalvess.dovaryn.repository.idempotency.IdempotencyRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

@DisplayName("Transaction idempotency cleanup integration")
class IdempotencyCleanupIntegrationTests
    extends AbstractTransactionIntegrationTest {

  @Autowired
  private IdempotencyRepository idempotencyRepository;

  @Autowired
  private JdbcTemplate jdbcTemplate;

  @Override
  protected void beforeTransactionIntegrationCleanup() {
    clearIdempotencyRequests();
  }

  @AfterEach
  void tearDown() {
    clearIdempotencyRequests();
    cleanTransactionIntegrationData();
  }

  @Test
  @DisplayName("Should delete only requests older than the retention period")
  void shouldDeleteOnlyExpiredRequests() {
    insertRequest(testUser.getId(), 10);
    insertRequest(testUser.getId(), 8);
    insertRequest(testUser.getId(), 1);

    int deleted = idempotencyRepository.deleteOlderThanDays(7);

    assertEquals(2, deleted);
    assertEquals(1L, countRequests());
  }

  private void insertRequest(long userId, int ageInDays) {
    jdbcTemplate.update(
            """
            INSERT INTO transaction_idempotency_requests (
                user_id,
                idempotency_key,
                operation_type,
                request_hash,
                created_at
            )
            VALUES (
                ?,
                gen_random_uuid(),
                'DEPOSIT',
                repeat('0', 64),
                CURRENT_TIMESTAMP - make_interval(days => ?)
            )
            """,
        userId,
        ageInDays
    );
  }

  private long countRequests() {
    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM transaction_idempotency_requests",
        Long.class
    );
  }

  private void clearIdempotencyRequests() {
    jdbcTemplate.update("DELETE FROM transaction_idempotency_requests");
  }
}
