package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import java.util.List;
import org.junit.jupiter.api.Test;

@EnableKubernetesMockClient(crud = true)
class DashboardEndpointTest {
  KubernetesClient client;

  @Test
  void exposesOnlyEligiblePoliciesAndRequestsWithServerValidatedActions() {
    var policy = new AccessPolicy();
    policy.setMetadata(
        new ObjectMetaBuilder().withName("reports").withNamespace(client.getNamespace()).build());
    policy.setSpec(
        new AccessPolicy.Spec("db", "reader", 10, List.of("alice"), List.of("alice", "bob")));
    var approvedPolicy = client.resource(policy).create();
    var request = new AccessRequest();
    request.setMetadata(
        new ObjectMetaBuilder().withName("review").withNamespace(client.getNamespace()).build());
    request.setSpec(new AccessRequest.Spec("reports", 2, "Review", "alice"));
    var saved = client.resource(request).create();
    new AccessController(client).reconcile(saved, null);
    var endpoint = new DashboardEndpoint(client, null);
    var alice = new DecisionIdentity.Actor("alice", false);
    var bob = new DecisionIdentity.Actor("bob", false);
    var outsider = endpoint.forActor(new DecisionIdentity.Actor("outsider", false));
    assertTrue(outsider.policies().isEmpty());
    assertTrue(outsider.requests().isEmpty());
    assertEquals(1, endpoint.forActor(alice).policies().size());
    assertEquals(
        List.of("confirm", "revoke"), endpoint.forActor(alice).requests().getFirst().actions());
    assertEquals(List.of("revoke"), endpoint.forActor(bob).requests().getFirst().actions());
    var current = client.resource(request).get();
    new DecisionEndpoint(client, null)
        .recordDecision(
            "review",
            alice,
            new DecisionEndpoint.Decision(
                current.getMetadata().getUid(),
                current.getMetadata().getResourceVersion(),
                "confirm"));
    assertEquals(List.of("revoke"), endpoint.forActor(alice).requests().getFirst().actions());
    assertEquals(
        List.of("approve", "deny", "revoke"),
        endpoint.forActor(bob).requests().getFirst().actions());
    current = client.resource(request).get();
    current.setStatus(
        new AccessRequest.Status(
            "Active",
            "alice",
            "bob",
            "2026-12-17T00:00:00Z",
            "2099-01-01T00:00:00Z",
            "db",
            "uid",
            "reader",
            approvedPolicy.getMetadata().getResourceVersion(),
            "credential"));
    client.resource(current).replaceStatus();
    assertEquals("credential", endpoint.forActor(alice).requests().getFirst().credentialSecret());
    assertNull(endpoint.forActor(bob).requests().getFirst().credentialSecret());
  }
}
