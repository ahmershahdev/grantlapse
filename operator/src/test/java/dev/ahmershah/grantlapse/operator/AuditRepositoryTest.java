package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

class AuditRepositoryTest {
  @Test
  void persistsEachEventOnceAndRejectsMutation() throws Exception {
    try (var postgres = new PostgreSQLContainer("postgres:17-alpine")) {
      postgres.start();
      var data = new PGSimpleDataSource();
      data.setURL(postgres.getJdbcUrl());
      data.setUser(postgres.getUsername());
      data.setPassword(postgres.getPassword());
      var repository = new AuditRepository(data);
      var request = new AccessRequest();
      request.setMetadata(
          new ObjectMetaBuilder()
              .withNamespace("test")
              .withName("review")
              .withUid(UUID.randomUUID().toString())
              .build());
      request.setSpec(new AccessRequest.Spec("reports", 2, "fixture", "alice"));
      request.setStatus(
          new AccessRequest.Status(
                  "Requested", null, null, null, null, null, null, null, null, null)
              .withAudit(
                  List.of(
                      new AccessRequest.AuditEntry(
                          UUID.randomUUID().toString(),
                          "Requested",
                          "Requested",
                          "alice",
                          Instant.now().toString()))));
      repository.record(request, List.of("webhook", "email"));
      repository.record(request, List.of("webhook", "email"));
      var filter = new AuditRepository.Filter(null, null, null, null);
      assertEquals(
          1,
          repository.search("test", new DecisionIdentity.Actor("alice", false), filter, 10).size());
      assertTrue(
          repository
              .search("test", new DecisionIdentity.Actor("bob", false), filter, 10)
              .isEmpty());
      assertEquals(
          1, repository.search("test", new DecisionIdentity.Actor("bob", true), filter, 10).size());
      assertTrue(
          repository
              .search(
                  "test",
                  new DecisionIdentity.Actor("alice", false),
                  new AuditRepository.Filter(null, "review' OR '1'='1", null, null),
                  10)
              .isEmpty());
      assertTrue(
          repository
              .search("other", new DecisionIdentity.Actor("alice", true), filter, 10)
              .isEmpty());
      var notifications = repository.notifications();
      try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
        var first = pool.submit(() -> notifications.claim("test", "webhook"));
        var second = pool.submit(() -> notifications.claim("test", "webhook"));
        var a = first.get();
        var b = second.get();
        assertTrue((a == null) != (b == null));
        notifications.complete(a == null ? b : a, true);
      }
      assertNull(notifications.claim("test", "webhook"));
      var email = notifications.claim("test", "email");
      assertNotNull(email);
      notifications.complete(email, false);
      assertNull(notifications.claim("test", "email"));
      try (var connection = data.getConnection();
          var statement = connection.createStatement()) {
        try (var rows =
            statement.executeQuery(
                "SELECT count(*) FROM grantlapse_audit WHERE requester='alice'")) {
          assertTrue(rows.next());
          assertEquals(1, rows.getInt(1));
        }
        assertThrows(
            SQLException.class,
            () -> statement.executeUpdate("UPDATE grantlapse_audit SET actor='bob'"));
        assertThrows(
            SQLException.class, () -> statement.executeUpdate("DELETE FROM grantlapse_audit"));
        assertThrows(
            SQLException.class, () -> statement.executeUpdate("TRUNCATE grantlapse_audit"));
      }
    }
  }
}
