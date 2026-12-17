package dev.ahmershah.grantlapse.engines;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.postgresql.PGConnection;
import org.postgresql.util.PasswordUtil;

public final class PostgresGrants implements DatabaseGrants {
  private final DataSource admin;

  public PostgresGrants(DataSource admin) {
    this.admin = admin;
  }

  @Override
  public String loginName(UUID id) {
    return username(id);
  }

  public static String username(UUID requestId) {
    return "gl_" + requestId.toString().replace("-", "");
  }

  public void provision(UUID requestId, String policyRole, char[] password, Instant expiresAt)
      throws SQLException {
    provision(requestId, policyRole, password::clone, expiresAt);
  }

  public void provision(
      UUID requestId, String policyRole, Supplier<char[]> credential, Instant expiresAt)
      throws SQLException {
    try (var connection = admin.getConnection()) {
      connection.setAutoCommit(false);
      try {
        lock(connection, requestId);
        boolean existing = existsAndOwned(connection, requestId);
        char[] password = credential.get();
        try {
          writeLogin(connection, requestId, policyRole, password, expiresAt, existing);
        } finally {
          Arrays.fill(password, '\0');
        }
        connection.commit();
      } catch (SQLException | RuntimeException e) {
        connection.rollback();
        throw e;
      }
    }
  }

  private static void writeLogin(
      Connection connection,
      UUID id,
      String policyRole,
      char[] password,
      Instant expiresAt,
      boolean existing)
      throws SQLException {
    var pg = connection.unwrap(PGConnection.class);
    var login = pg.escapeIdentifier(username(id));
    var verifier = pg.escapeLiteral(PasswordUtil.encodeScramSha256(password));
    try (var sql = connection.createStatement()) {
      if (existing) {
        sql.execute("ALTER ROLE " + login + " PASSWORD '" + verifier + "'");
        return;
      }
      sql.execute(
          "CREATE ROLE "
              + login
              + " LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD '"
              + verifier
              + "' VALID UNTIL '"
              + pg.escapeLiteral(expiresAt.toString())
              + "' IN ROLE "
              + pg.escapeIdentifier(policyRole));
      sql.execute("COMMENT ON ROLE " + login + " IS '" + pg.escapeLiteral(marker(id)) + "'");
    }
  }

  public void remove(UUID id) throws SQLException {
    try (var connection = admin.getConnection()) {
      connection.setAutoCommit(false);
      try {
        lock(connection, id);
        if (!existsAndOwned(connection, id)) {
          connection.commit();
          return;
        }
        String login = connection.unwrap(PGConnection.class).escapeIdentifier(username(id));
        try (var sql = connection.createStatement()) {
          sql.execute("ALTER ROLE " + login + " NOLOGIN");
        }
        // Keep the login disabled even when an owned object prevents DROP ROLE.
        connection.commit();
        lock(connection, id);
        if (existsAndOwned(connection, id)) {
          endSessions(connection, id);
          try (var ownership =
              connection.prepareStatement(
                  "SELECT 1 FROM pg_shdepend WHERE refclassid='pg_authid'::regclass AND refobjid=(SELECT oid FROM pg_roles WHERE rolname=?) AND deptype='o' LIMIT 1")) {
            ownership.setString(1, username(id));
            try (var rows = ownership.executeQuery()) {
              if (rows.next()) {
                throw new OwnedObjectsException();
              }
            }
          }
          try (var sql = connection.createStatement()) {
            sql.execute("DROP ROLE " + login);
          }
        }
        connection.commit();
      } catch (SQLException | RuntimeException e) {
        connection.rollback();
        throw e;
      }
    }
  }

  private static void endSessions(Connection connection, UUID id) throws SQLException {
    try (var sql =
        connection.prepareStatement(
            "SELECT pg_terminate_backend(pid, 5000) FROM pg_stat_activity WHERE usesysid = (SELECT oid FROM pg_roles WHERE rolname = ?)")) {
      sql.setString(1, username(id));
      try (var rows = sql.executeQuery()) {
        while (rows.next()) {
          if (!rows.getBoolean(1)) {
            throw new SQLException("A database session has not yet stopped");
          }
        }
      }
    }
  }

  private static String marker(UUID id) {
    return "grantlapse.ahmershah.dev/" + id;
  }

  private static void lock(Connection connection, UUID id) throws SQLException {
    try (var sql = connection.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
      sql.setLong(1, id.getMostSignificantBits() ^ id.getLeastSignificantBits());
      sql.execute();
    }
  }

  private static boolean existsAndOwned(Connection connection, UUID id) throws SQLException {
    try (var sql =
        connection.prepareStatement(
            "SELECT shobj_description(oid, 'pg_authid') FROM pg_roles WHERE rolname = ?")) {
      sql.setString(1, username(id));
      try (var result = sql.executeQuery()) {
        if (!result.next()) {
          return false;
        }
        if (!marker(id).equals(result.getString(1))) {
          throw new SQLException("The login already exists outside this request");
        }
        return true;
      }
    }
  }
}
