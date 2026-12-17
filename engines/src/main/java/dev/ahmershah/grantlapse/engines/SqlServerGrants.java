package dev.ahmershah.grantlapse.engines;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;

public final class SqlServerGrants implements DatabaseGrants {
  private final DataSource admin;

  public SqlServerGrants(DataSource admin) {
    this.admin = admin;
  }

  @Override
  public String loginName(UUID id) {
    return "gl_" + id.toString().replace("-", "");
  }

  @Override
  public void provision(UUID id, String role, Supplier<char[]> password, Instant expiry)
      throws SQLException {
    if (!role.matches("[A-Za-z_][A-Za-z0-9_]{0,62}")) {
      throw new IllegalArgumentException("Expected a predefined SQL Server role");
    }
    try (var connection = admin.getConnection()) {
      lock(connection, id);
      connection.setAutoCommit(false);
      try {
        boolean exists = owned(connection, id, false);
        var login = quote(loginName(id));
        char[] credential = password.get();
        try {
          if (!Instant.now().isBefore(expiry)
              || credential.length == 0
              || credential.length > 128) {
            throw new IllegalArgumentException("Invalid credential or approval window");
          }
          String ddl =
              exists
                  ? "ALTER LOGIN " + login + " WITH PASSWORD = "
                  : "CREATE LOGIN " + login + " WITH PASSWORD = ";
          String options =
              exists
                  ? ""
                  : ", SID = 0x"
                      + id.toString().replace("-", "")
                      + ", CHECK_POLICY = ON, CHECK_EXPIRATION = OFF";
          try (var statement =
              connection.prepareStatement(
                  "DECLARE @ddl nvarchar(max) = N'"
                      + ddl
                      + "' + QUOTENAME(CAST(? AS nvarchar(128)), CHAR(39)) + N'"
                      + options
                      + "'; EXEC sys.sp_executesql @ddl;")) {
            statement.setString(1, new String(credential));
            statement.execute();
          } catch (SQLException error) {
            throw new SQLException("SQL Server credential update failed", error.getSQLState());
          }
          if (!owned(connection, id, true)) {
            execute(connection, "CREATE USER " + login + " FOR LOGIN " + login);
          }
          boolean member;
          try (var statement =
              connection.prepareStatement(
                  "SELECT 1 FROM sys.database_role_members WHERE role_principal_id=DATABASE_PRINCIPAL_ID(?) AND member_principal_id=DATABASE_PRINCIPAL_ID(?)")) {
            statement.setString(1, role);
            statement.setString(2, loginName(id));
            try (var rows = statement.executeQuery()) {
              member = rows.next();
            }
          }
          if (!member) {
            execute(connection, "ALTER ROLE " + quote(role) + " ADD MEMBER " + login);
          }
          if (!Instant.now().isBefore(expiry)) {
            throw new IllegalStateException("The approved window has ended");
          }
          execute(connection, "ALTER LOGIN " + login + " ENABLE");
          connection.commit();
        } finally {
          Arrays.fill(credential, '\0');
        }
      } catch (SQLException | RuntimeException error) {
        connection.rollback();
        throw error;
      } finally {
        connection.setAutoCommit(true);
        unlock(connection, id);
      }
    }
  }

  @Override
  public void remove(UUID id) throws SQLException {
    try (var connection = admin.getConnection()) {
      lock(connection, id);
      try {
        boolean loginExists = owned(connection, id, false);
        String login = quote(loginName(id));
        if (loginExists) {
          execute(connection, "ALTER LOGIN " + login + " DISABLE");
          var sessions = new java.util.ArrayList<Integer>();
          try (var statement =
              connection.prepareStatement(
                  "SELECT session_id FROM sys.dm_exec_sessions WHERE original_security_id=CONVERT(binary(16), ?, 2)")) {
            statement.setString(1, id.toString().replace("-", ""));
            try (var rows = statement.executeQuery()) {
              while (rows.next()) {
                sessions.add(rows.getInt(1));
              }
            }
          }
          for (int session : sessions) {
            try {
              execute(connection, "KILL " + session);
            } catch (SQLException error) {
              if (error.getErrorCode() != 6106) {
                throw error;
              }
            }
          }
        }
        if (owned(connection, id, true)) {
          try (var ownership =
              connection.prepareStatement(
                  "SELECT 1 FROM sys.schemas WHERE principal_id=DATABASE_PRINCIPAL_ID(?) UNION ALL SELECT 1 FROM sys.objects WHERE principal_id=DATABASE_PRINCIPAL_ID(?)")) {
            ownership.setString(1, loginName(id));
            ownership.setString(2, loginName(id));
            try (var rows = ownership.executeQuery()) {
              if (rows.next()) {
                throw new OwnedObjectsException();
              }
            }
          }
          execute(connection, "DROP USER " + login);
        }
        if (loginExists) {
          execute(connection, "DROP LOGIN " + login);
        }
      } finally {
        unlock(connection, id);
      }
    }
  }

  private boolean owned(Connection connection, UUID id, boolean databaseUser) throws SQLException {
    String sql =
        databaseUser
            ? "SELECT CONVERT(varchar(170), sid, 2), type FROM sys.database_principals WHERE name = ?"
            : "SELECT CONVERT(varchar(170), sid, 2), type FROM sys.server_principals WHERE name = ?";
    try (var statement = connection.prepareStatement(sql)) {
      statement.setString(1, loginName(id));
      try (var rows = statement.executeQuery()) {
        if (!rows.next()) {
          return false;
        }
        if (!id.toString().replace("-", "").equalsIgnoreCase(rows.getString(1))
            || !"S".equals(rows.getString(2))) {
          throw new SQLException("The login or database user belongs to another principal");
        }
        return true;
      }
    }
  }

  private static String quote(String identifier) {
    return "[" + identifier.replace("]", "]]") + "]";
  }

  private static void lock(Connection connection, UUID id) throws SQLException {
    try (var statement =
        connection.prepareStatement(
            "DECLARE @result int; EXEC @result = sys.sp_getapplock @Resource=?, @LockMode='Exclusive', @LockOwner='Session', @LockTimeout=10000; SELECT @result")) {
      statement.setString(1, "grantlapse.ahmershah.dev/" + id);
      try (var rows = statement.executeQuery()) {
        if (!rows.next() || rows.getInt(1) < 0) {
          throw new SQLException("Could not acquire the request lock");
        }
      }
    }
  }

  private static void unlock(Connection connection, UUID id) throws SQLException {
    try (var statement =
        connection.prepareStatement(
            "EXEC sys.sp_releaseapplock @Resource=?, @LockOwner='Session'")) {
      statement.setString(1, "grantlapse.ahmershah.dev/" + id);
      statement.execute();
    }
  }

  private static void execute(Connection connection, String sql) throws SQLException {
    try (var statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }
}
