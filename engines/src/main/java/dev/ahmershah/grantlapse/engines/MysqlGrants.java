package dev.ahmershah.grantlapse.engines;

import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;

public final class MysqlGrants implements DatabaseGrants {
  private final DataSource admin;

  public MysqlGrants(DataSource admin) {
    this.admin = admin;
  }

  @Override
  public String loginName(UUID id) {
    return username(id);
  }

  public static String username(UUID id) {
    byte[] bytes =
        ByteBuffer.allocate(16)
            .putLong(id.getMostSignificantBits())
            .putLong(id.getLeastSignificantBits())
            .array();
    return "gl_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  public void provision(UUID id, String role, Supplier<char[]> password, Instant expiry)
      throws SQLException {
    if (!role.matches("[A-Za-z_][A-Za-z0-9_]{0,31}")) {
      throw new IllegalArgumentException("Expected an existing MySQL role name");
    }
    try (var connection = admin.getConnection()) {
      lock(connection, id);
      try {
        boolean exists = owned(connection, id);
        char[] credential = password.get();
        try {
          if (!Instant.now().isBefore(expiry)) {
            throw new IllegalStateException("The approved window has ended");
          }
          String account = account(username(id));
          if (exists) {
            execute(connection, "ALTER USER " + account + " ACCOUNT LOCK");
          }
          String sql =
              exists
                  ? "ALTER USER " + account + " IDENTIFIED BY ?"
                  : "CREATE USER "
                      + account
                      + " IDENTIFIED BY ? REQUIRE SSL ACCOUNT LOCK COMMENT ?";
          try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, new String(credential));
            if (!exists) {
              statement.setString(2, marker(id));
            }
            statement.execute();
          } catch (SQLException error) {
            throw new SQLException("MySQL credential update failed", error.getSQLState());
          }
          execute(connection, "GRANT " + account(role) + " TO " + account);
          execute(connection, "SET DEFAULT ROLE " + account(role) + " TO " + account);
          if (Instant.now().isBefore(expiry)) {
            execute(connection, "ALTER USER " + account + " ACCOUNT UNLOCK");
          } else {
            throw new IllegalStateException("The approved window has ended");
          }
        } finally {
          Arrays.fill(credential, '\0');
        }
      } finally {
        unlock(connection, id);
      }
    }
  }

  public void remove(UUID id) throws SQLException {
    try (var connection = admin.getConnection()) {
      lock(connection, id);
      try {
        if (!owned(connection, id)) {
          return;
        }
        String account = account(username(id));
        execute(connection, "ALTER USER " + account + " ACCOUNT LOCK");
        for (long session : sessions(connection, id)) {
          try {
            execute(connection, "KILL CONNECTION " + session);
          } catch (SQLException error) {
            if (error.getErrorCode() != 1094) {
              throw error;
            }
          }
        }
        awaitSessions(connection, id);
        String definer = username(id) + "@%";
        try (var ownership =
            connection.prepareStatement(
                "SELECT 1 FROM INFORMATION_SCHEMA.VIEWS WHERE DEFINER=? UNION ALL SELECT 1 FROM INFORMATION_SCHEMA.ROUTINES WHERE DEFINER=? UNION ALL SELECT 1 FROM INFORMATION_SCHEMA.TRIGGERS WHERE DEFINER=? UNION ALL SELECT 1 FROM INFORMATION_SCHEMA.EVENTS WHERE DEFINER=? LIMIT 1")) {
          for (int index = 1; index <= 4; index++) {
            ownership.setString(index, definer);
          }
          try (var rows = ownership.executeQuery()) {
            if (rows.next()) {
              throw new OwnedObjectsException();
            }
          }
        }
        execute(connection, "DROP USER " + account);
      } finally {
        unlock(connection, id);
      }
    }
  }

  private static void awaitSessions(Connection connection, UUID id) throws SQLException {
    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
    while (!sessions(connection, id).isEmpty()) {
      if (System.nanoTime() >= deadline) {
        throw new SQLException("A database session has not yet stopped");
      }
      try {
        Thread.sleep(50);
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
        throw new SQLException("Session removal interrupted");
      }
    }
  }

  private static ArrayList<Long> sessions(Connection connection, UUID id) throws SQLException {
    var sessions = new ArrayList<Long>();
    try (var statement =
        connection.prepareStatement(
            "SELECT ID FROM INFORMATION_SCHEMA.PROCESSLIST WHERE USER = ?")) {
      statement.setString(1, username(id));
      try (var rows = statement.executeQuery()) {
        while (rows.next()) {
          sessions.add(rows.getLong(1));
        }
      }
    }
    return sessions;
  }

  private static boolean owned(Connection connection, UUID id) throws SQLException {
    try (var statement =
        connection.prepareStatement(
            "SELECT HOST, JSON_UNQUOTE(JSON_EXTRACT(ATTRIBUTE, '$.comment'))"
                + " FROM INFORMATION_SCHEMA.USER_ATTRIBUTES WHERE USER = ?")) {
      statement.setString(1, username(id));
      try (var rows = statement.executeQuery()) {
        if (!rows.next()) {
          return false;
        }
        if (!"%".equals(rows.getString(1))
            || !marker(id).equals(rows.getString(2))
            || rows.next()) {
          throw new SQLException("The login already exists outside this request");
        }
        return true;
      }
    }
  }

  private static String account(String name) {
    return "'" + name + "'@'%'";
  }

  private static String marker(UUID id) {
    return "grantlapse.ahmershah.dev/" + id;
  }

  private static void lock(Connection connection, UUID id) throws SQLException {
    try (var statement = connection.prepareStatement("SELECT GET_LOCK(?, 10)")) {
      statement.setString(1, marker(id));
      try (var rows = statement.executeQuery()) {
        if (!rows.next() || rows.getInt(1) != 1) {
          throw new SQLException("Could not acquire the request lock");
        }
      }
    }
  }

  private static void unlock(Connection connection, UUID id) throws SQLException {
    try (var statement = connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
      statement.setString(1, marker(id));
      statement.execute();
    }
  }

  private static void execute(Connection connection, String sql) throws SQLException {
    try (var statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }
}
