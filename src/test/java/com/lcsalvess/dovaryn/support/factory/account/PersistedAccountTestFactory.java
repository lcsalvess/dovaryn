package com.lcsalvess.dovaryn.support.factory.account;

import com.lcsalvess.dovaryn.entity.account.Account;
import com.lcsalvess.dovaryn.entity.account.CheckingAccount;
import com.lcsalvess.dovaryn.entity.account.SavingsAccount;
import com.lcsalvess.dovaryn.entity.client.Client;
import com.lcsalvess.dovaryn.repository.AccountRepository;
import com.lcsalvess.dovaryn.service.account.generator.AccountNumberGenerator;
import com.lcsalvess.dovaryn.service.account.generator.GeneratedAccountNumber;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;
import org.springframework.stereotype.Component;

/**
 * Creates and persists account fixtures for integration tests.
 *
 * <p>Account numbers are generated using the real account number generator.
 * Initial balances are applied through the account domain methods.
 *
 * <p>Balances initialized by this factory do not produce ledger transactions.
 */
@Component
public class PersistedAccountTestFactory {

  private final AccountNumberGenerator accountNumberGenerator;
  private final AccountRepository accountRepository;

  public PersistedAccountTestFactory(
      AccountNumberGenerator accountNumberGenerator,
      AccountRepository accountRepository
  ) {
    this.accountNumberGenerator = accountNumberGenerator;
    this.accountRepository = accountRepository;
  }

  public CheckingAccount createCheckingAccount(Client client) {
    return persistCheckingAccount(
        client,
        BigDecimal.ZERO,
        false
    );
  }

  public CheckingAccount createCheckingAccountWithBalance(
      Client client,
      BigDecimal initialBalance
  ) {
    return persistCheckingAccount(client, initialBalance, false);
  }

  public CheckingAccount createCancelledCheckingAccount(Client client) {
    return persistCheckingAccount(
        client,
        BigDecimal.ZERO,
        true
    );
  }

  public SavingsAccount createSavingsAccount(
      Client client,
      LocalDate initialYieldDate
  ) {
    return persistSavingsAccount(
        client,
        initialYieldDate,
        BigDecimal.ZERO
    );
  }

  public SavingsAccount createSavingsAccountWithBalance(
      Client client,
      LocalDate initialYieldDate,
      BigDecimal initialBalance
  ) {
    return persistSavingsAccount(
        client,
        initialYieldDate,
        initialBalance
    );
  }

  private CheckingAccount persistCheckingAccount(
      Client client,
      BigDecimal initialBalance,
      boolean cancelled
  ) {
    Objects.requireNonNull(client, "Client must not be null.");

    GeneratedAccountNumber generated = accountNumberGenerator.generate();

    CheckingAccount account = new CheckingAccount(
        client,
        generated.number(),
        generated.digit()
    );

    initializeBalance(account, initialBalance);

    if (cancelled) {
      account.cancel();
    }

    return accountRepository.saveAndFlush(account);
  }

  private SavingsAccount persistSavingsAccount(
      Client client,
      LocalDate initialYieldDate,
      BigDecimal initialBalance
  ) {
    Objects.requireNonNull(client, "Client must not be null.");

    GeneratedAccountNumber generated = accountNumberGenerator.generate();

    SavingsAccount account = SavingsAccount.create(
        client,
        generated.number(),
        generated.digit(),
        initialYieldDate
    );

    initializeBalance(account, initialBalance);

    return accountRepository.saveAndFlush(account);
  }

  private static void initializeBalance(
      Account account,
      BigDecimal initialBalance
  ) {
    Objects.requireNonNull(
        initialBalance,
        "Initial balance must not be null."
    );

    if (initialBalance.signum() < 0) {
      throw new IllegalArgumentException(
          "An initial account balance cannot be negative."
      );
    }

    if (initialBalance.signum() > 0) {
      account.credit(initialBalance);
    }
  }
}
