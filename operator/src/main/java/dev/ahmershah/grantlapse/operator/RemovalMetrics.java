package dev.ahmershah.grantlapse.operator;

import io.fabric8.kubernetes.client.KubernetesClient;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

@ApplicationScoped
public class RemovalMetrics {
  private final KubernetesClient client;
  private final Counter failures;
  private final Counter late;
  private final Counter collectionFailures;
  private final AtomicInteger overdue = new AtomicInteger();

  public RemovalMetrics(KubernetesClient client, MeterRegistry registry) {
    this.client = client;
    this.failures = registry.counter("grantlapse.removal.failures");
    this.late = registry.counter("grantlapse.removal.late");
    this.collectionFailures = registry.counter("grantlapse.metrics.collection.failures");
    registry.gauge("grantlapse.overdue.grants", overdue);
  }

  void failed() {
    failures.increment();
  }

  void removed(AccessRequest.Status status, Instant now) {
    if (isLate(status, now)) late.increment();
  }

  static boolean isLate(AccessRequest.Status status, Instant now) {
    return status != null
        && status.credentialSecretRef() != null
        && status.expiresAt() != null
        && !now.isBefore(Instant.parse(status.expiresAt()).plusSeconds(30));
  }

  @Scheduled(every = "15s", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
  void collect() {
    try {
      Instant now = Instant.now();
      var requests =
          client
              .resources(AccessRequest.class)
              .inNamespace(client.getNamespace())
              .list()
              .getItems();
      overdue.set(
          (int) requests.stream().filter(request -> isLate(request.getStatus(), now)).count());
    } catch (RuntimeException failed) {
      collectionFailures.increment();
    }
  }
}
