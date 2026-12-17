package dev.ahmershah.grantlapse.operator;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.UUID;
import javax.sql.DataSource;

final class NotificationRepository {
  static final int MAX_ATTEMPTS = 8;
  private final DataSource dataSource;

  NotificationRepository(DataSource dataSource) {
    this.dataSource = dataSource;
  }

  record Delivery(
      UUID id,
      String channel,
      int attempts,
      String namespace,
      String request,
      String policy,
      String event,
      String phase,
      String actor,
      String occurredAt) {}

  Delivery claim(String namespace, String channel) throws SQLException {
    try (var connection = dataSource.getConnection();
        var claim =
            connection.prepareStatement(
                """
          WITH candidate AS (
            SELECT n.event_id, n.channel FROM grantlapse_notification n
            JOIN grantlapse_audit a ON a.id = n.event_id
            WHERE a.namespace = ? AND n.channel = ? AND n.delivered_at IS NULL
              AND n.attempts < ? AND n.next_attempt <= now()
              AND (n.lease_until IS NULL OR n.lease_until <= now())
            ORDER BY n.next_attempt, n.event_id LIMIT 1 FOR UPDATE OF n SKIP LOCKED
          ), leased AS (
            UPDATE grantlapse_notification n SET attempts = n.attempts + 1,
              lease_until = now() + interval '60 seconds'
            FROM candidate c WHERE n.event_id = c.event_id AND n.channel = c.channel
            RETURNING n.event_id, n.channel, n.attempts
          )
          SELECT l.event_id, l.channel, l.attempts, a.namespace, a.request_name, a.policy,
            a.event, a.phase, a.actor, a.occurred_at
          FROM leased l JOIN grantlapse_audit a ON a.id = l.event_id
          """)) {
      claim.setString(1, namespace);
      claim.setString(2, channel);
      claim.setInt(3, MAX_ATTEMPTS);
      try (var rows = claim.executeQuery()) {
        if (!rows.next()) return null;
        return new Delivery(
            rows.getObject(1, UUID.class),
            rows.getString(2),
            rows.getInt(3),
            rows.getString(4),
            rows.getString(5),
            rows.getString(6),
            rows.getString(7),
            rows.getString(8),
            rows.getString(9),
            rows.getObject(10, OffsetDateTime.class).toString());
      }
    }
  }

  void complete(Delivery delivery, boolean success) throws SQLException {
    try (var connection = dataSource.getConnection();
        var update =
            connection.prepareStatement(
                """
          UPDATE grantlapse_notification SET lease_until = NULL,
            delivered_at = CASE WHEN ? THEN now() ELSE delivered_at END,
            next_attempt = now() + (? * interval '1 second')
          WHERE event_id = ? AND channel = ? AND attempts = ? AND delivered_at IS NULL
          """)) {
      update.setBoolean(1, success);
      update.setLong(2, Math.min(3600, 15L << delivery.attempts()));
      update.setObject(3, delivery.id());
      update.setString(4, delivery.channel());
      update.setInt(5, delivery.attempts());
      update.executeUpdate();
    }
  }
}
