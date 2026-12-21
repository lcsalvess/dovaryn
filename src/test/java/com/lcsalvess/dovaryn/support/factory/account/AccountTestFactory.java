package com.lcsalvess.dovaryn.support.factory.account;

import com.lcsalvess.dovaryn.entity.account.Account;
import com.lcsalvess.dovaryn.entity.account.CheckingAccount;
import com.lcsalvess.dovaryn.entity.account.SavingsAccount;
import com.lcsalvess.dovaryn.entity.client.Client;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Creates in-memory account fixtures for unit tests.
 *
 * <p>Accounts created by this factory are not persisted and do not require
 * Spring dependency injection, repositories, or an account number generator.
 * Initial balances are applied through the account domain methods and do not
 * create ledger transactions.
 */
public final class AccountTestFactory {

  private AccountTestFactory() {
  }

  public static CheckingAccount checkingAccount(
      Client client,
      String accountNumber,
      String digit,
      Long id
  ) {
    return checkingAccount(client, accountNumber, digit, id, BigDecimal.ZERO);
  }

  public static CheckingAccount checkingAccount(
      Client client,
      String accountNumber,
      String digit,
      Long id,
      BigDecimal initialBalance
  ) {
    CheckingAccount account = new CheckingAccount(client, accountNumber, digit);

    return initialize(account, id, initialBalance);
  }

  public static SavingsAccount savingsAccount(
      Client client,
      String accountNumber,
      String digit,
      LocalDate initialYieldDate,
      Long id
  ) {
    return savingsAccount(
        client,
        accountNumber,
        digit,
        initialYieldDate,
        id,
        BigDecimal.ZERO
    );
  }

  public static SavingsAccount savingsAccount(
      Client client,
      String accountNumber,
      String digit,
      LocalDate initialYieldDate,
      Long id,
      BigDecimal initialBalance
  ) {
    SavingsAccount account = SavingsAccount.create(
        client,
        accountNumber,
        digit,
        initialYieldDate
    );

    return initialize(account, id, initialBalance);
  }

  /**
   * Assigns an identifier to represent an account already stored in a database.
   *
   * @param account account fixture
   * @param id      simulated persisted identifier
   */
  public static void withPersistedId(Account account, Long id) {
    Objects.requireNonNull(account, "Account must not be null.");
    Objects.requireNonNull(id, "Persisted account ID must not be null.");

    ReflectionTestUtils.setField(account, "id", id);
  }

  /**
   * Sets a stored balance directly to represent database states that cannot
   * be produced through the account domain methods, such as a legacy or
   * inconsistent row used by a defensive service test.
   *
   * <p>Prefer the {@code initialBalance} factory arguments for ordinary valid
   * balances so the account invariants are exercised through {@code credit()}.
   *
   * @param account account fixture
   * @param balance simulated persisted balance
   * @param <T>     concrete account type
   * @return the same account fixture
   */
  public static <T extends Account> T withPersistedBalance(
      T account,
      BigDecimal balance
  ) {
    Objects.requireNonNull(account, "Account must not be null.");
    Objects.requireNonNull(balance, "Persisted account balance must not be null.");

    ReflectionTestUtils.setField(account, "balance", balance);

    return account;
  }

  private static <T extends Account> T initialize(
      T account,
      Long id,
      BigDecimal initialBalance
  ) {
    Objects.requireNonNull(
        initialBalance,
        "Initial account balance must not be null."
    );

    if (id != null) {
      withPersistedId(account, id);
    }

    if (initialBalance.signum() > 0) {
      account.credit(initialBalance);
    } else if (initialBalance.signum() < 0) {
      throw new IllegalArgumentException(
          "An initial account balance cannot be negative."
      );
    }

    return account;
  }
}
