package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.ForbiddenException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

@EnableKubernetesMockClient(crud = true)
class RevokeDecisionTest {
  KubernetesClient client;

  @Test
  void recordsAuthorizedRevocationAndRetainsTheCleanupBinding() {
    var ns = client.getNamespace();
    var policy = new AccessPolicy();
    policy.setMetadata(new ObjectMetaBuilder().withName("reader").withNamespace(ns).build());
    policy.setSpec(
        new AccessPolicy.Spec("db", "reader", 4, List.of("analyst"), List.of("reviewer")));
    client.resource(policy).create();
    var endpoint = new DecisionEndpoint(client, null);
    for (var actor :
        List.of(
            new DecisionIdentity.Actor("analyst", false),
            new DecisionIdentity.Actor("reviewer", false),
            new DecisionIdentity.Actor("operator", true))) {
      var request = new AccessRequest();
      var name = actor.username();
      request.setMetadata(new ObjectMetaBuilder().withNamespace(ns).withName(name).build());
      request.setSpec(new AccessRequest.Spec("reader", 1, "Report", "analyst"));
      var entry = client.resource(request);
      var created = entry.create();
      created.setStatus(
          new AccessRequest.Status(
              "Active",
              "analyst",
              "manager",
              Instant.now().toString(),
              null,
              "db",
              "server-uid",
              "reader",
              "2",
              "access-secret"));
      var active = client.resource(created).replaceStatus();
      var decision = decision(active);
      assertThrows(
          ForbiddenException.class,
          () ->
              endpoint.recordDecision(
                  name, new DecisionIdentity.Actor("outsider", false), decision));
      endpoint.recordDecision(name, actor, decision);
      var revoked = entry.get();
      assertEquals("Revoked", revoked.getStatus().phase());
      assertEquals("access-secret", revoked.getStatus().credentialSecretRef());
      assertEquals("manager", revoked.getStatus().approvedBy());
      assertEquals(name, revoked.getStatus().revokedBy());
      assertNotNull(Instant.parse(revoked.getStatus().revokedAt()));
      assertEquals(
          409,
          assertThrows(
                  ClientErrorException.class,
                  () -> endpoint.recordDecision(name, actor, decision(revoked)))
              .getResponse()
              .getStatus());
    }
  }

  private DecisionEndpoint.Decision decision(AccessRequest request) {
    var meta = request.getMetadata();
    return new DecisionEndpoint.Decision(meta.getUid(), meta.getResourceVersion(), "revoke");
  }
}
