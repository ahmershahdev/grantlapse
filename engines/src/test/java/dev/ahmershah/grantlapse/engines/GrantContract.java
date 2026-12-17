package dev.ahmershah.grantlapse.engines;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Executors;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

abstract class GrantContract {
  private final DatabaseGrants adapter;
  private final DataSource database;
  private final String role;

  GrantContract(DatabaseGrants adapter, DataSource database, String role) {
    this.adapter = adapter;
    this.database = database;
    this.role = role;
  }

  @Test
  void concurrentRetriesGrantOnlyTheRoleAndRemovalEndsTheSession() throws Exception {
    verifyLifecycle(adapter, database, role);
  }

  static void verifyLifecycle(DatabaseGrants adapter, DataSource database, String role)
      throws Exception {
    UUID id = UUID.randomUUID();
    String login = adapter.loginName(id);
    String password = "Aa1!" + UUID.randomUUID();
    Instant expiry = Instant.now().plusSeconds(120);
    try {
      try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
        var first =
            pool.submit(
                () -> {
                  adapter.provision(id, role, password::toCharArray, expiry);
                  return null;
                });
        var second =
            pool.submit(
                () -> {
                  adapter.provision(id, role, password::toCharArray, expiry);
                  return null;
                });
        first.get();
        second.get();
      }
      try (var session = database.getConnection(login, password);
          var statement = session.createStatement()) {
        try (var result = statement.executeQuery("SELECT id FROM report")) {
          assertTrue(result.next());
          assertEquals(1, result.getInt(1));
        }
        assertThrows(SQLException.class, () -> statement.execute("DELETE FROM report"));
        adapter.remove(id);
        assertThrows(SQLException.class, () -> statement.execute("SELECT id FROM report"));
      }
      assertThrows(SQLException.class, () -> database.getConnection(login, password));
    } finally {
      adapter.remove(id);
    }
  }
}
