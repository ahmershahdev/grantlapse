package dev.ahmershah.grantlapse.engines;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

class PostgresGrantsTest {
  static final PostgreSQLContainer database = new PostgreSQLContainer("postgres:17-alpine");
  static final PGSimpleDataSource admin = new PGSimpleDataSource();
  static final PostgresGrants grants = new PostgresGrants(admin);
  static final String policyRole = "Quarterly Readers";

  @BeforeAll
  static void open() throws SQLException {
    database.start();
    admin.setURL(database.getJdbcUrl());
    admin.setUser(database.getUsername());
    admin.setPassword(database.getPassword());
    try (var conn = admin.getConnection();
        var sql = conn.createStatement()) {
      sql.execute("CREATE ROLE \"Quarterly Readers\" NOLOGIN");
    }
  }

  @AfterAll
  static void stop() {
    database.stop();
  }

  @Test
  void provisionsOneExpiringLoginAcrossConcurrentRetries() throws Exception {
    var id = UUID.randomUUID();
    var password = UUID.randomUUID().toString();
    var expiry = Instant.now().plusSeconds(3600).truncatedTo(ChronoUnit.SECONDS);
    Callable<Void> create =
        () -> {
          grants.provision(id, policyRole, password.toCharArray(), expiry);
          return null;
        };
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var first = pool.submit(create);
      var second = pool.submit(create);
      first.get();
      second.get();
    }
    try (var conn = admin.getConnection(PostgresGrants.username(id), password);
        var sql =
            conn.prepareStatement(
                "SELECT rolvaliduntil, pg_has_role(current_user, ?, 'MEMBER'), rolsuper, rolcreaterole FROM pg_roles WHERE rolname = current_user")) {
      sql.setString(1, policyRole);
      try (var row = sql.executeQuery()) {
        assertTrue(row.next());
        assertEquals(expiry, row.getTimestamp(1).toInstant());
        assertTrue(row.getBoolean(2));
        assertFalse(row.getBoolean(3));
        assertFalse(row.getBoolean(4));
      }
    }
  }

  @Test
  void leavesUnrelatedAccountsAlone() throws Exception {
    var id = UUID.randomUUID();
    try (var conn = admin.getConnection();
        var sql = conn.createStatement()) {
      sql.execute("CREATE ROLE " + PostgresGrants.username(id) + " NOLOGIN");
    }
    assertThrows(
        SQLException.class,
        () ->
            grants.provision(
                id,
                policyRole,
                UUID.randomUUID().toString().toCharArray(),
                Instant.now().plusSeconds(60)));
  }
}
