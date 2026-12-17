package dev.ahmershah.grantlapse.engines;

import static org.junit.jupiter.api.Assertions.*;

import com.mysql.cj.jdbc.MysqlDataSource;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.mysql.MySQLContainer;

class MysqlGrantsTest extends GrantContract {
  MysqlGrantsTest() {
    super(grants, admin, role);
  }

  static final MySQLContainer database =
      new MySQLContainer(System.getProperty("grantlapse.mysql.image", "mysql:8.4.13"));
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

  @Test
  void restrictedAdministratorManagesGrants() throws Exception {
    String password = "Aa1!" + UUID.randomUUID();
    try (var connection = admin.getConnection();
        var sql = connection.createStatement()) {
      sql.execute("CREATE USER 'gl_limited'@'%' IDENTIFIED BY '" + password + "' REQUIRE SSL");
      sql.execute("GRANT CREATE USER, PROCESS, CONNECTION_ADMIN ON *.* TO 'gl_limited'@'%'");
      sql.execute("GRANT SELECT (User, Host, User_attributes) ON mysql.user TO 'gl_limited'@'%'");
      sql.execute("GRANT 'report_reader' TO 'gl_limited'@'%' WITH ADMIN OPTION");
      sql.execute("SET DEFAULT ROLE 'report_reader' TO 'gl_limited'@'%'");
    }
    var limited = new MysqlDataSource();
    limited.setServerName(database.getHost());
    limited.setPort(database.getMappedPort(3306));
    limited.setDatabaseName(database.getDatabaseName());
    limited.setSslMode("REQUIRED");
    limited.setUser("gl_limited");
    limited.setPassword(password);
    verifyLifecycle(new MysqlGrants(limited), admin, role);
    try (var connection = limited.getConnection();
        var sql = connection.createStatement()) {
      assertThrows(SQLException.class, () -> sql.execute("DELETE FROM report"));
    }
  }

  @AfterAll
  static void stop() {
    database.stop();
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
  void dependentViewPreventsRemovalAndLeavesLoginLocked() throws Exception {
    UUID id = UUID.randomUUID();
    String name = MysqlGrants.username(id);
    String password = UUID.randomUUID().toString();
    grants.provision(id, role, password::toCharArray, Instant.now().plusSeconds(60));
    try (var connection = admin.getConnection();
        var statement = connection.createStatement()) {
      statement.execute(
          "CREATE DEFINER='" + name + "'@'%' VIEW owned_report AS SELECT id FROM report");
      try {
        assertThrows(OwnedObjectsException.class, () -> grants.remove(id));
        assertThrows(SQLException.class, () -> admin.getConnection(name, password));
        try (var rows = statement.executeQuery("SELECT id FROM owned_report")) {
          assertTrue(rows.next());
          assertEquals(1, rows.getInt(1));
        }
      } finally {
        statement.execute("DROP VIEW owned_report");
        grants.remove(id);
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

  @Test
  void expiredWindowsAndAmbiguousAccountsAreRejected() throws Exception {
    UUID expired = UUID.randomUUID();
    char[] credential = "Fixture-password".toCharArray();
    assertThrows(
        IllegalStateException.class,
        () -> grants.provision(expired, role, () -> credential, Instant.now().minusSeconds(1)));
    assertArrayEquals(new char[credential.length], credential);
    grants.remove(expired);
    UUID id = UUID.randomUUID();
    String name = MysqlGrants.username(id);
    String marker = "grantlapse.ahmershah.dev/" + id;
    try (var connection = admin.getConnection();
        var sql = connection.createStatement()) {
      sql.execute("CREATE USER '" + name + "'@'localhost' ACCOUNT LOCK COMMENT '" + marker + "'");
      try {
        assertThrows(SQLException.class, () -> grants.remove(id));
        sql.execute("CREATE USER '" + name + "'@'%' ACCOUNT LOCK COMMENT '" + marker + "'");
        assertThrows(SQLException.class, () -> grants.remove(id));
        try (var rows =
            sql.executeQuery("SELECT COUNT(*) FROM mysql.user WHERE USER='" + name + "'")) {
          assertTrue(rows.next());
          assertEquals(2, rows.getInt(1));
        }
      } finally {
        sql.execute("DROP USER IF EXISTS '" + name + "'@'localhost','" + name + "'@'%'");
      }
    }
  }
}
