package com.lcsalvess.dovaryn.support.factory.account;

import com.lcsalvess.dovaryn.entity.account.Account;
import java.math.BigDecimal;

final class AccountTestSupport {

  private AccountTestSupport() {
  }

  static void initializeBalance(Account account, BigDecimal initialBalance) {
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
