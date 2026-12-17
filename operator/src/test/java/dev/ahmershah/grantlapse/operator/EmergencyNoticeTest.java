package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.events.v1.Event;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import org.junit.jupiter.api.Test;

@EnableKubernetesMockClient(crud = true)
class EmergencyNoticeTest {
  KubernetesClient client;

  @Test
  void warnsOnceForAnEmergencyAndLeavesTheRequestPending() {
    var controller = new AccessController(client);
    var policy = new AccessPolicy();
    policy.setMetadata(
        new ObjectMetaBuilder().withNamespace(client.getNamespace()).withName("reader").build());
    policy.setSpec(
        new AccessPolicy.Spec(
            "db", "reader", 5, java.util.List.of("analyst"), java.util.List.of("manager")));
    client.resource(policy).create();
    var endpoint = new DecisionEndpoint(client, null);
    for (boolean emergency : new boolean[] {false, true}) {
      var request = new AccessRequest();
      request.setMetadata(
          new ObjectMetaBuilder()
              .withNamespace(client.getNamespace())
              .withName("urgent-" + emergency)
              .build());
      request.setSpec(
          new AccessRequest.Spec("reader", 1, "Private incident details", "analyst", emergency));
      var entry = client.resource(request);
      var created = entry.create();
      controller.reconcile(created, null);
      var pending = entry.get();
      assertTrue(
          client
              .resources(Event.class)
              .inNamespace(client.getNamespace())
              .list()
              .getItems()
              .isEmpty());
      endpoint.recordDecision(
          pending.getMetadata().getName(),
          new DecisionIdentity.Actor("analyst", false),
          new DecisionEndpoint.Decision(
              pending.getMetadata().getUid(),
              pending.getMetadata().getResourceVersion(),
              "confirm"));
      var notices =
          client.resources(Event.class).inNamespace(client.getNamespace()).list().getItems();
      assertEquals(emergency ? 1 : 0, notices.size());
      assertEquals("Requested", entry.get().getStatus().phase());
      if (emergency) {
        EmergencyNotice.publish(client, created);
        assertEquals(
            1,
            client
                .resources(Event.class)
                .inNamespace(client.getNamespace())
                .list()
                .getItems()
                .size());
        var event = notices.getFirst();
        assertEquals("Warning", event.getType());
        assertEquals("EmergencyAccessRequested", event.getReason());
        assertEquals(created.getMetadata().getUid(), event.getRegarding().getUid());
        assertFalse(event.getNote().contains("Private incident details"));
      }
    }
  }
}
