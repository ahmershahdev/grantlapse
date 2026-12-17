package dev.ahmershah.grantlapse.engines;

import static org.junit.jupiter.api.Assertions.*;

import com.microsoft.sqlserver.jdbc.SQLServerDataSource;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.testcontainers.mssqlserver.MSSQLServerContainer;

class SqlServerGrantsTest {
  @Test
  void validatesTheRoleBeforeOpeningAConnection() {
    var grants = new SqlServerGrants(null);
    UUID id = UUID.randomUUID();
    assertTrue(grants.loginName(id).matches("gl_[a-f0-9]{32}"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            grants.provision(
                id, "role]; DROP LOGIN", () -> new char[0], Instant.now().plusSeconds(60)));
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "GRANTLAPSE_SQLSERVER_EULA", matches = "Y")
  void grantsARestrictedLoginAndRemovesItWithOpenSessions() throws Exception {
    try (var server =
        new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-CU20-ubuntu-22.04")
            .acceptLicense()) {
      server.start();
      var admin = new SQLServerDataSource();
      admin.setURL(server.getJdbcUrl());
      admin.setUser(server.getUsername());
      admin.setPassword(server.getPassword());
      try (var connection = admin.getConnection();
          var statement = connection.createStatement()) {
        statement.execute("CREATE DATABASE reports");
      }
      admin.setDatabaseName("reports");
      try (var connection = admin.getConnection();
          var statement = connection.createStatement()) {
        statement.execute("CREATE TABLE report (id int)");
        statement.execute("INSERT INTO report VALUES (1)");
        statement.execute("CREATE ROLE report_reader");
        statement.execute("GRANT SELECT ON report TO report_reader");
      }
      var grants = new SqlServerGrants(admin);
      UUID id = UUID.randomUUID();
      String login = grants.loginName(id);
      String password = "Aa1!" + UUID.randomUUID();
      Instant expiry = Instant.now().plusSeconds(60);
      try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
        var first =
            pool.submit(
                () -> {
                  grants.provision(id, "report_reader", password::toCharArray, expiry);
                  return null;
                });
        var second =
            pool.submit(
                () -> {
                  grants.provision(id, "report_reader", password::toCharArray, expiry);
                  return null;
                });
        first.get();
        second.get();
      }
      try (var connection = admin.getConnection(login, password);
          var statement = connection.createStatement()) {
        try (var rows = statement.executeQuery("SELECT id FROM report")) {
          assertTrue(rows.next());
          assertEquals(1, rows.getInt(1));
        }
        assertThrows(SQLException.class, () -> statement.execute("DELETE FROM report"));
        grants.remove(id);
        assertThrows(SQLException.class, () -> statement.execute("SELECT id FROM report"));
      }
      assertThrows(SQLException.class, () -> admin.getConnection(login, password));
      grants.remove(id);
    }
  }
}
