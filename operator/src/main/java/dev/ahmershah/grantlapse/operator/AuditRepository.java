package dev.ahmershah.grantlapse.operator;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;

final class AuditRepository {
  private static final Set<String> NOTIFY_EVENTS = Set.of("Requested", "Expired", "Revoked");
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

  record Event(
      String id,
      String requestUid,
      String request,
      String policy,
      String requester,
      String event,
      String phase,
      String actor,
      String occurredAt) {}

  record Filter(String phase, String request, OffsetDateTime after, OffsetDateTime before) {}

  List<Event> search(String namespace, DecisionIdentity.Actor actor, Filter filter, int limit)
      throws SQLException {
    migrate();
    try (var connection = dataSource.getConnection();
        var query =
            connection.prepareStatement(
                """
          SELECT id, request_uid, request_name, policy, requester, event, phase, actor, occurred_at
          FROM grantlapse_audit
          WHERE namespace = ? AND (? OR requester = ? OR actor = ?)
            AND (CAST(? AS text) IS NULL OR phase = ?)
            AND (CAST(? AS text) IS NULL OR request_name = ?)
            AND (CAST(? AS timestamptz) IS NULL OR occurred_at >= ?)
            AND (CAST(? AS timestamptz) IS NULL OR occurred_at <= ?)
          ORDER BY occurred_at DESC, id DESC LIMIT ?
          """)) {
      query.setString(1, namespace);
      query.setBoolean(2, actor.administrator());
      query.setString(3, actor.username());
      query.setString(4, actor.username());
      query.setString(5, filter.phase());
      query.setString(6, filter.phase());
      query.setString(7, filter.request());
      query.setString(8, filter.request());
      query.setObject(9, filter.after());
      query.setObject(10, filter.after());
      query.setObject(11, filter.before());
      query.setObject(12, filter.before());
      query.setInt(13, limit);
      var events = new ArrayList<Event>();
      try (var rows = query.executeQuery()) {
        while (rows.next())
          events.add(
              new Event(
                  rows.getString(1),
                  rows.getString(2),
                  rows.getString(3),
                  rows.getString(4),
                  rows.getString(5),
                  rows.getString(6),
                  rows.getString(7),
                  rows.getString(8),
                  rows.getObject(9, OffsetDateTime.class).toString()));
      }
      return List.copyOf(events);
    }
  }

  void record(AccessRequest request) throws SQLException {
    record(request, List.of());
  }

  void record(AccessRequest request, List<String> channels) throws SQLException {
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
                """);
        var enqueue =
            connection.prepareStatement(
                "INSERT INTO grantlapse_notification(event_id, channel) VALUES (?, ?) ON CONFLICT DO NOTHING")) {
      connection.setAutoCommit(false);
      try {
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
          if (insert.executeUpdate() == 1 && NOTIFY_EVENTS.contains(event.event())) {
            for (String channel : channels) {
              enqueue.setObject(1, UUID.fromString(event.id()));
              enqueue.setString(2, channel);
              enqueue.addBatch();
            }
          }
        }
        enqueue.executeBatch();
        connection.commit();
      } catch (SQLException | RuntimeException error) {
        connection.rollback();
        throw error;
      }
    }
  }

  NotificationRepository notifications() {
    migrate();
    return new NotificationRepository(dataSource);
  }
}
