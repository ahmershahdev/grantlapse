package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class RemovalMetricsTest {
  @Test
  void tracksFailedAndLateRemovalAttempts() {
    var registry = new SimpleMeterRegistry();
    try {
      var metrics = new RemovalMetrics(null, registry);
      var status =
          new AccessRequest.Status(
              "Active",
              "alice",
              "bob",
              null,
              "2026-12-17T00:00:00Z",
              "db",
              "uid",
              "reader",
              "version",
              "secret");
      metrics.removed(status, Instant.parse("2026-12-17T00:00:29Z"));
      assertEquals(0, registry.counter("grantlapse.removal.late").count());
      metrics.removed(status, Instant.parse("2026-12-17T00:00:30Z"));
      assertEquals(1, registry.counter("grantlapse.removal.late").count());
      metrics.failed();
      assertEquals(1, registry.counter("grantlapse.removal.failures").count());
    } finally {
      registry.close();
    }
  }
}
