package com.lcsalvess.dovaryn.unit.service.audit.listener;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.lcsalvess.dovaryn.entity.audit.AuditEntityType;
import com.lcsalvess.dovaryn.entity.audit.AuditEventType;
import com.lcsalvess.dovaryn.entity.transaction.TransactionType;
import com.lcsalvess.dovaryn.entity.user.Role;
import com.lcsalvess.dovaryn.event.account.AccountOperationEvent;
import com.lcsalvess.dovaryn.event.account.AccountOperationType;
import com.lcsalvess.dovaryn.event.client.ClientOperationEvent;
import com.lcsalvess.dovaryn.event.client.ClientOperationType;
import com.lcsalvess.dovaryn.event.transaction.TransactionOperationEvent;
import com.lcsalvess.dovaryn.event.transaction.TransactionTransferEvent;
import com.lcsalvess.dovaryn.event.user.UserOperationEvent;
import com.lcsalvess.dovaryn.event.user.UserOperationType;
import com.lcsalvess.dovaryn.event.user.UserRoleChangedEvent;
import com.lcsalvess.dovaryn.service.audit.AuditService;
import com.lcsalvess.dovaryn.service.audit.listener.AuditEventListener;
import com.lcsalvess.dovaryn.util.actor.ActorIds;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("Audit Event Listener")
class EventListenerTests {

  private static final String ACTOR_ID = ActorIds.forUser(43L);

  @Mock
  private AuditService auditService;

  private AuditEventListener listener;

  @BeforeEach
  void setUp() {
    listener = new AuditEventListener(auditService);
  }

  @ParameterizedTest(name = "{0} -> {1}")
  @CsvSource({
      "CREATED, USER_CREATED",
      "DEACTIVATED, USER_DEACTIVATED",
      "REACTIVATED, USER_REACTIVATED",
      "PASSWORD_CHANGED, USER_PASSWORD_CHANGED"
  })
  @DisplayName("Should audit user operations with the user id as the entity")
  void shouldAuditUserOperations(
      UserOperationType operation,
      AuditEventType expectedType
  ) {
    listener.handleUserOperation(
        new UserOperationEvent(operation, 42L, ACTOR_ID)
    );

    verify(auditService).recordSuccess(
        expectedType,
        AuditEntityType.USER,
        "42"
    );
    verifyNoMoreInteractions(auditService);
  }

  @Test
  @DisplayName("Should audit role changes with the previous and the new role as the reason")
  void shouldAuditUserRoleChange() {
    listener.handleUserRoleChange(
        new UserRoleChangedEvent(
            42L,
            ACTOR_ID,
            Role.EMPLOYEE,
            Role.AUDITOR
        )
    );

    verify(auditService).recordSuccess(
        AuditEventType.USER_ROLE_CHANGED,
        AuditEntityType.USER,
        "42",
        "EMPLOYEE_TO_AUDITOR"
    );
    verifyNoMoreInteractions(auditService);
  }

  @ParameterizedTest(name = "{0} -> {1}")
  @CsvSource({
      "CREATED, CLIENT_CREATED",
      "UPDATED, CLIENT_UPDATED"
  })
  @DisplayName("Should audit client operations with the client id as the entity")
  void shouldAuditClientOperations(
      ClientOperationType operation,
      AuditEventType expectedType
  ) {
    listener.handleClientOperation(
        new ClientOperationEvent(operation, 7L, ACTOR_ID)
    );

    verify(auditService).recordSuccess(
        expectedType,
        AuditEntityType.CLIENT,
        "7"
    );
    verifyNoMoreInteractions(auditService);
  }

  @ParameterizedTest(name = "{0} -> {1}")
  @CsvSource({
      "CREATED, ACCOUNT_CREATED",
      "CANCELLED, ACCOUNT_CANCELLED"
  })
  @DisplayName("Should audit account operations with the account id as the entity")
  void shouldAuditAccountOperations(
      AccountOperationType operation,
      AuditEventType expectedType
  ) {
    listener.handleAccountOperation(
        new AccountOperationEvent(operation, 9L, ACTOR_ID)
    );

    verify(auditService).recordSuccess(
        expectedType,
        AuditEntityType.ACCOUNT,
        "9"
    );
    verifyNoMoreInteractions(auditService);
  }

  @ParameterizedTest(name = "{0} -> {1}")
  @CsvSource({
      "DEPOSIT, DEPOSIT",
      "WITHDRAWAL, WITHDRAWAL"
  })
  @DisplayName("Should audit deposits and withdrawals with the transaction code as the entity")
  void shouldAuditTransactionOperations(
      TransactionType type,
      AuditEventType expectedType
  ) {
    UUID transactionCode = UUID.randomUUID();

    listener.handleTransactionOperation(
        new TransactionOperationEvent(
            type,
            transactionCode,
            ACTOR_ID
        )
    );

    verify(auditService).recordSuccess(
        expectedType,
        AuditEntityType.TRANSACTION,
        transactionCode.toString()
    );
    verifyNoMoreInteractions(auditService);
  }

  @Test
  @DisplayName(
      "Should audit the daily yield as a system event, with the transaction code "
          + "as the entity"
  )
  void shouldAuditDailyYieldAsSystemEvent() {
    UUID transactionCode = UUID.randomUUID();

    listener.handleTransactionOperation(
        new TransactionOperationEvent(
            TransactionType.YIELD,
            transactionCode,
            ActorIds.forSystem()
        )
    );

    verify(auditService).recordSystemSuccess(
        AuditEventType.YIELD,
        AuditEntityType.TRANSACTION,
        transactionCode.toString()
    );
    verifyNoMoreInteractions(auditService);
  }

  @Test
  @DisplayName("Should reject a daily yield event without a transaction code")
  void shouldRejectDailyYieldWithoutTransactionCode() {
    TransactionOperationEvent event = new TransactionOperationEvent(
        TransactionType.YIELD,
        null,
        ActorIds.forSystem()
    );

    assertThrows(
        NullPointerException.class,
        () -> listener.handleTransactionOperation(event)
    );
    verifyNoInteractions(auditService);
  }

  @Test
  @DisplayName("Should audit a transfer once, with the transfer code as the entity")
  void shouldAuditTransfer() {
    UUID transferCode = UUID.randomUUID();

    listener.handleTransactionTransfer(
        new TransactionTransferEvent(
            TransactionType.TRANSFER_SENT,
            transferCode,
            ACTOR_ID
        )
    );

    verify(auditService).recordSuccess(
        AuditEventType.TRANSFER,
        AuditEntityType.TRANSFER,
        transferCode.toString()
    );
    verifyNoMoreInteractions(auditService);
  }
}
