package dev.ahmershah.grantlapse.engines;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.postgresql.PGConnection;
import org.postgresql.util.PasswordUtil;

public final class PostgresGrants {
  private final DataSource admin;

  public PostgresGrants(DataSource admin) {
    this.admin = admin;
  }

  public static String username(UUID requestId) {
    return "gl_" + requestId.toString().replace("-", "");
  }

  public void provision(UUID requestId, String policyRole, char[] password, Instant expiresAt)
      throws SQLException {
    try (var connection = admin.getConnection()) {
      connection.setAutoCommit(false);
      try {
        lock(connection, requestId);
        if (!existsAndOwned(connection, requestId)) {
          create(connection, requestId, policyRole, password, expiresAt);
        }
        connection.commit();
      } catch (SQLException | RuntimeException e) {
        connection.rollback();
        throw e;
      }
    }
  }

  private static void create(
      Connection connection, UUID id, String policyRole, char[] password, Instant expiresAt)
      throws SQLException {
    var pg = connection.unwrap(PGConnection.class);
    var login = pg.escapeIdentifier(username(id));
    var verifier = PasswordUtil.encodeScramSha256(password.clone());
    try (var sql = connection.createStatement()) {
      sql.execute(
          "CREATE ROLE "
              + login
              + " LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD '"
              + pg.escapeLiteral(verifier)
              + "' VALID UNTIL '"
              + pg.escapeLiteral(expiresAt.toString())
              + "' IN ROLE "
              + pg.escapeIdentifier(policyRole));
      sql.execute("COMMENT ON ROLE " + login + " IS '" + pg.escapeLiteral(marker(id)) + "'");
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
