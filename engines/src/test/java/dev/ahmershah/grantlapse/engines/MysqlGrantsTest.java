package dev.ahmershah.grantlapse.engines;

import static org.junit.jupiter.api.Assertions.*;

import com.mysql.cj.jdbc.MysqlDataSource;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.mysql.MySQLContainer;

class MysqlGrantsTest {
  static final MySQLContainer database = new MySQLContainer("mysql:8.4.13");
  static final MysqlDataSource admin = new MysqlDataSource();
  static final MysqlGrants grants = new MysqlGrants(admin);
  static final String role = "report_reader";

  @BeforeAll
  static void start() throws Exception {
    database.start();
    admin.setServerName(database.getHost());
    admin.setPort(database.getMappedPort(3306));
    admin.setDatabaseName(database.getDatabaseName());
    admin.setSslMode("REQUIRED");
    admin.setUser("root");
    admin.setPassword(database.getPassword());
    try (var connection = admin.getConnection();
        var sql = connection.createStatement()) {
      sql.execute("CREATE TABLE report (id INT)");
      sql.execute("INSERT INTO report VALUES (1)");
      sql.execute("CREATE ROLE 'report_reader'");
      sql.execute("GRANT SELECT ON " + database.getDatabaseName() + ".report TO 'report_reader'");
    }
  }

  @AfterAll
  static void stop() {
    database.stop();
  }

  @Test
  void concurrentRetriesGrantOnlyTheRoleAndRemovalEndsTheSession() throws Exception {
    UUID id = UUID.randomUUID();
    String password = UUID.randomUUID().toString();
    Instant expiry = Instant.now().plusSeconds(120);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var first =
          pool.submit(
              () -> {
                grants.provision(id, role, password::toCharArray, expiry);
                return null;
              });
      var second =
          pool.submit(
              () -> {
                grants.provision(id, role, password::toCharArray, expiry);
                return null;
              });
      first.get();
      second.get();
    }
    try (var connection = admin.getConnection(MysqlGrants.username(id), password);
        var sql = connection.createStatement()) {
      try (var rows = sql.executeQuery("SELECT id FROM report")) {
        assertTrue(rows.next());
        assertEquals(1, rows.getInt(1));
      }
      assertThrows(SQLException.class, () -> sql.execute("DELETE FROM report"));
      grants.remove(id);
      assertThrows(SQLException.class, () -> sql.execute("SELECT id FROM report"));
    }
    assertThrows(SQLException.class, () -> admin.getConnection(MysqlGrants.username(id), password));
    grants.remove(id);
  }

  @Test
  void refusesAnUnrelatedAccountAndInvalidPolicyRole() throws Exception {
    UUID id = UUID.randomUUID();
    String name = MysqlGrants.username(id);
    assertTrue(name.matches("gl_[A-Za-z0-9_-]{22}"));
    try (var connection = admin.getConnection();
        var sql = connection.createStatement()) {
      sql.execute("CREATE USER '" + name + "'@'%' ACCOUNT LOCK");
      try {
        assertThrows(
            SQLException.class,
            () -> grants.provision(id, role, () -> new char[0], Instant.now().plusSeconds(60)));
        assertThrows(SQLException.class, () -> grants.remove(id));
        assertThrows(
            IllegalArgumentException.class,
            () ->
                grants.provision(
                    id, "x'; DROP USER", () -> new char[0], Instant.now().plusSeconds(60)));
        try (var rows =
            sql.executeQuery("SELECT USER FROM mysql.user WHERE USER = '" + name + "'")) {
          assertTrue(rows.next());
        }
      } finally {
        sql.execute("DROP USER '" + name + "'@'%'");
      }
    }
  }

  @Test
  void aFailedGrantStaysLockedAndCanBeCleanedUp() throws Exception {
    UUID id = UUID.randomUUID();
    String password = UUID.randomUUID().toString();
    assertThrows(
        SQLException.class,
        () ->
            grants.provision(
                id, "missing_role", password::toCharArray, Instant.now().plusSeconds(60)));
    assertThrows(SQLException.class, () -> admin.getConnection(MysqlGrants.username(id), password));
    grants.remove(id);
    grants.remove(id);
  }
}
