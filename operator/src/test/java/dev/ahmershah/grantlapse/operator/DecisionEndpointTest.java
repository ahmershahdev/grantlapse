package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.ForbiddenException;
import java.util.List;
import org.junit.jupiter.api.Test;

@EnableKubernetesMockClient(crud = true)
class DecisionEndpointTest {
  KubernetesClient client;

  @Test
  void requiresTwoDistinctAuthenticatedPolicyMembersAndRejectsStaleDecisions() {
    var policy = new AccessPolicy();
    var ns = client.getNamespace();
    policy.setMetadata(new ObjectMetaBuilder().withName("reader").withNamespace(ns).build());
    policy.setSpec(
        new AccessPolicy.Spec(
            "db", "reader", 2, List.of("analyst"), List.of("manager", "analyst")));
    client.resource(policy).create();
    var endpoint = new DecisionEndpoint(client, null);
    for (var action : List.of("approve", "deny")) {
      var request = new AccessRequest();
      request.setMetadata(new ObjectMetaBuilder().withName(action).withNamespace(ns).build());
      request.setSpec(new AccessRequest.Spec("reader", 1, "Report", "analyst"));
      var entry = client.resource(request);
      new AccessController(client).reconcile(entry.create(), null);
      var initial = entry.get();
      assertEquals(
          409,
          assertThrows(
                  ClientErrorException.class,
                  () ->
                      endpoint.recordDecision(
                          action,
                          new DecisionIdentity.Actor("manager", false),
                          decision(initial, action)))
              .getResponse()
              .getStatus());
      assertThrows(
          ForbiddenException.class,
          () ->
              endpoint.recordDecision(
                  action,
                  new DecisionIdentity.Actor("other", false),
                  decision(initial, "confirm")));
      endpoint.recordDecision(
          action, new DecisionIdentity.Actor("analyst", false), decision(initial, "confirm"));
      var confirmed = entry.get();
      assertNull(confirmed.getStatus().approvedBy());
      assertEquals(
          client.resource(policy).get().getMetadata().getResourceVersion(),
          confirmed.getStatus().policyVersion());
      assertThrows(
          ForbiddenException.class,
          () ->
              endpoint.recordDecision(
                  action,
                  new DecisionIdentity.Actor("analyst", false),
                  decision(confirmed, action)));
      assertThrows(
          ForbiddenException.class,
          () ->
              endpoint.recordDecision(
                  action, new DecisionIdentity.Actor("other", false), decision(confirmed, action)));
      assertEquals(
          409,
          assertThrows(
                  ClientErrorException.class,
                  () ->
                      endpoint.recordDecision(
                          action,
                          new DecisionIdentity.Actor("manager", false),
                          decision(initial, action)))
              .getResponse()
              .getStatus());
      endpoint.recordDecision(
          action, new DecisionIdentity.Actor("manager", false), decision(confirmed, action));
      var outcome = entry.get();
      assertEquals(action.equals("approve") ? "Approved" : "Denied", outcome.getStatus().phase());
      assertEquals("manager", outcome.getStatus().approvedBy());
      var history = outcome.getStatus().audit();
      assertEquals(
          List.of("Requested", "Confirmed", action.equals("approve") ? "Approved" : "Denied"),
          history.stream().map(AccessRequest.AuditEntry::event).toList());
      assertEquals(
          List.of("analyst", "analyst", "manager"),
          history.stream().map(AccessRequest.AuditEntry::actor).toList());
      if ("approve".equals(action)) {
        var revised = client.resource(policy).get();
        revised.setSpec(
            new AccessPolicy.Spec(
                "db", "writer", 2, List.of("analyst"), List.of("manager", "analyst")));
        client.resource(revised).update();
        new AccessController(client).reconcile(outcome, null);
        assertEquals("Failed", entry.get().getStatus().phase());
      }
      assertEquals(
          409,
          assertThrows(
                  ClientErrorException.class,
                  () ->
                      endpoint.recordDecision(
                          action,
                          new DecisionIdentity.Actor("manager", false),
                          decision(outcome, action)))
              .getResponse()
              .getStatus());
    }
  }

  private DecisionEndpoint.Decision decision(AccessRequest request, String action) {
    return new DecisionEndpoint.Decision(
        request.getMetadata().getUid(), request.getMetadata().getResourceVersion(), action);
  }
}
