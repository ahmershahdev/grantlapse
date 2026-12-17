package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.quarkus.mailer.Mail;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class NotificationWorkerTest {
  @Test
  void sendsAnEmailWithAnEventIdentifierAndSafeAuditPayload() {
    var sent = new AtomicReference<Mail>();
    var settings =
        new NotificationSettings(
            Optional.empty(), Optional.empty(), Optional.of("fixture@example.test"));
    var worker =
        new NotificationWorker(
            null, null, settings, new ObjectMapper(), messages -> sent.set(messages[0]));
    var id = UUID.randomUUID();
    var delivery =
        new NotificationRepository.Delivery(
            id,
            "email",
            1,
            "test",
            "review",
            "reports",
            "Expired",
            "Expired",
            "system:grantlapse",
            "2026-12-17T00:00:00Z");
    assertTrue(worker.send(delivery));
    assertTrue(sent.get().getTo().contains("fixture@example.test"));
    assertTrue(sent.get().getSubject().contains(id.toString()));
    assertTrue(sent.get().getText().contains("\"event\":\"Expired\""));
    assertFalse(sent.get().getText().contains("password"));
  }
}
