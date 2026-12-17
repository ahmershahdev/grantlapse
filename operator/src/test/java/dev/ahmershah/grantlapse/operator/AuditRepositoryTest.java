package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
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
      repository.record(request);
      repository.record(request);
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
