package dev.ahmershah.grantlapse.operator;

import io.fabric8.kubernetes.api.model.MicroTime;
import io.fabric8.kubernetes.api.model.events.v1.EventBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.UUID;

final class EmergencyNotice {
  private static final String REPORTER = "grantlapse.ahmershah.dev/access";
  private static final String INSTANCE = UUID.randomUUID().toString();
  private static final DateTimeFormatter TIME =
      new DateTimeFormatterBuilder().appendInstant(6).toFormatter();

  static void publish(KubernetesClient client, AccessRequest request) {
    var meta = request.getMetadata();
    var event =
        new EventBuilder()
            .withNewMetadata()
            .withNamespace(meta.getNamespace())
            .withName("grantlapse-emergency-" + meta.getUid())
            .endMetadata()
            .withNewRegarding()
            .withApiVersion(request.getApiVersion())
            .withKind(request.getKind())
            .withNamespace(meta.getNamespace())
            .withName(meta.getName())
            .withUid(meta.getUid())
            .endRegarding()
            .withReason("EmergencyAccessRequested")
            .withType("Warning")
            .withAction("RequestReview")
            .withReportingController(REPORTER)
            .withReportingInstance(INSTANCE)
            .withEventTime(new MicroTime(TIME.format(Instant.now())))
            .withNote(
                "An emergency database access request needs review. Read the reason on the AccessRequest.")
            .build();
    var handle = client.resource(event);
    try {
      handle.create();
    } catch (KubernetesClientException error) {
      if (error.getCode() != 409) {
        throw error;
      }
      var existing = handle.get();
      if (existing == null
          || existing.getRegarding() == null
          || !meta.getUid().equals(existing.getRegarding().getUid())
          || !REPORTER.equals(existing.getReportingController())
          || !event.getReason().equals(existing.getReason())
          || !"Warning".equals(existing.getType())) {
        throw new IllegalStateException("An unrelated Event occupies the emergency notice name");
      }
    }
  }

  private EmergencyNotice() {}
}
