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

class PostgresGrantsTest extends GrantContract {
  PostgresGrantsTest() {
    super(grants, admin, policyRole);
  }

  static final PostgreSQLContainer database =
      new PostgreSQLContainer(
          System.getProperty("grantlapse.postgres.image", "postgres:17-alpine"));
  static final PGSimpleDataSource admin = new PGSimpleDataSource();
  static final PostgresGrants grants = new PostgresGrants(admin);
  static final String policyRole = "Quarterly \"Readers\" O'Brien";

  @Test
  void removalEndsLiveSessionsAndIsSafeToRepeat() throws Exception {
    var id = UUID.randomUUID();
    var password = UUID.randomUUID().toString();
    grants.provision(id, policyRole, password.toCharArray(), Instant.now().plusSeconds(60));
    var name = PostgresGrants.username(id);
    try (var session = admin.getConnection(name, password);
        var sql = session.createStatement()) {
      grants.remove(id);
      assertThrows(SQLException.class, () -> sql.execute("SELECT 1"));
    }
    assertThrows(SQLException.class, () -> admin.getConnection(name, password));
    grants.remove(id);
    try (var c = admin.getConnection();
        var sql = c.prepareStatement("SELECT 1 FROM pg_roles WHERE rolname = ?")) {
      sql.setString(1, name);
      try (var rows = sql.executeQuery()) {
        assertFalse(rows.next());
      }
    }
  }

  @Test
  void ownedObjectsLeaveTheLoginDisabledAndDataIntact() throws Exception {
    var id = UUID.randomUUID();
    var password = UUID.randomUUID().toString();
    grants.provision(id, policyRole, password.toCharArray(), Instant.now().plusSeconds(60));
    var name = PostgresGrants.username(id);
    try (var c = admin.getConnection();
        var q = c.createStatement()) {
      q.execute("CREATE SCHEMA owned_by_request AUTHORIZATION " + name);
      assertThrows(OwnedObjectsException.class, () -> grants.remove(id));
      assertThrows(SQLException.class, () -> admin.getConnection(name, password));
      try (var row = q.executeQuery("SELECT to_regnamespace('owned_by_request') IS NOT NULL")) {
        assertTrue(row.next());
        assertTrue(row.getBoolean(1));
      }
      q.execute("DROP SCHEMA owned_by_request");
      grants.remove(id);
    }
  }

  @BeforeAll
  static void open() throws SQLException {
    database.start();
    admin.setURL(database.getJdbcUrl());
    admin.setUser(database.getUsername());
    admin.setPassword(database.getPassword());
    try (var conn = admin.getConnection();
        var sql = conn.createStatement()) {
      sql.execute(
          """
          CREATE ROLE "Quarterly ""Readers"" O'Brien" NOLOGIN
          """);
      sql.execute("CREATE TABLE report (id int)");
      sql.execute("INSERT INTO report VALUES (1)");
      sql.execute(
          """
          GRANT SELECT ON report TO "Quarterly ""Readers"" O'Brien"
          """);
    }
  }

  @Test
  void restrictedAdministratorManagesOnlyItsGrants() throws Exception {
    String password = "Aa1!" + UUID.randomUUID();
    try (var connection = admin.getConnection();
        var sql = connection.createStatement()) {
      sql.execute("CREATE ROLE gl_limited LOGIN CREATEROLE PASSWORD '" + password + "'");
      sql.execute("GRANT pg_signal_backend TO gl_limited");
      sql.execute(
          """
          GRANT "Quarterly ""Readers"" O'Brien" TO gl_limited WITH ADMIN TRUE, INHERIT FALSE, SET FALSE
          """);
    }
    var limited = new PGSimpleDataSource();
    limited.setURL(database.getJdbcUrl());
    limited.setUser("gl_limited");
    limited.setPassword(password);
    verifyLifecycle(new PostgresGrants(limited), admin, policyRole);
    try (var connection = limited.getConnection();
        var sql = connection.createStatement()) {
      assertThrows(SQLException.class, () -> sql.execute("CREATE DATABASE prohibited"));
      assertThrows(SQLException.class, () -> sql.execute("SELECT id FROM report"));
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
