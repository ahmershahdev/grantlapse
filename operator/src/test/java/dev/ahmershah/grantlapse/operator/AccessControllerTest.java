package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

@EnableKubernetesMockClient(crud = true)
class AccessControllerTest {
  KubernetesClient client;

  @Test
  void finalizesCleanedRequestsAfterTheirServerIsRetired() {
    var request = new AccessRequest();
    request.setMetadata(
        new ObjectMetaBuilder().withName("completed").withNamespace("testing").build());
    request.setSpec(new AccessRequest.Spec("reader", 1, "Fixture", "analyst"));
    var stored = client.resource(request).create();
    stored.setStatus(
        new AccessRequest.Status(
            "Expired",
            "analyst",
            "manager",
            null,
            null,
            "retired",
            "former-server",
            "reader",
            "1",
            null));
    var expired = client.resource(stored).replaceStatus();
    assertDoesNotThrow(() -> new AccessController(client).cleanup(expired, null));
  }

  @Test
  void ignoresUserSuppliedIdentityAndBindsVerifiedApprovalBeforeProvisioning() {
    var namespace = "testing";
    var server = new DatabaseServer();
    server.setMetadata(
        new ObjectMetaBuilder().withName("reports").withNamespace(namespace).build());
    server.setSpec(new DatabaseServer.Spec("PostgreSQL", "reports", 5432, "reports", "admin"));
    var target = client.resource(server).create();
    var policy = new AccessPolicy();
    policy.setMetadata(new ObjectMetaBuilder().withName("reader").withNamespace(namespace).build());
    policy.setSpec(
        new AccessPolicy.Spec("reports", "reader", 60, List.of("analyst"), List.of("manager")));
    client.resource(policy).create();
    var controller = new AccessController(client);
    for (String name : List.of("unstamped", "verified")) {
      var request = new AccessRequest();
      request.setMetadata(new ObjectMetaBuilder().withName(name).withNamespace(namespace).build());
      request.setSpec(new AccessRequest.Spec("reader", 30, "Quarterly report", "analyst"));
      var entry = client.resource(request);
      controller.reconcile(entry.create(), null);
      var current = entry.get();
      assertEquals("Requested", current.getStatus().phase());
      String verified = name.equals("verified") ? "analyst" : null;
      current.setStatus(
          new AccessRequest.Status(
              "Approved",
              verified,
              "manager",
              Instant.now().toString(),
              null,
              null,
              null,
              null,
              null,
              null));
      controller.reconcile(client.resource(current).replaceStatus(), null);
      var result = entry.get().getStatus();
      if (verified == null) {
        assertEquals("Failed", result.phase());
      } else {
        assertEquals("Approved", result.phase());
        assertEquals(target.getMetadata().getUid(), result.serverUid());
        assertEquals("reader", result.role());
        assertNotNull(result.expiresAt());
      }
    }
    assertTrue(client.secrets().inNamespace(namespace).list().getItems().isEmpty());
  }
}
