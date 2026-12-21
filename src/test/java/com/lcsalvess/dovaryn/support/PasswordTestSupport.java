package com.lcsalvess.dovaryn.support;

import java.util.UUID;

public final class PasswordTestSupport {

  private PasswordTestSupport() {
  }

  public static String newValidPassword() {
    return "Aa1!" + UUID.randomUUID();
  }
}
