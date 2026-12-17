package dev.ahmershah.grantlapse.operator;

import io.fabric8.kubernetes.client.KubernetesClient;
import io.quarkus.mailer.Mail;
import io.quarkus.mailer.Mailer;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.jboss.logging.Logger;
import tools.jackson.databind.ObjectMapper;

@ApplicationScoped
public class NotificationWorker {
  private static final Logger LOG = Logger.getLogger(NotificationWorker.class);
  private final AuditStore store;
  private final KubernetesClient client;
  private final NotificationSettings settings;
  private final ObjectMapper json;
  private final Mailer mailer;
  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(5))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();

  public NotificationWorker(
      AuditStore store,
      KubernetesClient client,
      NotificationSettings settings,
      ObjectMapper json,
      Mailer mailer) {
    this.store = store;
    this.client = client;
    this.settings = settings;
    this.json = json;
    this.mailer = mailer;
  }

  @Scheduled(every = "5s", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
  void deliver() {
    if (!store.enabled() || settings.channels().isEmpty()) return;
    try {
      var repository = store.repository().notifications();
      for (var channel : settings.channels()) {
        var delivery = repository.claim(client.getNamespace(), channel);
        if (delivery == null) continue;
        boolean success = send(delivery);
        repository.complete(delivery, success);
        if (!success && delivery.attempts() >= NotificationRepository.MAX_ATTEMPTS) {
          LOG.warn("Notification delivery exhausted retry budget");
        }
      }
    } catch (SQLException | RuntimeException unavailable) {
      LOG.warn("Notification delivery will retry");
    }
  }

  boolean send(NotificationRepository.Delivery delivery) {
    try {
      String id = delivery.id().toString();
      String payload =
          json.writeValueAsString(
              Map.of(
                  "id",
                  id,
                  "namespace",
                  delivery.namespace(),
                  "request",
                  delivery.request(),
                  "policy",
                  delivery.policy(),
                  "event",
                  delivery.event(),
                  "phase",
                  delivery.phase(),
                  "actor",
                  delivery.actor(),
                  "occurredAt",
                  delivery.occurredAt()));
      if ("email".equals(delivery.channel())) {
        mailer.send(
            Mail.withText(
                settings.recipient(), "GrantLapse " + delivery.event() + " " + id, payload));
        return true;
      }
      String timestamp = Long.toString(Instant.now().getEpochSecond());
      var request =
          HttpRequest.newBuilder(settings.webhook())
              .timeout(Duration.ofSeconds(10))
              .header("Content-Type", "application/json")
              .header("X-GrantLapse-Event", id)
              .header("X-GrantLapse-Timestamp", timestamp)
              .header("X-GrantLapse-Signature", settings.signature(id, timestamp, payload))
              .POST(HttpRequest.BodyPublishers.ofString(payload))
              .build();
      int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
      return status >= 200 && status < 300;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    } catch (IOException | GeneralSecurityException | RuntimeException failed) {
      return false;
    }
  }
}
