package dev.ahmershah.grantlapse.engines;

import static org.junit.jupiter.api.Assertions.*;

import com.microsoft.sqlserver.jdbc.SQLServerDataSource;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.testcontainers.mssqlserver.MSSQLServerContainer;

@EnabledIfEnvironmentVariable(named = "GRANTLAPSE_SQLSERVER_EULA", matches = "Y")
class SqlServerContractTest extends GrantContract {
  static MSSQLServerContainer server;
  static final SQLServerDataSource admin = new SQLServerDataSource();
  static final SqlServerGrants grants = new SqlServerGrants(admin);

  SqlServerContractTest() {
    super(grants, admin, "report_reader");
  }

  @BeforeAll
  static void start() throws Exception {
    server =
        new MSSQLServerContainer(
                System.getProperty(
                    "grantlapse.sqlserver.image",
                    "mcr.microsoft.com/mssql/server:2022-CU20-ubuntu-22.04"))
            .acceptLicense();
    server.start();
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
  }

  @AfterAll
  static void stop() {
    if (server != null) server.stop();
  }

  @Test
  void failedRoleGrantCannotLeaveAWorkingLogin() throws Exception {
    UUID id = UUID.randomUUID();
    String password = "Aa1!" + UUID.randomUUID();
    assertThrows(
        SQLException.class,
        () ->
            grants.provision(
                id, "missing_role", password::toCharArray, Instant.now().plusSeconds(60)));
    assertThrows(SQLException.class, () -> admin.getConnection(grants.loginName(id), password));
    grants.remove(id);
    grants.remove(id);
  }

  @Test
  void ownedSchemaRemainsIntactAndLoginIsDisabled() throws Exception {
    UUID id = UUID.randomUUID();
    String login = grants.loginName(id);
    String password = "Aa1!" + UUID.randomUUID();
    grants.provision(id, "report_reader", password::toCharArray, Instant.now().plusSeconds(60));
    try (var connection = admin.getConnection();
        var statement = connection.createStatement()) {
      statement.execute("CREATE SCHEMA owned_report AUTHORIZATION [" + login + "]");
      try {
        assertThrows(OwnedObjectsException.class, () -> grants.remove(id));
        assertThrows(SQLException.class, () -> admin.getConnection(login, password));
        try (var rows = statement.executeQuery("SELECT SCHEMA_ID('owned_report')")) {
          assertTrue(rows.next());
          assertNotNull(rows.getObject(1));
        }
      } finally {
        statement.execute("DROP SCHEMA owned_report");
        grants.remove(id);
      }
    }
  }
}
