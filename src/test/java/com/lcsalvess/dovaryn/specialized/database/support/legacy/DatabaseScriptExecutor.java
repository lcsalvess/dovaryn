package com.lcsalvess.dovaryn.specialized.database.support.legacy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Executes PostgreSQL administration scripts through the {@code psql} client
 * for legacy database integration tests.
 */
public final class DatabaseScriptExecutor {

  private static final long PSQL_TIMEOUT_SECONDS = 120;

  private static final long PSQL_TERMINATION_TIMEOUT_SECONDS = 10;

  private static final Pattern JDBC_URL_PATTERN = Pattern.compile(
      "^jdbc:postgresql://(\\[[^]]+]|[^/:?]+)(?::(\\d+))?/([^?]+)(?:\\?.*)?$"
  );

  private DatabaseScriptExecutor() {
  }

  /**
   * Parses a PostgreSQL JDBC URL into the connection fields required by psql.
   *
   * @param databaseUrl PostgreSQL JDBC URL
   * @return connection information for psql
   */
  public static DatabaseConnectionInfo databaseConnectionInfo(
      String databaseUrl
  ) {
    Matcher matcher = JDBC_URL_PATTERN.matcher(databaseUrl);

    if (!matcher.matches()) {
      throw new IllegalArgumentException(
          "Unsupported PostgreSQL JDBC URL format for psql execution."
      );
    }

    String host = matcher.group(1);

    // JDBC wraps IPv6 literals in brackets; psql expects them bare.
    if (host.startsWith("[") && host.endsWith("]")) {
      host = host.substring(1, host.length() - 1);
    }

    String port = matcher.group(2) == null
        ? "5432"
        : matcher.group(2);

    String database = matcher.group(3);

    return new DatabaseConnectionInfo(host, port, database);
  }

  /**
   * Executes a SQL file using psql and fails the calling test if execution
   * fails or exceeds the configured timeout.
   *
   * @param script        SQL script path, relative to the project root or absolute
   * @param database      database connection information
   * @param adminUsername PostgreSQL administrative username
   * @param adminPassword PostgreSQL administrative password
   * @throws IOException          if the script or process output cannot be accessed
   * @throws InterruptedException if the calling thread is interrupted
   */
  public static void executeSqlScript(
      String script,
      DatabaseConnectionInfo database,
      String adminUsername,
      String adminPassword
  ) throws IOException, InterruptedException {

    Path scriptPath = Path.of(script).toAbsolutePath();

    assertTrue(
        Files.isRegularFile(scriptPath),
        () -> "SQL script was not found: " + scriptPath
    );

    String psqlExecutable = System.getenv("PSQL_PATH");

    if (psqlExecutable == null || psqlExecutable.isBlank()) {
      psqlExecutable = "psql";
    }

    List<String> command = new ArrayList<>();

    command.add(psqlExecutable);
    command.add("--no-psqlrc");
    command.add("--set=ON_ERROR_STOP=1");
    command.add("--host=" + database.host());
    command.add("--port=" + database.port());
    command.add("--username=" + adminUsername);
    command.add("--dbname=" + database.database());
    command.add("--file=" + scriptPath);

    Path outputFile = Files.createTempFile("psql-output-", ".log");

    try {
      ProcessBuilder processBuilder = new ProcessBuilder(command);

      processBuilder.redirectErrorStream(true);
      processBuilder.redirectOutput(outputFile.toFile());
      processBuilder.environment().put("PGPASSWORD", adminPassword);

      Process process = processBuilder.start();

      boolean finished = process.waitFor(
          PSQL_TIMEOUT_SECONDS,
          TimeUnit.SECONDS
      );

      if (!finished) {
        process.destroyForcibly();

        boolean terminated = process.waitFor(
            PSQL_TERMINATION_TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        );

        String output = Files.readString(
            outputFile,
            StandardCharsets.UTF_8
        );

        fail(
            "Timed out after " + PSQL_TIMEOUT_SECONDS
                + "s executing " + script
                + ". Process terminated: " + terminated
                + "\nOutput:\n" + output
        );

        return;
      }

      String output = Files.readString(
          outputFile,
          StandardCharsets.UTF_8
      );

      assertEquals(
          0,
          process.exitValue(),
          () -> "Failed to execute " + script + ":\n" + output
      );
    } finally {
      Files.deleteIfExists(outputFile);
    }
  }

  public record DatabaseConnectionInfo(
      String host,
      String port,
      String database
  ) {
  }
}
