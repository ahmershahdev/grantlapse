package dev.ahmershah.grantlapse.operator;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;

final class AuditRepository {
  private final DataSource dataSource;
  private boolean migrated;

  AuditRepository(DataSource dataSource) {
    this.dataSource = dataSource;
  }

  synchronized void migrate() {
    if (!migrated) {
      Flyway.configure()
          .dataSource(dataSource)
          .locations("classpath:db/audit")
          .cleanDisabled(true)
          .load()
          .migrate();
      migrated = true;
    }
  }

  void record(AccessRequest request) throws SQLException {
    if (request.getStatus() == null || request.getStatus().audit().isEmpty()) return;
    migrate();
    var spec = request.getSpec();
    var metadata = request.getMetadata();
    try (var connection = dataSource.getConnection();
        var insert =
            connection.prepareStatement(
                """
          INSERT INTO grantlapse_audit
            (id, namespace, request_uid, request_name, policy, requester, event, phase, actor, occurred_at)
          VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
          ON CONFLICT (id) DO NOTHING
          """)) {
      for (var event : request.getStatus().audit()) {
        insert.setObject(1, UUID.fromString(event.id()));
        insert.setString(2, metadata.getNamespace());
        insert.setObject(3, UUID.fromString(metadata.getUid()));
        insert.setString(4, metadata.getName());
        insert.setString(5, spec.policyRef());
        insert.setString(6, spec.requester() == null ? "system:unknown" : spec.requester());
        insert.setString(7, event.event());
        insert.setString(8, event.phase());
        insert.setString(9, event.actor());
        insert.setObject(10, OffsetDateTime.parse(event.at()));
        insert.addBatch();
      }
      insert.executeBatch();
    }
  }
}
